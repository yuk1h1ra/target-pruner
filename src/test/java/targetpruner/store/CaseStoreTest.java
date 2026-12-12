package targetpruner.store;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.JDBC;
import targetpruner.model.Capture;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Properties;
import java.util.Random;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

class CaseStoreTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-12T00:00:00Z"), ZoneOffset.UTC);

    @TempDir
    Path directory;

    @Test
    void preservesTheRawBytesAndIdentityAndContinuesNumbering() throws Exception {
        Path path = directory.resolve("空白 # %.tpcase");
        byte[] body = new byte[3 * 1024 * 1024];
        new Random(42).nextBytes(body);
        var inside = request(true);
        var outside = request(false);
        String caseId;
        try (var store = CaseStore.create(path, "検証", CLOCK.millis())) {
            caseId = store.info().caseId();
            store.write(List.of(inside, outside), CLOCK.millis());
        }
        try (var db = connect(path); var edit = db.createStatement()) {
            edit.executeUpdate("UPDATE exchange SET selected=1, note='edited', manualRank=3500, "
                    + "transitionOverride='TOP > link', editedFields='[\"selected\",\"note\",\"transition\"]' WHERE inScope=1");
        }
        try (var store = CaseStore.open(path)) {
            assertEquals(caseId, store.info().caseId());
            store.write(List.of(new Capture.Response(inside.id(), 6, 200, "NONE", body),
                    new Capture.Response(outside.id(), 6, 200, "NONE", body), request(true)), CLOCK.millis());
            assertEquals(4, store.info().nextCaptureNo());
        }
        assertFalse(Files.exists(Path.of(path + "-wal")));
        try (var db = connect(path); var sql = db.createStatement();
             var rows = sql.executeQuery("SELECT * FROM exchange ORDER BY captureNo")) {
            assertTrue(rows.next());
            assertEquals(inside.id(), rows.getString("id"));
            assertEquals(1, rows.getLong("captureNo"));
            assertArrayEquals(inside.bytes(), rows.getBytes("request"));
            assertArrayEquals(body, rows.getBytes("response"));
            assertEquals("example.test", rows.getString("host"));
            assertEquals(8443, rows.getInt("port"));
            assertTrue(rows.getBoolean("secure"));
            assertEquals(3500, rows.getLong("manualRank"));
            assertTrue(rows.getBoolean("selected"));
            assertEquals("edited", rows.getString("note"));
            assertEquals("TOP > link", rows.getString("transitionOverride"));
            assertTrue(rows.next());
            assertEquals(outside.id(), rows.getString("id"));
            assertEquals(2, rows.getLong("captureNo"));
            assertArrayEquals(outside.bytes(), rows.getBytes("request"));
            assertNull(rows.getBytes("response"));
            assertTrue(rows.getBoolean("responseOmitted"));
            assertTrue(rows.next());
            assertEquals(3, rows.getLong("captureNo"));
            assertEquals(4500, rows.getLong("manualRank"));
            assertFalse(rows.next());
        }
    }

    @Test
    void batchRollbackKeepsBothCounterAndRowsUnchanged() throws Exception {
        Path path = directory.resolve("rollback.tpcase");
        var first = request(true);
        var second = request(true);
        try (var store = CaseStore.create(path, "rollback", CLOCK.millis())) {
            try (var db = connect(path); var sql = db.createStatement()) {
                sql.execute("CREATE TRIGGER reject BEFORE INSERT ON exchange WHEN new.captureNo=2 "
                        + "BEGIN SELECT raise(ABORT, 'test failure'); END");
                assertThrows(SQLException.class, () -> store.write(List.of(first, second), CLOCK.millis()));
                assertEquals(0, store.count());
                assertEquals(1, store.info().nextCaptureNo());
                sql.execute("DROP TRIGGER reject");
            }
            store.write(List.of(first, second), CLOCK.millis());
            store.write(List.of(first, second), CLOCK.millis());
            assertEquals(2, store.count());
            assertEquals(3, store.info().nextCaptureNo());
        }
    }

    @Test
    void retainsThreeDailyBackupsAndRejectsFutureVersions() throws Exception {
        Path path = directory.resolve("backups.tpcase");
        try (var store = CaseStore.create(path, "backups", CLOCK.millis())) {
            for (int day = 1; day <= 4; day++) {
                store.dailyBackup(LocalDate.of(2026, 12, day));
            }
        }
        var backups = CaseStore.backups(path);
        assertEquals(3, backups.size());
        assertTrue(backups.get(0).toString().endsWith("20261204"));
        try (var backup = CaseStore.open(backups.get(2))) {
            assertEquals(0, backup.count());
        }
        try (var db = connect(path); var sql = db.createStatement()) {
            sql.execute("PRAGMA user_version=2");
        }
        assertTrue(assertThrows(SQLException.class, () -> CaseStore.open(path)).getMessage().contains("新しい版"));
    }

    @Test
    void movesCommittedAndPendingDataWhenTheOriginalIsLocked() throws Exception {
        Path original = directory.resolve("locked.tpcase");
        Path destination = directory.resolve("recovered.tpcase");
        var statuses = new LinkedBlockingQueue<CaseWriter.Status>();
        var captured = request(true);
        try (var writer = new CaseWriter(CLOCK, statuses::add, failure -> {})) {
            writer.open(original, "locked", path -> false);
            await(statuses, state -> original.equals(state.path()));
            writer.accept(writer.session(), captured);
            await(statuses, state -> state.saved() == 1);
            try (var db = connect(original); var lock = db.createStatement()) {
                lock.execute("BEGIN IMMEDIATE");
                writer.accept(writer.session(), request(false));
                await(statuses, state -> state.unsaved() == 1 && state.error() != null);
                writer.saveAs(destination);
                await(statuses, state -> destination.equals(state.path()) && state.saved() == 2);
                lock.execute("ROLLBACK");
            }
        }
        try (var store = CaseStore.open(destination); var db = connect(destination);
             var sql = db.createStatement(); var rows = sql.executeQuery("SELECT id FROM exchange ORDER BY captureNo")) {
            assertEquals(3, store.info().nextCaptureNo());
            assertTrue(rows.next());
            assertEquals(captured.id(), rows.getString(1));
        }
    }

    @Test
    void writesRecoveryFileOnUnloadAndCanImportIt() throws Exception {
        Path path = directory.resolve("unload.tpcase");
        var statuses = new LinkedBlockingQueue<CaseWriter.Status>();
        var request = request(true);
        var writer = new CaseWriter(CLOCK, statuses::add, failure -> {});
        writer.open(path, "unload", recovery -> false);
        await(statuses, state -> path.equals(state.path()));
        try (var db = connect(path); var lock = db.createStatement()) {
            lock.execute("BEGIN IMMEDIATE");
            writer.accept(writer.session(), request);
            writer.accept(writer.session(), new Capture.Response(request.id(), 6, 200, "NONE", request.bytes()));
            writer.close();
            lock.execute("ROLLBACK");
        } finally {
            writer.close();
        }
        try (var reopened = new CaseWriter(CLOCK, statuses::add, failure -> {})) {
            reopened.open(path, null, recovery -> true);
            await(statuses, state -> state.saved() == 1);
        }
        try (var db = connect(path); var sql = db.createStatement();
             var rows = sql.executeQuery("SELECT id, request, response FROM exchange")) {
            assertTrue(rows.next());
            assertEquals(request.id(), rows.getString(1));
            assertArrayEquals(request.bytes(), rows.getBytes(2));
            assertArrayEquals(request.bytes(), rows.getBytes(3));
        }
        try (var files = Files.list(directory)) {
            assertFalse(files.anyMatch(file -> file.toString().endsWith(".json")));
        }
    }

    @Test
    void recoversCommittedWalAndDiscardsInterruptedTransaction() throws Exception {
        Path path = directory.resolve("interrupted.tpcase");
        String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        Path java = Path.of(System.getProperty("java.home"), "bin", executable);
        Process child = new ProcessBuilder(java.toString(), "-cp", System.getProperty("java.class.path"),
                InterruptedWriter.class.getName(), path.toString())
                .redirectErrorStream(true).start();
        try {
            assertTrue(child.waitFor(15, TimeUnit.SECONDS), "subprocess timed out");
            assertEquals(42, child.exitValue(), new String(child.getInputStream().readAllBytes(),
                    StandardCharsets.UTF_8));
        } finally {
            child.destroyForcibly();
        }
        assertTrue(Files.exists(Path.of(path + "-wal")));
        try (var store = CaseStore.open(path); var db = connect(path); var sql = db.createStatement();
             var rows = sql.executeQuery("SELECT captureNo, note, request FROM exchange")) {
            assertEquals(2, store.info().nextCaptureNo());
            assertTrue(rows.next());
            assertEquals(1, rows.getInt(1));
            assertEquals("", rows.getString(2));
            assertArrayEquals(request(true).bytes(), rows.getBytes(3));
            assertFalse(rows.next());
        }
    }

    public static class InterruptedWriter {
        public static void main(String[] args) throws Exception {
            Path path = Path.of(args[0]);
            var store = CaseStore.create(path, "interrupted", CLOCK.millis());
            store.write(List.of(request(true)), CLOCK.millis());
            try (var db = connect(path); var sql = db.createStatement()) {
                sql.execute("PRAGMA cache_size=10");
                sql.execute("BEGIN IMMEDIATE");
                sql.executeUpdate("UPDATE exchange SET note='uncommitted', request=randomblob(3145728)");
                Runtime.getRuntime().halt(42);
            }
        }
    }

    private static Capture.Request request(boolean inScope) {
        return new Capture.Request(5, inScope, "example.test", 8443, true,
                "GET", "https://example.test:8443/", new byte[]{0, 1, -1, 13, 10});
    }

    private static Connection connect(Path path) throws SQLException {
        return new JDBC().connect("jdbc:sqlite:" + path.toUri().toASCIIString(), new Properties());
    }

    private static void await(LinkedBlockingQueue<CaseWriter.Status> statuses, Predicate<CaseWriter.Status> check)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        String last = "";
        while (System.nanoTime() < deadline) {
            var state = statuses.poll(1, TimeUnit.SECONDS);
            if (state != null) {
                if (check.test(state)) {
                    return;
                }
                last = state.toString();
            }
        }
        fail("Expected writer state, last state: " + last);
    }
}
