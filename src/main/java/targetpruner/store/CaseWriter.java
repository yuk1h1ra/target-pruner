package targetpruner.store;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializer;
import targetpruner.core.Analysis;
import targetpruner.capture.BrowserBridge;
import targetpruner.core.Rules;
import targetpruner.core.RecordingSetting;
import targetpruner.export.ExportSnapshot;
import targetpruner.model.Capture;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;

public final class CaseWriter implements AutoCloseable, BrowserBridge.Receiver {
    public record Status(Path path, String name, long saved, int unsaved, String error, Path backup, Object session) {}

    private static final int BATCH_SIZE = 200;
    private static final long RETRY_NANOS = TimeUnit.SECONDS.toNanos(10);
    private static final Gson JSON = new GsonBuilder()
            .registerTypeAdapter(byte[].class, (JsonSerializer<byte[]>) (bytes, type, context) ->
                    new JsonPrimitive(Base64.getEncoder().encodeToString(bytes)))
            .registerTypeAdapter(byte[].class, (JsonDeserializer<byte[]>) (value, type, context) ->
                    Base64.getDecoder().decode(value.getAsString()))
            .create();
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(task ->
            new Thread(task, "tp-writer"));
    private final ExecutorService core = Executors.newSingleThreadExecutor(task -> new Thread(task, "tp-core"));
    private final ArrayDeque<PendingCapture> pending = new ArrayDeque<>();
    private final Clock clock;
    private final Consumer<Status> status;
    private final Consumer<Exception> errors;
    private volatile Object session;
    private CaseStore store;
    private Analysis analysis;
    private String caseId;
    private String name;
    private long saved;
    private long retryAfter;
    private String error;
    private Path backup;
    private volatile BrowserBridge.Credentials credentials;
    private volatile long browserReceived;
    private volatile Map<RecordingSetting, Integer> timings = Map.of();
    private long refreshAt = Long.MAX_VALUE;
    private Predicate<String> browserScope = url -> false;

    public CaseWriter(Clock clock, Consumer<Status> status, Consumer<Exception> errors) {
        this.clock = clock;
        this.status = status;
        this.errors = errors;
        worker.scheduleWithFixedDelay(() -> flush(false), 500, 500, TimeUnit.MILLISECONDS);
        worker.scheduleWithFixedDelay(this::refreshRecording, 1, 1, TimeUnit.SECONDS);
    }

    public void browserScope(Predicate<String> scope) {
        browserScope = scope;
    }

    @Override
    public BrowserBridge.Credentials credentials() {
        return credentials;
    }

    public boolean browserOnline() {
        var paired = credentials;
        var offline = RecordingSetting.offlineFor(paired == null ? null : paired.origin());
        return browserReceived > 0 && clock.millis() - browserReceived < timings.getOrDefault(offline, offline.defaultMs);
    }

    public long browserReceivedAt() {
        return browserReceived;
    }

    @Override
    public BrowserBridge.Reply pair(BrowserBridge.Credentials checked, String origin) {
        return bridge(checked, () -> {
            store.setPairing(checked.token(), origin);
            credentials = new BrowserBridge.Credentials(session, name, checked.token(), origin);
            return new BrowserBridge.Reply(200, Map.of("paired", true));
        });
    }

    @Override
    public BrowserBridge.Reply events(BrowserBridge.Credentials checked, BrowserBridge.Batch batch) {
        return bridge(checked, () -> {
            if (!flush(true)) return new BrowserBridge.Reply(503, Map.of());
            long now = clock.millis();
            var refresh = store.record(batch, analysis, now, browserScope);
            var receipt = refresh.receipt();
            browserReceived = now;
            refreshAt = refresh.nextAt();
            saved = store.count();
            publish();
            return new BrowserBridge.Reply(200, Map.of("ackSeq", receipt.ackSeq(),
                    "missing", receipt.missing().stream().map(r -> List.of(r.first(), r.last())).toList()));
        });
    }

    @FunctionalInterface
    private interface BridgeAction {
        BrowserBridge.Reply run() throws SQLException;
    }

    private BrowserBridge.Reply bridge(BrowserBridge.Credentials checked, BridgeAction action) {
        var reply = new CompletableFuture<BrowserBridge.Reply>();
        try {
            worker.execute(() -> {
                try {
                    reply.complete(credentials == null || checked.session() != session ? new BrowserBridge.Reply(409, Map.of())
                            : !checked.equals(credentials) ? new BrowserBridge.Reply(403, Map.of()) : action.run());
                } catch (SQLException | RuntimeException failure) {
                    fail(failure);
                    publish();
                    reply.complete(new BrowserBridge.Reply(503, Map.of()));
                }
            });
            return reply.get(10, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException | RejectedExecutionException stopped) {
            // A retry will deduplicate events committed after the response timeout.
        }
        return new BrowserBridge.Reply(503, Map.of());
    }

    public void resetPairing(Object caseSession, boolean renew) {
        withCase(caseSession, () -> {
            String token = credentials.token();
            if (renew) {
                byte[] random = new byte[32];
                new java.security.SecureRandom().nextBytes(random);
                token = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
            }
            store.setPairing(token, null);
            credentials = new BrowserBridge.Credentials(session, name, token, null);
            browserReceived = 0;
        }, true);
    }

    private void refreshRecording() {
        if (store == null || clock.millis() < refreshAt || !flush(false)) return;
        try {
            refreshAt = store.record(null, analysis, clock.millis(), browserScope).nextAt();
            saved = store.count();
            publish();
        } catch (SQLException | RuntimeException failure) {
            refreshAt = clock.millis() + 10_000;
            fail(failure);
            publish();
        }
    }

    public Object session() {
        return session;
    }

    public record ExportData(ExportSnapshot snapshot, String choice, String name, Path path) {}

    public void readExport(Object caseSession, Consumer<ExportData> result) {
        submit(() -> {
            if (store == null || caseSession != session || !flush(false)) {
                result.accept(null);
                return;
            }
            try {
                result.accept(new ExportData(store.export(analysis), store.exportColumns(), name, store.path()));
            } catch (SQLException | RuntimeException failure) {
                fail(failure);
                result.accept(null);
                publish();
            }
        });
    }

    public void saveExportColumns(Object caseSession, String choice) {
        withCase(caseSession, () -> store.saveExportColumns(choice), false);
    }

    public void readRows(Object caseSession, Consumer<CaseRows.Snapshot> result) {
        withCase(caseSession, () -> {
            try {
                result.accept(store.snapshot(analysis));
            } catch (SQLException failure) {
                result.accept(null);
                throw failure;
            }
        }, false);
    }

    public void readDetail(Object caseSession, String id, Consumer<CaseRows.Detail> result) {
        withCase(caseSession, () -> {
            try {
                result.accept(store.detail(id, analysis));
            } catch (SQLException failure) {
                result.accept(null);
                throw failure;
            }
        }, false);
    }

    public void editRow(Object caseSession, String id, CaseRows.Edit edit, Object value) {
        withCase(caseSession, () -> store.edit(id, edit, value, analysis), true);
    }

    public void deleteRow(Object caseSession, String id) {
        withCase(caseSession, () -> {
            store.delete(id);
            saved = store.count();
        }, true);
    }

    public void attachRow(Object caseSession, String id, List<String> path) {
        withCase(caseSession, () -> store.attachRow(id, path), true);
    }

    public void reorderRow(Object caseSession, String id, String anchor, boolean after) {
        withCase(caseSession, () -> store.reorderRow(id, anchor, after), true);
    }

    public void reorderOperation(Object caseSession, List<String> source, List<String> target, boolean after) {
        withCase(caseSession, () -> store.reorderOperation(source, target, after), true);
    }

    public void preferRow(Object caseSession, String id, boolean preferred) {
        withCase(caseSession, () -> store.preferRow(id, preferred), true);
    }

    public void setOverride(Object caseSession, Rules.OverrideKey key, Rules.Decision value) {
        withCase(caseSession, () -> {
            var overrides = new HashMap<>(analysis.overrides());
            if (value == null) overrides.remove(key);
            else overrides.put(key, value);
            var updated = new Analysis(analysis.rules(), overrides);
            store.saveAnalysis(updated, false, false);
            analysis = updated;
            refreshAt = clock.millis();
        }, true);
    }

    public void saveDisplay(Object caseSession, String display) {
        withCase(caseSession, () -> store.setting("ui.display", display), false);
    }

    public void saveTreeDisplay(Object caseSession, String display) {
        withCase(caseSession, () -> store.setting("ui.tree", display), false);
    }

    public void saveRules(Object caseSession, Rules rules, String topUrl, boolean reselect, boolean rebuildKeys,
                          Map<RecordingSetting, Integer> recording) {
        withCase(caseSession, () -> {
            var updated = new Analysis(rules, analysis.overrides());
            store.saveRules(updated, topUrl, reselect, rebuildKeys, recording);
            analysis = updated;
            timings = store.recordingSettings();
            refreshAt = clock.millis();
        }, true);
    }

    private void withCase(Object caseSession, SqlAction action, boolean mutation) {
        submit(() -> {
            if (store == null || caseSession != session || mutation && !flush(true)) return;
            try {
                action.run();
                if (mutation) {
                    error = null;
                    publish();
                }
            } catch (SQLException | RuntimeException failure) {
                fail(failure);
                if (mutation) publish();
            }
        });
    }

    @FunctionalInterface
    private interface SqlAction {
        void run() throws SQLException;
    }

    public void readAnalysis(Object caseSession, Consumer<Analysis> result) {
        submit(() -> {
            if (store == null || caseSession != session) return;
            try {
                result.accept(analysis);
            } catch (RuntimeException failure) {
                fail(failure);
                publish();
            }
        });
    }

    public void saveAnalysis(Object caseSession, Analysis analysis, boolean reselect, boolean rebuildKeys) {
        submit(() -> {
            if (store == null || caseSession != session || !flush(true)) return;
            try {
                store.saveAnalysis(analysis, reselect, rebuildKeys);
                this.analysis = analysis;
                error = null;
            } catch (SQLException | RuntimeException failure) {
                fail(failure);
            }
            publish();
        });
    }

    public void accept(Object caseSession, Capture capture) {
        submit(() -> {
            if (caseSession != session || store == null) {
                return;
            }
            Analysis current = analysis;
            var decision = capture instanceof Capture.Request request
                    ? CompletableFuture.supplyAsync(() -> current.classify(request), core) : null;
            pending.add(new PendingCapture(capture, decision));
            if (pending.size() >= BATCH_SIZE) {
                flush(false);
            } else if (error != null) {
                publish();
            }
        });
    }

    public void open(Path path, String newName, Predicate<Path> importUnsaved) {
        open(path, newName, null, importUnsaved);
    }

    public void open(Path path, String newName, String topUrl, Predicate<Path> importUnsaved) {
        submit(() -> {
            if (store != null && store.path().equals(path) && newName == null) {
                publish();
                return;
            }
            if (!flush(true)) {
                return;
            }
            backup = null;
            CaseStore candidate = null;
            try {
                candidate = newName == null ? CaseStore.open(path) : CaseStore.create(path, newName, clock.millis());
                if (topUrl != null) candidate.setting("path.topUrl", topUrl);
                if (newName == null) {
                    candidate.dailyBackup(LocalDate.now(clock));
                    recover(candidate, importUnsaved);
                }
                attach(candidate, new Object());
                candidate = null;
            } catch (IOException | SQLException | RuntimeException failure) {
                if (newName == null && candidate == null) {
                    try {
                        backup = CaseStore.backups(path).stream().findFirst().orElse(null);
                    } catch (IOException backupFailure) {
                        failure.addSuppressed(backupFailure);
                    }
                }
                fail(failure);
            } finally {
                closeStore(candidate);
                publish();
            }
        });
    }

    private void attach(CaseStore candidate, Object caseSession) throws SQLException {
        var info = candidate.info();
        long candidateCount = candidate.count();
        Analysis candidateAnalysis = candidate.analysis();
        var candidateTimings = candidate.recordingSettings();
        closeStore(store);
        store = candidate;
        analysis = candidateAnalysis;
        caseId = info.caseId();
        name = info.caseName();
        saved = candidateCount;
        session = caseSession;
        credentials = new BrowserBridge.Credentials(caseSession, name, info.token(), info.pairedOrigin());
        browserReceived = 0;
        timings = candidateTimings;
        refreshAt = clock.millis();
        error = null;
        backup = null;
    }

    public void saveAs(Path destination) {
        submit(() -> {
            if (store == null) {
                return;
            }
            CaseStore candidate = null;
            try {
                store.copyTo(destination);
                candidate = CaseStore.open(destination);
                if (!pending.isEmpty()) {
                    commit(candidate, List.copyOf(pending));
                }
                attach(candidate, session);
                candidate = null;
                pending.clear();
                retryAfter = 0;
            } catch (IOException | SQLException | RuntimeException failure) {
                fail(failure);
            } finally {
                closeStore(candidate);
                publish();
            }
        });
    }

    public void restoreBackup(Path source, Path destination, Predicate<Path> importUnsaved) {
        submit(() -> {
            if (!flush(true)) {
                return;
            }
            try {
                Files.copy(source, destination);
                open(destination, null, importUnsaved);
            } catch (IOException failure) {
                fail(failure);
                publish();
            }
        });
    }

    public void closeCase() {
        submit(() -> {
            if (flush(true)) {
                detach();
                publish();
            }
        });
    }

    private void detach() {
        credentials = null;
        browserReceived = 0;
        session = null;
        closeStore(store);
        store = null;
        analysis = null;
        caseId = null;
        name = null;
        saved = 0;
        backup = null;
    }

    private boolean flush(boolean force) {
        if (pending.isEmpty()) {
            return true;
        }
        if (!force && retryAfter != 0 && System.nanoTime() - retryAfter < 0) {
            return false;
        }
        try {
            do {
                List<PendingCapture> batch = pending.stream().limit(BATCH_SIZE).toList();
                commit(store, batch);
                batch.forEach(change -> pending.removeFirst());
                if (batch.stream().anyMatch(change -> change.capture() instanceof Capture.Request)) {
                    refreshAt = Math.min(refreshAt, clock.millis() + 500);
                }
            } while (!pending.isEmpty());
            saved = store.count();
            error = null;
            retryAfter = 0;
            publish();
            return true;
        } catch (SQLException | RuntimeException failure) {
            retryAfter = System.nanoTime() + RETRY_NANOS;
            fail(failure);
            publish();
            return false;
        }
    }

    private void commit(CaseStore destination, List<PendingCapture> batch) throws SQLException {
        var decisions = new HashMap<String, Analysis.RequestDecision>();
        for (var change : batch) {
            if (change.decision() != null) decisions.put(change.capture().id(), change.decision().join());
        }
        destination.write(batch.stream().map(PendingCapture::capture).toList(), clock.millis(),
                request -> decisions.get(request.id()));
    }

    private record PendingCapture(Capture capture, CompletableFuture<Analysis.RequestDecision> decision) {}

    private void fail(Exception failure) {
        error = failure.getMessage();
        errors.accept(failure);
    }

    private void publish() {
        status.accept(new Status(store == null ? null : store.path(), name, saved, pending.size(), error, backup, session));
    }

    private void closeStore(CaseStore closing) {
        if (closing != null) {
            try {
                closing.close();
            } catch (SQLException failure) {
                fail(failure);
            }
        }
    }

    private void submit(Runnable task) {
        try {
            worker.execute(task);
        } catch (RejectedExecutionException stopped) {
            if (!worker.isShutdown()) {
                throw stopped;
            }
        }
    }

    @Override
    public void close() {
        submit(() -> {
            try {
                if (!flush(true) && !pending.isEmpty()) {
                    spill();
                }
            } catch (IOException | RuntimeException failure) {
                fail(failure);
            } finally {
                detach();
                publish();
            }
        });
        worker.shutdown();
        boolean interrupted = false;
        try {
            while (!worker.isTerminated()) {
                try {
                    worker.awaitTermination(1, TimeUnit.SECONDS);
                } catch (InterruptedException failure) {
                    interrupted = true;
                }
            }
        } finally {
            core.shutdown();
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void spill() throws IOException {
        String prefix = store.path().getFileName() + ".unsaved-" + clock.millis() + "-";
        Path directory = store.path().toAbsolutePath().getParent();
        Path recovery;
        try {
            recovery = writeRecovery(directory, prefix);
        } catch (IOException failure) {
            try {
                recovery = writeRecovery(Path.of(System.getProperty("java.io.tmpdir")), fallbackPrefix(caseId));
            } catch (IOException fallbackFailure) {
                fallbackFailure.addSuppressed(failure);
                throw fallbackFailure;
            }
        }
        errors.accept(new IOException("未保存の通信の復旧ファイル: " + recovery));
    }

    private Path writeRecovery(Path directory, String prefix) throws IOException {
        Path temporary = Files.createTempFile(directory, prefix, ".part");
        String name = temporary.getFileName().toString();
        Path recovery = temporary.resolveSibling(name.substring(0, name.length() - 5) + ".json");
        try {
            try (var output = Files.newBufferedWriter(temporary, StandardOpenOption.WRITE)) {
                JSON.toJson(new Recovery(caseId, pending.stream().map(PendingCapture::capture)
                        .map(RecoveryChange::from).toList()), output);
            } catch (com.google.gson.JsonIOException failure) {
                throw new IOException("未保存の通信を書き出せません", failure);
            }
            return Files.move(temporary, recovery);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private void recover(CaseStore candidate, Predicate<Path> confirm) throws IOException, SQLException {
        String id = candidate.info().caseId();
        recover(candidate, confirm, id, candidate.path().toAbsolutePath().getParent(),
                candidate.path().getFileName() + ".unsaved-");
        recover(candidate, confirm, id, Path.of(System.getProperty("java.io.tmpdir")), fallbackPrefix(id));
    }

    private static String fallbackPrefix(String id) {
        return "target-pruner-" + id + ".unsaved-";
    }

    private void recover(CaseStore candidate, Predicate<Path> confirm, String id, Path directory,
                         String prefix) throws IOException, SQLException {
        try (var files = Files.list(directory)) {
            for (Path recovery : files.filter(file -> file.getFileName().toString().startsWith(prefix)
                    && file.getFileName().toString().endsWith(".json")).sorted().toList()) {
                if (!confirm.test(recovery)) {
                    continue;
                }
                try (var input = Files.newBufferedReader(recovery)) {
                    Recovery snapshot = JSON.fromJson(input, Recovery.class);
                    if (snapshot == null || !id.equals(snapshot.caseId())) {
                        throw new IOException("復旧ファイルの案件 ID が一致しません");
                    }
                    candidate.write(snapshot.changes().stream().map(RecoveryChange::capture).toList(), clock.millis());
                }
                Files.delete(recovery);
            }
        }
    }

    private record Recovery(String caseId, List<RecoveryChange> changes) {}

    private record RecoveryChange(Capture.Request request, Capture.Response response) {
        static RecoveryChange from(Capture capture) {
            if (capture instanceof Capture.Request request) {
                return new RecoveryChange(request, null);
            }
            return new RecoveryChange(null, (Capture.Response) capture);
        }

        Capture capture() {
            return request == null ? response : request;
        }
    }
}
