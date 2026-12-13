package targetpruner.store;

import com.google.gson.Gson;
import targetpruner.core.Analysis;
import targetpruner.core.OutputSelector;
import targetpruner.core.RequestData;
import targetpruner.core.Rules;
import targetpruner.model.Capture;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

final class CaseAnalysis {
    private static final Gson JSON = new Gson();

    private CaseAnalysis() {}

    static Analysis load(Connection db) throws SQLException {
        Rules rules = Rules.defaults();
        try (var sql = db.createStatement(); var rows = sql.executeQuery("SELECT value FROM settings WHERE key='analysis.rules'")) {
            if (rows.next()) rules = JSON.fromJson(rows.getString(1), Rules.class);
        }
        var overrides = new HashMap<Rules.OverrideKey, Rules.Decision>();
        try (var sql = db.createStatement(); var rows = sql.executeQuery("SELECT kind, host, scopeKey, decision FROM override")) {
            while (rows.next()) {
                var key = new Rules.OverrideKey(Rules.Kind.valueOf(rows.getString(1)), rows.getString(2), rows.getString(3));
                overrides.put(key, Rules.Decision.valueOf(rows.getString(4)));
            }
        }
        return new Analysis(rules, overrides);
    }

    static void save(Connection db, Analysis analysis) throws SQLException {
        try (var setting = db.prepareStatement("""
                INSERT INTO settings VALUES ('analysis.rules', ?) ON CONFLICT(key) DO UPDATE SET value=excluded.value
                """)) {
            setting.setString(1, JSON.toJson(analysis.rules()));
            setting.executeUpdate();
        }
        try (var sql = db.createStatement(); var insert = db.prepareStatement("INSERT INTO override VALUES (?, ?, ?, ?)")) {
            sql.executeUpdate("DELETE FROM override");
            for (var entry : analysis.overrides().entrySet()) {
                insert.setString(1, entry.getKey().kind().name());
                insert.setString(2, entry.getKey().host());
                insert.setString(3, entry.getKey().scopeKey());
                insert.setString(4, entry.getValue().name());
                insert.addBatch();
            }
            insert.executeBatch();
        }
    }

    static void registerGroup(Connection db, String key) throws SQLException {
        try (var sql = db.prepareStatement("""
                INSERT INTO dup_group (dupKey, groupNo)
                VALUES (?, (SELECT coalesce(max(groupNo), 0) + 1 FROM dup_group))
                ON CONFLICT(dupKey) DO NOTHING
                """)) {
            sql.setString(1, key);
            sql.executeUpdate();
        }
    }

    static void recalculate(Connection db, Analysis analysis, boolean selection, boolean duplicates, boolean migration)
            throws SQLException {
        if (!selection && !duplicates) return;
        // Bound memory by loading only one raw request at a time.
        List<String> ids = new ArrayList<>();
        try (var sql = db.createStatement(); var rows = sql.executeQuery("SELECT id FROM exchange ORDER BY captureNo")) {
            while (rows.next()) ids.add(rows.getString(1));
        }
        try (var read = db.prepareStatement("""
                 SELECT requestedAt, inScope, host, port, secure, method, url, request, responseMime,
                        editedFields, selected, note, dupExcluded
                 FROM exchange WHERE id=? AND request IS NOT NULL
                 """);
             var select = db.prepareStatement("UPDATE exchange SET selected=?, note=?, selectedByPath=? WHERE id=?");
             var duplicate = db.prepareStatement("UPDATE exchange SET dupKey=? WHERE id=?")) {
            for (String id : ids) {
                read.setString(1, id);
                try (var row = read.executeQuery()) {
                    if (!row.next()) continue;
                    var request = RequestData.from(new Capture.Request(id, row.getLong("requestedAt"), row.getBoolean("inScope"),
                            row.getString("host"), row.getInt("port"), row.getBoolean("secure"), row.getString("method"),
                            row.getString("url"), row.getBytes("request")));
                    if (selection) {
                        List<?> edits = JSON.fromJson(row.getString("editedFields"), List.class);
                        boolean keepSelection = edits.contains("selected");
                        boolean keepNote = edits.contains("note");
                        if (migration || !keepSelection && !keepNote) {
                            var result = analysis.select(request, row.getString("responseMime"));
                            select.setBoolean(1, keepSelection ? row.getBoolean("selected") : result.selected());
                            select.setString(2, keepNote ? row.getString("note") : result.note());
                            select.setBoolean(3, !keepSelection && result.selectedByPath());
                            select.setString(4, id);
                            select.executeUpdate();
                        }
                    }
                    if (duplicates) {
                        String key = analysis.duplicateKey(request, row.getBoolean("dupExcluded") ? id : null);
                        registerGroup(db, key);
                        duplicate.setString(1, key);
                        duplicate.setString(2, id);
                        duplicate.executeUpdate();
                    }
                }
            }
        }
    }

    static List<OutputSelector.Row> representatives(Connection db, boolean includeBrowserOnly) throws SQLException {
        List<OutputSelector.Row> rows = new ArrayList<>();
        try (var sql = db.createStatement(); var data = sql.executeQuery("""
                SELECT id, manualRank, captureNo, selected, source, dupKey, coalesce(transitionOverride, automaticRoute),
                       representative.value=id AS preferred
                FROM exchange LEFT JOIN dup_group USING (dupKey)
                LEFT JOIN settings AS representative ON representative.key='duplicate.representative.' || dup_group.groupNo
                """)) {
            while (data.next()) rows.add(new OutputSelector.Row(data.getString(1), data.getLong(2), data.getLong(3),
                    data.getBoolean(4), data.getString(5), data.getString(6), data.getString(7), data.getBoolean(8)));
        }
        return OutputSelector.representatives(rows, includeBrowserOnly, CaseRows.siblingOrder(db));
    }

    static void recalculateDuplicate(Connection db, Analysis analysis, String id) throws SQLException {
        try (var sql = db.prepareStatement("""
                SELECT requestedAt, inScope, host, port, secure, method, url, request, dupExcluded
                FROM exchange WHERE id=? AND request IS NOT NULL
                """)) {
            sql.setString(1, id);
            try (var row = sql.executeQuery()) {
                if (!row.next()) return;
                var request = RequestData.from(new Capture.Request(id, row.getLong("requestedAt"),
                        row.getBoolean("inScope"), row.getString("host"), row.getInt("port"), row.getBoolean("secure"),
                        row.getString("method"), row.getString("url"), row.getBytes("request")));
                String key = analysis.duplicateKey(request, row.getBoolean("dupExcluded") ? id : null);
                registerGroup(db, key);
                try (var update = db.prepareStatement("UPDATE exchange SET dupKey=? WHERE id=?")) {
                    update.setString(1, key);
                    update.setString(2, id);
                    update.executeUpdate();
                }
            }
        }
    }
}
