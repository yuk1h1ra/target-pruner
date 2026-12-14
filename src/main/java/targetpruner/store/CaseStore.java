package targetpruner.store;

import org.sqlite.JDBC;
import targetpruner.core.Analysis;
import targetpruner.core.OutputSelector;
import targetpruner.export.ExportSnapshot;
import targetpruner.model.Capture;
import targetpruner.model.CaseInfo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.sql.*;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;

public final class CaseStore implements AutoCloseable {
    private static final int VERSION = 3;
    private static final String APP_VERSION = "0.1";
    private static final String EXPORT_COLUMNS = "export.columns";
    private final Connection db;
    private final Path path;

    private CaseStore(Path path, Connection db) {
        this.path = path;
        this.db = db;
    }

    public Path path() {
        return path;
    }

    public static CaseStore create(Path path, String name, long now) throws IOException, SQLException {
        Files.createFile(path);
        try (Connection db = connect(path)) {
            configure(db);
            transaction(db, () -> {
                try (Statement sql = db.createStatement()) {
                    sql.execute("""
                            CREATE TABLE meta (
                                schemaVersion INTEGER NOT NULL, caseId TEXT PRIMARY KEY,
                                caseName TEXT NOT NULL, createdAt INTEGER NOT NULL,
                                updatedAt INTEGER NOT NULL, nextCaptureNo INTEGER NOT NULL,
                                appVersion TEXT NOT NULL, pairedOrigin TEXT, token TEXT NOT NULL
                            )
                            """);
                    sql.execute("""
                            CREATE TABLE exchange (
                                id TEXT PRIMARY KEY, captureNo INTEGER NOT NULL UNIQUE,
                                manualRank INTEGER NOT NULL, source TEXT NOT NULL DEFAULT 'BURP',
                                inScope INTEGER NOT NULL, host TEXT, port INTEGER, secure INTEGER,
                                method TEXT NOT NULL, url TEXT NOT NULL, requestedAt INTEGER NOT NULL,
                                respondedAt INTEGER, statusCode INTEGER, responseMime TEXT,
                                request BLOB, response BLOB, responseOmitted INTEGER NOT NULL DEFAULT 0,
                                selected INTEGER NOT NULL DEFAULT 0, note TEXT NOT NULL DEFAULT '',
                                dupKey TEXT NOT NULL DEFAULT '', dupExcluded INTEGER NOT NULL DEFAULT 0,
                                linkActionId TEXT, linkNodeId TEXT,
                                linkConfidence TEXT NOT NULL DEFAULT 'NONE', linkReason TEXT,
                                browserRequestId TEXT, transitionOverride TEXT, automaticRoute TEXT,
                                matchDigest TEXT,
                                reviewCleared INTEGER NOT NULL DEFAULT 0,
                                editedFields TEXT NOT NULL DEFAULT '[]',
                                selectedByPath INTEGER NOT NULL DEFAULT 0
                            )
                            """);
                    sql.execute("CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT NOT NULL)");
                    createAnalysisTables(sql);
                    BrowserRecording.create(sql);
                    sql.execute("CREATE INDEX exchange_requested_at ON exchange(requestedAt)");
                    sql.execute("PRAGMA user_version=" + VERSION);
                }
                try (PreparedStatement insert = db.prepareStatement(
                        "INSERT INTO meta VALUES (?, ?, ?, ?, ?, 1, ?, NULL, ?)")) {
                    byte[] token = new byte[32];
                    new SecureRandom().nextBytes(token);
                    insert.setInt(1, VERSION);
                    insert.setString(2, UUID.randomUUID().toString());
                    insert.setString(3, name);
                    insert.setLong(4, now);
                    insert.setLong(5, now);
                    insert.setString(6, APP_VERSION);
                    insert.setString(7, java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(token));
                    insert.executeUpdate();
                }
            });
        } catch (SQLException | RuntimeException failure) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
        return open(path);
    }

    public static CaseStore open(Path path) throws IOException, SQLException {
        if (!Files.isRegularFile(path)) {
            throw new IOException("案件ファイルが見つかりません");
        }
        Connection db = connect(path);
        try {
            int version = Integer.parseInt(scalar(db, "PRAGMA user_version"));
            if (version > VERSION) {
                throw new SQLException("この案件は新しい版の Target Pruner で作られています");
            }
            if (version < 1) {
                throw new SQLException("Target Pruner の案件形式を確認できません");
            }
            CaseStore store = new CaseStore(path, db);
            if (!"ok".equals(scalar(db, "PRAGMA integrity_check")) || store.info().schemaVersion() != version) {
                throw new SQLException("案件ファイルの整合性を確認できません");
            }
            configure(db);
            if (version == 1) store.migrateV1();
            if (version <= 2) store.migrateV2();
            return store;
        } catch (IOException | SQLException | RuntimeException failure) {
            try {
                db.close();
            } catch (SQLException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    private static void createAnalysisTables(Statement sql) throws SQLException {
        sql.execute("CREATE TABLE dup_group (dupKey TEXT NOT NULL PRIMARY KEY, groupNo INTEGER NOT NULL UNIQUE)");
        sql.execute("""
                CREATE TABLE override (kind TEXT NOT NULL, host TEXT NOT NULL, scopeKey TEXT NOT NULL,
                                       decision TEXT NOT NULL, PRIMARY KEY (kind, host, scopeKey))
                """);
    }

    private void migrateV1() throws IOException, SQLException {
        Path backup = path.resolveSibling(path.getFileName() + ".bak-v1");
        if (!Files.exists(backup)) copyTo(backup);
        transaction(db, () -> {
            if (!"1".equals(scalar(db, "PRAGMA user_version"))) return;
            try (Statement sql = db.createStatement()) {
                sql.execute("ALTER TABLE exchange ADD COLUMN selectedByPath INTEGER NOT NULL DEFAULT 0");
                createAnalysisTables(sql);
                CaseAnalysis.recalculate(db, analysis(), true, true, true);
                sql.executeUpdate("UPDATE meta SET schemaVersion=2");
                sql.execute("PRAGMA user_version=2");
            }
        });
    }

    public Analysis analysis() throws SQLException {
        return CaseAnalysis.load(db);
    }

    private void migrateV2() throws IOException, SQLException {
        Path backup = path.resolveSibling(path.getFileName() + ".bak-v2");
        if (!Files.exists(backup)) copyTo(backup);
        transaction(db, () -> {
            if (!"2".equals(scalar(db, "PRAGMA user_version"))) return;
            try (Statement sql = db.createStatement()) {
                sql.execute("ALTER TABLE exchange ADD COLUMN automaticRoute TEXT");
                sql.execute("ALTER TABLE exchange ADD COLUMN matchDigest TEXT");
                BrowserRecording.create(sql);
                sql.execute("CREATE INDEX exchange_requested_at ON exchange(requestedAt)");
                sql.executeUpdate("UPDATE meta SET schemaVersion=3");
                sql.execute("PRAGMA user_version=3");
            }
        });
    }

    void setPairing(String token, String origin) throws SQLException {
        try (var sql = db.prepareStatement("UPDATE meta SET token=?, pairedOrigin=?")) {
            sql.setString(1, token);
            sql.setString(2, origin);
            sql.executeUpdate();
        }
    }

    BrowserRecording.Refresh record(targetpruner.capture.BrowserBridge.Batch batch, Analysis analysis,
            long now, java.util.function.Predicate<String> scope) throws SQLException {
        var receipt = new java.util.concurrent.atomic.AtomicReference<BrowserRecording.Refresh>();
        transaction(db, () -> {
            if (batch != null) BrowserRecording.insert(db, batch, now);
            receipt.set(BrowserRecording.refresh(db, analysis, now, scope, batch == null ? "" : batch.browserSessionId()));
        });
        return receipt.get();
    }

    public void saveAnalysis(Analysis analysis, boolean reselect, boolean rebuildKeys) throws SQLException {
        saveRules(analysis, null, reselect, rebuildKeys);
    }

    void saveRules(Analysis analysis, String topUrl, boolean reselect, boolean rebuildKeys) throws SQLException {
        saveRules(analysis, topUrl, reselect, rebuildKeys, java.util.Map.of());
    }

    void saveRules(Analysis analysis, String topUrl, boolean reselect, boolean rebuildKeys,
                   java.util.Map<targetpruner.core.RecordingSetting, Integer> recording) throws SQLException {
        transaction(db, () -> {
            boolean overridesChanged = !analysis().overrides().equals(analysis.overrides());
            CaseAnalysis.save(db, analysis);
            CaseAnalysis.recalculate(db, analysis, reselect, rebuildKeys || overridesChanged, false);
            if (topUrl != null) CaseRows.setting(db, "path.topUrl", topUrl);
            for (var entry : recording.entrySet()) CaseRows.setting(db, entry.getKey().key, entry.getValue().toString());
        });
    }

    java.util.Map<targetpruner.core.RecordingSetting, Integer> recordingSettings() throws SQLException {
        return CaseRows.recordingSettings(db);
    }

    public List<OutputSelector.Row> representatives(boolean includeBrowserOnly) throws SQLException {
        return CaseAnalysis.representatives(db, includeBrowserOnly);
    }

    CaseRows.Snapshot snapshot(Analysis analysis) throws SQLException {
        return CaseRows.snapshot(db, analysis);
    }

    ExportSnapshot export(Analysis analysis) throws SQLException {
        return CaseRows.export(db, analysis);
    }

    String exportColumns() throws SQLException {
        return CaseRows.setting(db, EXPORT_COLUMNS);
    }

    void saveExportColumns(String choice) throws SQLException {
        CaseRows.setting(db, EXPORT_COLUMNS, choice);
    }

    CaseRows.Detail detail(String id, Analysis analysis) throws SQLException {
        return CaseRows.detail(db, id, analysis);
    }

    void edit(String id, CaseRows.Edit field, Object value, Analysis analysis) throws SQLException {
        transaction(db, () -> {
            CaseRows.edit(db, id, field, value);
            if (field == CaseRows.Edit.EXCLUDED) {
                CaseAnalysis.recalculateDuplicate(db, analysis, id);
            }
        });
    }

    void delete(String id) throws SQLException {
        CaseRows.delete(db, id);
    }

    void attachRow(String id, List<String> path) throws SQLException {
        transaction(db, () -> CaseRows.attach(db, id, path));
    }

    void reorderRow(String id, String anchor, boolean after) throws SQLException {
        transaction(db, () -> CaseRows.reorder(db, id, anchor, after));
    }

    void reorderOperation(List<String> source, List<String> target, boolean after) throws SQLException {
        transaction(db, () -> CaseRows.reorderOperation(db, source, target, after));
    }

    void preferRow(String id, boolean preferred) throws SQLException {
        transaction(db, () -> CaseRows.prefer(db, id, preferred));
    }

    void setting(String key, String value) throws SQLException {
        CaseRows.setting(db, key, value);
    }

    private static Connection connect(Path path) throws SQLException {
        return new JDBC().connect("jdbc:sqlite:" + path.toUri().toASCIIString() + "?mode=rw", new Properties());
    }

    private static void configure(Connection db) throws SQLException {
        try (Statement sql = db.createStatement()) {
            sql.execute("PRAGMA busy_timeout=500");
            if (!"wal".equalsIgnoreCase(scalar(db, "PRAGMA journal_mode=WAL"))) {
                throw new SQLException("WAL を有効にできません");
            }
            sql.execute("PRAGMA synchronous=FULL");
            sql.execute("PRAGMA foreign_keys=ON");
        }
    }

    public CaseInfo info() throws SQLException {
        try (Statement sql = db.createStatement(); ResultSet rows = sql.executeQuery("SELECT * FROM meta")) {
            if (!rows.next()) {
                throw new SQLException("案件のメタデータがありません");
            }
            return new CaseInfo(rows.getInt("schemaVersion"), rows.getString("caseId"),
                    rows.getString("caseName"), rows.getLong("createdAt"), rows.getLong("updatedAt"),
                    rows.getLong("nextCaptureNo"), rows.getString("appVersion"),
                    rows.getString("pairedOrigin"), rows.getString("token"));
        }
    }

    public long count() throws SQLException {
        return Long.parseLong(scalar(db, "SELECT count(*) FROM exchange"));
    }

    public void write(List<Capture> changes, long now) throws SQLException {
        write(changes, now, analysis()::classify);
    }

    void write(List<Capture> changes, long now, Function<Capture.Request, Analysis.RequestDecision> decisions)
            throws SQLException {
        transaction(db, () -> {
            Analysis analysis = analysis();
            long next = info().nextCaptureNo();
            long rank = Long.parseLong(scalar(db, "SELECT coalesce(max(manualRank), 0) FROM exchange"));
            try (PreparedStatement request = db.prepareStatement("""
                    INSERT INTO exchange (id, captureNo, manualRank, inScope, host, port, secure,
                                          method, url, requestedAt, request, responseOmitted,
                                          selected, note, selectedByPath, dupKey, matchDigest)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(id) DO NOTHING
                    """);
                 PreparedStatement response = db.prepareStatement("""
                    UPDATE exchange SET respondedAt=?, statusCode=?, responseMime=?, response=?
                    WHERE id=? AND inScope=1
                    """);
                 PreparedStatement staticResponse = db.prepareStatement("""
                    UPDATE exchange SET
                        selected=CASE WHEN EXISTS (SELECT 1 FROM json_each(editedFields) WHERE value='selected')
                                      THEN selected ELSE 0 END,
                        note=CASE WHEN EXISTS (SELECT 1 FROM json_each(editedFields) WHERE value IN ('selected','note'))
                                  THEN note ELSE '' END,
                        selectedByPath=0
                    WHERE id=? AND inScope=1 AND selectedByPath=1
                    """)) {
                for (Capture change : changes) {
                    if (change instanceof Capture.Request row) {
                        var decision = decisions.apply(row);
                        var selection = decision.selection();
                        String key = decision.dupKey();
                        request.setString(1, row.id());
                        request.setLong(2, next);
                        request.setLong(3, rank + 1000);
                        request.setBoolean(4, row.inScope());
                        request.setString(5, row.host());
                        request.setInt(6, row.port());
                        request.setBoolean(7, row.secure());
                        request.setString(8, row.method());
                        request.setString(9, row.url());
                        request.setLong(10, row.time());
                        request.setBytes(11, row.bytes());
                        request.setBoolean(12, !row.inScope());
                        request.setBoolean(13, selection.selected());
                        request.setString(14, selection.note());
                        request.setBoolean(15, selection.selectedByPath());
                        request.setString(16, key);
                        request.setString(17, targetpruner.core.RequestMatcher.digest(row));
                        if (request.executeUpdate() == 1) {
                            CaseAnalysis.registerGroup(db, key);
                            next++;
                            rank += 1000;
                        }
                    } else if (change instanceof Capture.Response row) {
                        response.setLong(1, row.time());
                        response.setInt(2, row.status());
                        response.setString(3, row.mime());
                        response.setBytes(4, row.bytes());
                        response.setString(5, row.id());
                        response.executeUpdate();
                        if (analysis.rules().staticMime(row.mime())) {
                            staticResponse.setString(1, row.id());
                            staticResponse.executeUpdate();
                        }
                    }
                }
            }
            try (PreparedStatement update = db.prepareStatement(
                    "UPDATE meta SET nextCaptureNo=?, updatedAt=?, appVersion=?")) {
                update.setLong(1, next);
                update.setLong(2, now);
                update.setString(3, APP_VERSION);
                update.executeUpdate();
            }
        });
    }

    public void copyTo(Path destination) throws IOException, SQLException {
        Files.createFile(destination);
        try {
            vacuumInto(destination);
        } catch (SQLException failure) {
            try {
                Files.deleteIfExists(destination);
            } catch (IOException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    private void vacuumInto(Path destination) throws SQLException {
        try (PreparedStatement vacuum = db.prepareStatement("VACUUM INTO ?")) {
            vacuum.setString(1, destination.toString());
            vacuum.execute();
        }
    }

    public void dailyBackup(LocalDate day) throws IOException, SQLException {
        Path backup = path.resolveSibling(path.getFileName() + ".bak-" + day.format(DateTimeFormatter.BASIC_ISO_DATE));
        if (!Files.exists(backup)) {
            Path temporary = Files.createTempFile(backup.toAbsolutePath().getParent(), ".tpcase-backup-", ".part");
            try {
                vacuumInto(temporary);
                Files.move(temporary, backup, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temporary);
            }
        }
        for (Path old : backups(path).stream().skip(3).toList()) {
            Files.delete(old);
        }
    }

    public static List<Path> backups(Path path) throws IOException {
        Pattern name = Pattern.compile(Pattern.quote(path.getFileName() + ".bak-") + "[0-9]{8}");
        try (var files = Files.list(path.toAbsolutePath().getParent())) {
            return files.filter(file -> name.matcher(file.getFileName().toString()).matches())
                    .sorted(Comparator.reverseOrder()).toList();
        }
    }

    private static String scalar(Connection db, String query) throws SQLException {
        try (Statement sql = db.createStatement(); ResultSet rows = sql.executeQuery(query)) {
            if (!rows.next()) {
                throw new SQLException("案件ファイルを読み取れません");
            }
            return rows.getString(1);
        }
    }

    private static void transaction(Connection db, SqlWork work) throws SQLException {
        // Explicit commands keep a successful COMMIT separate from JDBC auto-commit changes.
        try (Statement sql = db.createStatement()) {
            sql.execute("BEGIN IMMEDIATE");
            try {
                work.run();
                sql.execute("COMMIT");
            } catch (SQLException | RuntimeException failure) {
                try {
                    sql.execute("ROLLBACK");
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            }
        }
    }

    @Override
    public void close() throws SQLException {
        try (db; Statement sql = db.createStatement();
             ResultSet checkpoint = sql.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
            if (checkpoint.next() && checkpoint.getInt(1) != 0) {
                throw new SQLException("WAL のチェックポイントを完了できません");
            }
        }
    }

    @FunctionalInterface
    private interface SqlWork {
        void run() throws SQLException;
    }
}
