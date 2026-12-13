package targetpruner.store;

import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import targetpruner.core.Analysis;
import targetpruner.core.RouteTree;
import targetpruner.core.RecordingSetting;
import targetpruner.export.ExportSnapshot;
import targetpruner.model.Capture;
import targetpruner.model.ExchangeRow;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class CaseRows {
    private CaseRows() {}

    private static final String OPERATION_ORDER = "route.operationOrder";
    private static final com.google.gson.Gson ORDER_JSON = new GsonBuilder().enableComplexMapKeySerialization().create();
    private static final java.lang.reflect.Type ORDER_TYPE = new TypeToken<Map<List<String>, List<String>>>() {}.getType();
    public record Snapshot(List<ExchangeRow> rows, String display, String treeDisplay, String topUrl, Analysis analysis,
                           Map<List<String>, List<String>> siblingOrder, Map<RecordingSetting, Integer> recordingSettings) {}

    public record Detail(Capture.Request request, byte[] response, List<Analysis.Field> fields) {}

    static ExportSnapshot export(Connection db, Analysis analysis) throws SQLException {
        var snapshot = snapshot(db, analysis);
        try (var sql = db.prepareStatement("SELECT request FROM exchange WHERE id=?")) {
            return ExportSnapshot.create(snapshot.rows(), snapshot.siblingOrder(), ZoneId.systemDefault(), id -> {
                sql.setString(1, id);
                try (var row = sql.executeQuery()) {
                    return row.next() ? row.getBytes(1) : null;
                }
            });
        }
    }

    public enum Edit {
        SELECTED("selected"), NOTE("note"), TRANSITION("transitionOverride"), REVIEW("reviewCleared"),
        EXCLUDED("dupExcluded");

        private final String column;

        Edit(String column) {
            this.column = column;
        }
    }

    static Snapshot snapshot(Connection db, Analysis analysis) throws SQLException {
        List<ExchangeRow> rows = new ArrayList<>();
        try (var sql = db.createStatement(); var row = sql.executeQuery("""
                SELECT id, captureNo, manualRank, source, inScope, host, port, secure, method, url,
                       requestedAt, statusCode, length(response) AS responseLength, responseMime, selected,
                       note, exchange.dupKey, dup_group.groupNo, dupExcluded, linkConfidence, linkReason,
                       coalesce(transitionOverride, automaticRoute) AS effectiveRoute, transitionOverride IS NOT NULL AS manualTransition,
                       reviewCleared, responseOmitted, representative.value=id AS preferred
                FROM exchange LEFT JOIN dup_group USING (dupKey)
                LEFT JOIN settings AS representative ON representative.key='duplicate.representative.' || dup_group.groupNo
                ORDER BY manualRank, captureNo
                """)) {
            while (row.next()) {
                String url = row.getString("url");
                String mime = row.getString("responseMime");
                int query = url.indexOf('?');
                String path = query < 0 ? url : url.substring(0, query);
                int start = path.indexOf("://");
                if (start >= 0 && path.indexOf('/', start + 3) < 0) path = "";
                String segment = path.substring(path.lastIndexOf('/') + 1).split(";", 2)[0];
                try {
                    segment = java.net.URLDecoder.decode(segment.replace("+", "%2B"), java.nio.charset.StandardCharsets.UTF_8);
                } catch (IllegalArgumentException ignored) {
                    // A malformed escape is displayed as captured.
                }
                int status = row.getInt("statusCode");
                Integer statusCode = row.wasNull() ? null : status;
                long length = row.getLong("responseLength");
                Long responseLength = row.wasNull() ? null : length;
                long group = row.getLong("groupNo");
                Long groupNo = row.wasNull() ? null : group;
                rows.add(new ExchangeRow(row.getString("id"), row.getLong("captureNo"), row.getLong("manualRank"),
                        row.getString("source"), row.getBoolean("inScope"), row.getString("host"), row.getInt("port"),
                        row.getBoolean("secure"), row.getString("method"), url, row.getLong("requestedAt"),
                        statusCode, responseLength, mime,
                        row.getBoolean("selected"), row.getString("note"), row.getString("dupKey"),
                        groupNo, row.getBoolean("dupExcluded"), row.getString("linkConfidence"),
                        row.getString("linkReason"), row.getString("effectiveRoute"), row.getBoolean("reviewCleared"),
                        row.getBoolean("responseOmitted"), analysis.rules().staticMime(mime)
                                || analysis.rules().staticPath(segment), row.getBoolean("preferred"), row.getBoolean("manualTransition")));
            }
        }
        return new Snapshot(List.copyOf(rows), setting(db, "ui.display"), setting(db, "ui.tree"), setting(db, "path.topUrl"),
                analysis, siblingOrder(db), recordingSettings(db));
    }

    static Map<RecordingSetting, Integer> recordingSettings(Connection db) throws SQLException {
        var recording = new java.util.EnumMap<RecordingSetting, Integer>(RecordingSetting.class);
        for (var key : RecordingSetting.values()) recording.put(key, key.read(setting(db, key.key)));
        return Map.copyOf(recording);
    }

    static Detail detail(Connection db, String id, Analysis analysis) throws SQLException {
        try (var sql = db.prepareStatement("""
                SELECT requestedAt, inScope, host, port, secure, method, url, request, response
                FROM exchange WHERE id=?
                """)) {
            sql.setString(1, id);
            try (var row = sql.executeQuery()) {
                if (!row.next()) return null;
                byte[] request = row.getBytes("request");
                if (request == null) return new Detail(null, null, List.of());
                var capture = new Capture.Request(id, row.getLong("requestedAt"), row.getBoolean("inScope"),
                        row.getString("host"), row.getInt("port"), row.getBoolean("secure"),
                        row.getString("method"), row.getString("url"), request);
                return new Detail(capture, row.getBytes("response"), analysis.inspect(capture));
            }
        }
    }

    static void edit(Connection db, String id, Edit field, Object value) throws SQLException {
        String column = field.column;
        boolean tracksEdit = field == Edit.NOTE || field == Edit.SELECTED;
        String markEdited = tracksEdit ? """
                , editedFields=CASE WHEN EXISTS (SELECT 1 FROM json_each(editedFields) WHERE value='%1$s')
                       THEN editedFields ELSE json_insert(editedFields, '$[#]', '%1$s') END
                """.formatted(column) : "";
        String clearReview = field == Edit.TRANSITION ? ", reviewCleared=" + (value == null ? 0 : 1) : "";
        try (var sql = db.prepareStatement("UPDATE exchange SET " + column + "=?" + markEdited + clearReview
                + " WHERE id=?")) {
            sql.setObject(1, value);
            sql.setString(2, id);
            sql.executeUpdate();
        }
    }

    static void delete(Connection db, String id) throws SQLException {
        try (var sql = db.prepareStatement("""
                INSERT OR IGNORE INTO settings (key, value)
                SELECT 'browser.deleted.' || id, 'true' FROM exchange WHERE id=? AND source='BROWSER'
                """)) {
            sql.setString(1, id);
            sql.executeUpdate();
        }
        try (var sql = db.prepareStatement("DELETE FROM exchange WHERE id=?")) {
            sql.setString(1, id);
            sql.executeUpdate();
        }
    }

    static void prefer(Connection db, String id, boolean preferred) throws SQLException {
        try (var sql = db.prepareStatement("""
                SELECT groupNo FROM exchange JOIN dup_group USING (dupKey) WHERE id=?
                """)) {
            sql.setString(1, id);
            try (var row = sql.executeQuery()) {
                if (!row.next()) return;
                String key = "duplicate.representative." + row.getLong(1);
                setting(db, key, preferred ? id : "");
            }
        }
    }

    static void reorder(Connection db, String id, String anchor, boolean after) throws SQLException {
        var order = ranks(db);
        var moving = order.stream().filter(row -> row.id().equals(id)).findFirst().orElse(null);
        var target = order.stream().filter(row -> row.id().equals(anchor)).findFirst().orElse(null);
        if (moving == null || target == null || moving == target || !moving.path().equals(target.path())) return;
        String before = anchor;
        if (after) {
            before = null;
            for (int i = order.indexOf(target) + 1; i < order.size(); i++) {
                var next = order.get(i);
                if (next.path().equals(target.path()) && !next.id().equals(id)) {
                    before = next.id();
                    break;
                }
            }
        }
        move(db, order, id, before);
    }

    static Map<List<String>, List<String>> siblingOrder(Connection db) throws SQLException {
        String value = setting(db, OPERATION_ORDER);
        if (value.isEmpty()) return Map.of();
        Map<List<String>, List<String>> order = ORDER_JSON.fromJson(value, ORDER_TYPE);
        return Map.copyOf(order);
    }

    static void reorderOperation(Connection db, List<String> source, List<String> target, boolean after) throws SQLException {
        if (source.isEmpty() || source.size() != target.size() || source.equals(target)) return;
        var parent = source.subList(0, source.size() - 1);
        if (!parent.equals(target.subList(0, target.size() - 1))) return;
        var order = new HashMap<>(siblingOrder(db));
        // Capture order defines the default for each branch even when the branch has no direct exchanges.
        var names = new java.util.LinkedHashSet<String>();
        try (var sql = db.createStatement(); var rows = sql.executeQuery("""
                SELECT coalesce(transitionOverride, automaticRoute) FROM exchange ORDER BY captureNo
                """)) {
            while (rows.next()) {
                var path = RouteTree.path(rows.getString(1));
                if (path.size() > parent.size() && path.subList(0, parent.size()).equals(parent)) {
                    names.add(path.get(parent.size()));
                }
            }
        }
        String name = source.get(parent.size());
        String anchor = target.get(parent.size());
        if (!names.contains(name) || !names.contains(anchor)) return;
        var siblings = new ArrayList<String>();
        for (String saved : order.getOrDefault(parent, List.of())) {
            if (names.remove(saved)) siblings.add(saved);
        }
        siblings.addAll(names);
        siblings.remove(name);
        siblings.add(siblings.indexOf(anchor) + (after ? 1 : 0), name);
        order.put(List.copyOf(parent), siblings);
        setting(db, OPERATION_ORDER, ORDER_JSON.toJson(order, ORDER_TYPE));
    }

    static void attach(Connection db, String id, List<String> path) throws SQLException {
        var order = ranks(db);
        if (path.isEmpty() || order.stream().noneMatch(row -> row.path().size() >= path.size()
                && row.path().subList(0, path.size()).equals(path))) return;
        var moving = order.stream().filter(row -> row.id().equals(id)).findFirst().orElse(null);
        if (moving == null) return;
        edit(db, id, Edit.TRANSITION, String.join(" > ", path));
        if (!moving.path().equals(path)) move(db, order, id, null);
    }

    private record Rank(String id, long rank, List<String> path) {}

    private static List<Rank> ranks(Connection db) throws SQLException {
        List<Rank> order = new ArrayList<>();
        try (var sql = db.createStatement(); var row = sql.executeQuery("""
                SELECT id, manualRank, coalesce(transitionOverride, automaticRoute) FROM exchange ORDER BY manualRank, captureNo
                """)) {
            while (row.next()) order.add(new Rank(row.getString(1), row.getLong(2), RouteTree.path(row.getString(3))));
        }
        return order;
    }

    private static void move(Connection db, List<Rank> order, String id, String before) throws SQLException {
        var moving = order.stream().filter(row -> row.id().equals(id)).findFirst().orElseThrow();
        order.remove(moving);
        int index = order.size();
        if (before != null) {
            index = 0;
            while (index < order.size() && !order.get(index).id().equals(before)) index++;
            if (index == order.size()) return;
        }
        long left = index == 0 ? 0 : order.get(index - 1).rank();
        long right = index == order.size() ? left + 2000 : order.get(index).rank();
        long step = (right - left) / 2;
        try (var sql = db.prepareStatement("UPDATE exchange SET manualRank=? WHERE id=?")) {
            if (step > 0) {
                sql.setLong(1, left + step);
                sql.setString(2, moving.id());
                sql.addBatch();
            } else {
                order.add(index, moving);
                for (int i = 0; i < order.size(); i++) {
                    sql.setLong(1, (i + 1L) * 1000);
                    sql.setString(2, order.get(i).id());
                    sql.addBatch();
                }
            }
            sql.executeBatch();
        }
    }

    static String setting(Connection db, String key) throws SQLException {
        try (var sql = db.prepareStatement("SELECT value FROM settings WHERE key=?")) {
            sql.setString(1, key);
            try (var row = sql.executeQuery()) {
                return row.next() ? row.getString(1) : "";
            }
        }
    }

    static void setting(Connection db, String key, String value) throws SQLException {
        try (var sql = db.prepareStatement("""
                INSERT INTO settings VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value=excluded.value
                """)) {
            sql.setString(1, key);
            sql.setString(2, value);
            sql.executeUpdate();
        }
    }
}
