package targetpruner.store;

import targetpruner.core.Analysis;
import targetpruner.model.Capture;
import targetpruner.model.ExchangeRow;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public final class CaseRows {
    private CaseRows() {}

    public record Snapshot(List<ExchangeRow> rows, String display, String topUrl, Analysis analysis) {}

    public record Detail(Capture.Request request, byte[] response, List<Analysis.Field> fields) {}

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
                       transitionOverride, reviewCleared, responseOmitted
                FROM exchange LEFT JOIN dup_group USING (dupKey) ORDER BY manualRank, captureNo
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
                        row.getString("linkReason"), row.getString("transitionOverride"), row.getBoolean("reviewCleared"),
                        row.getBoolean("responseOmitted"), analysis.rules().staticMime(mime)
                                || analysis.rules().staticPath(segment)));
            }
        }
        return new Snapshot(List.copyOf(rows), setting(db, "ui.display"), setting(db, "path.topUrl"), analysis);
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
        String clearReview = field == Edit.TRANSITION && value != null ? ", reviewCleared=1" : "";
        try (var sql = db.prepareStatement("UPDATE exchange SET " + column + "=?" + markEdited + clearReview
                + " WHERE id=?")) {
            sql.setObject(1, value);
            sql.setString(2, id);
            sql.executeUpdate();
        }
    }

    static void delete(Connection db, String id) throws SQLException {
        try (var sql = db.prepareStatement("DELETE FROM exchange WHERE id=?")) {
            sql.setString(1, id);
            sql.executeUpdate();
        }
    }

    static void move(Connection db, Set<String> ids, String before, String groupMember) throws SQLException {
        record Rank(String id, long rank, String group) {}
        List<Rank> order = new ArrayList<>();
        try (var sql = db.createStatement(); var row = sql.executeQuery("""
                SELECT id, manualRank, dupKey FROM exchange ORDER BY manualRank, captureNo
                """)) {
            while (row.next()) order.add(new Rank(row.getString(1), row.getLong(2), row.getString(3)));
        }
        if (groupMember != null) {
            String key = order.stream().filter(row -> row.id().equals(groupMember)).map(Rank::group).findFirst().orElse("");
            if (key.isEmpty()) return;
            before = order.stream().filter(row -> row.group().equals(key)).findFirst().orElseThrow().id();
        }
        if (before != null && ids.contains(before)) return;
        List<Rank> moving = order.stream().filter(row -> ids.contains(row.id())).toList();
        if (moving.isEmpty()) return;
        order.removeAll(moving);
        int index = order.size();
        if (before != null) {
            index = 0;
            while (index < order.size() && !order.get(index).id().equals(before)) index++;
            if (index == order.size()) return;
        }
        long left = index == 0 ? 0 : order.get(index - 1).rank();
        long right = index == order.size() ? left + (moving.size() + 1L) * 1000 : order.get(index).rank();
        long step = (right - left) / (moving.size() + 1L);
        try (var sql = db.prepareStatement("UPDATE exchange SET manualRank=? WHERE id=?")) {
            if (step > 0) {
                for (Rank row : moving) {
                    left += step;
                    sql.setLong(1, left);
                    sql.setString(2, row.id());
                    sql.addBatch();
                }
            } else {
                order.addAll(index, moving);
                for (int i = 0; i < order.size(); i++) {
                    sql.setLong(1, (i + 1L) * 1000);
                    sql.setString(2, order.get(i).id());
                    sql.addBatch();
                }
            }
            sql.executeBatch();
        }
    }

    private static String setting(Connection db, String key) throws SQLException {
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
