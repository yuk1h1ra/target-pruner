package targetpruner.store;

import com.google.gson.Gson;
import targetpruner.capture.BrowserBridge.Batch;
import targetpruner.core.Analysis;
import targetpruner.core.BrowserRoutes;
import targetpruner.core.RequestMatcher;
import targetpruner.core.RecordingSetting;
import targetpruner.core.SequenceTracker;
import targetpruner.model.Capture;

import java.net.URI;
import java.sql.*;
import java.util.*;
import java.util.function.Predicate;

final class BrowserRecording {
    private static final Gson JSON = new Gson();
    static final String REPEATED = "繰り返しの通信（自動更新の可能性）";
    private BrowserRecording() {}

    static void create(Statement sql) throws SQLException {
        sql.execute("""
                CREATE TABLE browser_event (session TEXT NOT NULL, seq INTEGER NOT NULL, payload TEXT NOT NULL,
                    receivedAt INTEGER NOT NULL, PRIMARY KEY(session, seq))
                """);
        sql.execute("""
                CREATE TABLE gap (session TEXT NOT NULL, firstSeq INTEGER NOT NULL, lastSeq INTEGER NOT NULL,
                    timeFrom INTEGER NOT NULL, timeTo INTEGER NOT NULL, PRIMARY KEY(session, firstSeq, lastSeq))
                """);
    }

    static void insert(Connection db, Batch batch, long now) throws SQLException {
        try (var sql = db.prepareStatement("INSERT OR IGNORE INTO browser_event VALUES (?, ?, ?, ?)")) {
            sql.setString(1, batch.browserSessionId());
            sql.setLong(4, now);
            for (var event : batch.events()) {
                sql.setLong(2, event.seq());
                sql.setString(3, JSON.toJson(event));
                sql.addBatch();
            }
            sql.executeBatch();
        }
        CaseRows.setting(db, "bridge.lastReceived", Long.toString(now));
    }

    record Refresh(SequenceTracker.Receipt receipt, long nextAt) {}

    static Refresh refresh(Connection db, Analysis analysis, long now, Predicate<String> inScope,
                                           String reportingSession) throws SQLException {
        var sessions = new LinkedHashMap<String, List<SequenceTracker.Received>>();
        var events = new ArrayList<BrowserRoutes.Recorded>();
        try (var sql = db.createStatement(); var rows = sql.executeQuery("SELECT * FROM browser_event ORDER BY session, seq")) {
            while (rows.next()) {
                String session = rows.getString("session");
                var event = JSON.fromJson(rows.getString("payload"), BrowserRoutes.Event.class);
                sessions.computeIfAbsent(session, ignored -> new ArrayList<>())
                        .add(new SequenceTracker.Received(event, rows.getLong("receivedAt")));
                events.add(new BrowserRoutes.Recorded(session, event));
            }
        }
        var receipts = new HashMap<String, SequenceTracker.Receipt>();
        long nextAt = Long.MAX_VALUE;
        try (var insert = db.prepareStatement("INSERT OR IGNORE INTO gap VALUES (?, ?, ?, ?, ?)")) {
            for (var session : sessions.entrySet()) {
                var receipt = SequenceTracker.receipt(session.getValue(), now);
                receipts.put(session.getKey(), receipt);
                if (!receipt.missing().isEmpty()) nextAt = Math.min(nextAt, now + 10_000);
                insert.setString(1, session.getKey());
                for (var gap : receipt.gaps()) {
                    insert.setLong(2, gap.first());
                    insert.setLong(3, gap.last());
                    insert.setLong(4, gap.timeFrom());
                    insert.setLong(5, gap.timeTo());
                    insert.addBatch();
                }
            }
            insert.executeBatch();
        }
        var timings = CaseRows.recordingSettings(db);
        long before = timings.get(RecordingSetting.BEFORE);
        long after = timings.get(RecordingSetting.AFTER);
        long grace = timings.get(RecordingSetting.GRACE);
        long window = timings.get(RecordingSetting.ACTION);
        long nav = timings.get(RecordingSetting.NAVIGATION);
        long lastReceived = setting(db, "bridge.lastReceived", 0);
        long offline = timings.get(RecordingSetting.offlineFor(pairedOrigin(db)));
        var routes = new BrowserRoutes(events, CaseRows.setting(db, "path.topUrl"), analysis, window, nav);
        var observations = routes.observations();
        var exchangeKeys = new HashMap<String, String>();
        var exchanges = proxyRequests(db, exchangeKeys, Math.min(now - before - grace, events.stream()
                .mapToLong(row -> row.event().time()).min().orElse(now) - before - grace));
        var matches = RequestMatcher.match(exchanges, observations.stream().map(BrowserRoutes.Observation::request).toList(),
                before, after);
        var observed = new HashMap<String, BrowserRoutes.Observation>();
        observations.forEach(obs -> observed.put(obs.request().id(), obs));
        var matched = new HashMap<String, RequestMatcher.Match>();
        var used = new HashSet<String>();
        var browserToExchange = new HashMap<String, String>();
        matches.forEach(match -> {
            matched.put(match.exchange(), match);
            used.add(match.browser());
            browserToExchange.put(match.browser(), match.exchange());
        });
        var repeated = BrowserRoutes.repeated(observations, obs -> {
            String key = exchangeKeys.get(browserToExchange.get(obs.request().id()));
            return key != null ? key : routes.dupKey(obs.request());
        }, timings.get(RecordingSetting.REPEAT));
        try (var update = db.prepareStatement("""
                UPDATE exchange SET source=?, browserRequestId=?, automaticRoute=?, linkConfidence=?, linkReason=?
                WHERE id=? AND (source IS NOT ? OR browserRequestId IS NOT ? OR automaticRoute IS NOT ?
                                OR linkConfidence IS NOT ? OR linkReason IS NOT ?)
                """)) {
            for (var exchange : exchanges) {
                var match = matched.get(exchange.id());
                BrowserRoutes.Link link;
                if (match != null) {
                    link = observed.get(match.browser()).link();
                    if (match.estimated()) link = link.lower("同じ通信が複数");
                    link = repeat(link, repeated.contains(match.browser()));
                } else if (exchange.time() <= lastReceived + offline && now - exchange.time() >= before + grace) {
                    link = routes.fallback(exchange.time());
                } else {
                    link = new BrowserRoutes.Link("", "NONE", exchange.time() > lastReceived + offline
                            ? "ブラウザー未接続" : "突き合わせ待ち");
                    if (exchange.time() <= lastReceived + offline) nextAt = Math.min(nextAt, exchange.time() + before + grace);
                }
                link = checkGap(link, exchange.time(), match == null ? null : match.browser(), receipts);
                queueLink(update, exchange.id(), match == null ? "BURP" : "BOTH", match == null ? null : match.browser(), link);
            }
            update.executeBatch();
        }
        browserOnly(db, observations, used, repeated, receipts, now, after + grace, inScope, analysis);
        for (var observedRequest : observations) {
            if (observedRequest.done() != null && !used.contains(observedRequest.request().id())) {
                long deadline = observedRequest.request().time() + after + grace;
                if (deadline > now) nextAt = Math.min(nextAt, deadline);
            }
        }
        return new Refresh(receipts.getOrDefault(reportingSession, SequenceTracker.receipt(List.of(), now)), nextAt);
    }

    private static String pairedOrigin(Connection db) throws SQLException {
        try (var sql = db.createStatement(); var rows = sql.executeQuery("SELECT pairedOrigin FROM meta")) {
            return rows.next() ? rows.getString(1) : null;
        }
    }

    private static long setting(Connection db, String name, long fallback) throws SQLException {
        String value = CaseRows.setting(db, name);
        if (value.isBlank()) return fallback;
        try {
            return Math.max(0, Long.parseLong(value));
        } catch (NumberFormatException invalid) {
            return fallback;
        }
    }

    private static BrowserRoutes.Link repeat(BrowserRoutes.Link link, boolean repeated) {
        return repeated && link.confidence().equals("CONFIRMED") ? link.lower(REPEATED) : link;
    }

    private static List<RequestMatcher.Request> proxyRequests(Connection db, Map<String, String> dupKeys, long since)
            throws SQLException {
        var requests = new ArrayList<RequestMatcher.Request>();
        try (var sql = db.prepareStatement("""
                SELECT id, method, url, requestedAt, matchDigest, dupKey FROM exchange
                WHERE source<>'BROWSER' AND requestedAt>=?
                """)) {
            sql.setLong(1, since);
            try (var rows = sql.executeQuery()) {
                while (rows.next()) {
                    try {
                        RequestMatcher.normalize(rows.getString(3));
                        requests.add(new RequestMatcher.Request(rows.getString(1), rows.getString(2), rows.getString(3),
                                rows.getLong(4), rows.getString(5)));
                        String dupKey = rows.getString(6);
                        if (dupKey != null && !dupKey.isEmpty()) dupKeys.put(rows.getString(1), dupKey);
                    } catch (IllegalArgumentException | NullPointerException invalid) {
                        // Keep non-HTTP targets captured by Burp in the list.
                    }
                }
            }
        }
        return requests;
    }

    private static BrowserRoutes.Link checkGap(BrowserRoutes.Link link, long time, String browser,
                                                Map<String, SequenceTracker.Receipt> receipts) {
        Collection<SequenceTracker.Receipt> ranges = receipts.values();
        if (browser != null) ranges = List.of(receipts.get(browser.substring(0, browser.lastIndexOf(':'))));
        return ranges.stream().flatMap(receipt -> receipt.gaps().stream()).anyMatch(gap -> gap.contains(time))
                ? link.lower("記録の欠落") : link;
    }

    private static void queueLink(PreparedStatement update, String id, String source, String browser,
                                  BrowserRoutes.Link link) throws SQLException {
        for (int offset : new int[] {0, 6}) {
            update.setString(1 + offset, source);
            update.setString(2 + offset, browser);
            update.setString(3 + offset, link.route());
            update.setString(4 + offset, link.confidence());
            update.setString(5 + offset, link.reason());
        }
        update.setString(6, id);
        update.addBatch();
    }

    private static void browserOnly(Connection db, List<BrowserRoutes.Observation> observations, Set<String> used,
                                    Set<String> repeated,
                                    Map<String, SequenceTracker.Receipt> receipts, long now, long grace,
                                    Predicate<String> inScope, Analysis analysis) throws SQLException {
        long next;
        long rank;
        try (var statement = db.createStatement();
             var rows = statement.executeQuery("SELECT nextCaptureNo, (SELECT coalesce(max(manualRank),0) FROM exchange) FROM meta")) {
            rows.next();
            next = rows.getLong(1);
            rank = rows.getLong(2);
        }
        try (var insert = db.prepareStatement("""
                INSERT INTO exchange (id, captureNo, manualRank, source, inScope, host, port, secure, method, url,
                    requestedAt, statusCode, browserRequestId, automaticRoute, linkConfidence, linkReason,
                    selected, note, selectedByPath)
                VALUES (?, ?, ?, 'BROWSER', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT(id) DO UPDATE SET
                    automaticRoute=excluded.automaticRoute, linkConfidence=excluded.linkConfidence, linkReason=excluded.linkReason
                WHERE automaticRoute IS NOT excluded.automaticRoute OR linkConfidence IS NOT excluded.linkConfidence
                    OR linkReason IS NOT excluded.linkReason
                RETURNING captureNo
                """);
             var delete = db.prepareStatement("DELETE FROM exchange WHERE id=? AND source='BROWSER'");
             var suppression = db.prepareStatement("SELECT 1 FROM settings WHERE key=?")) {
            for (var obs : observations) {
                var request = obs.request();
                var done = obs.done();
                String id = java.util.UUID.nameUUIDFromBytes(("browser:" + request.id())
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
                if (used.contains(request.id())) {
                    delete.setString(1, id);
                    delete.addBatch();
                    continue;
                }
                if (done == null || done.fromCache() || done.error() != null || now - request.time() < grace) continue;
                suppression.setString(1, "browser.deleted." + id);
                try (var removed = suppression.executeQuery()) {
                    if (removed.next()) continue;
                }
                var url = URI.create(request.url());
                boolean secure = "https".equalsIgnoreCase(url.getScheme());
                var link = checkGap(repeat(obs.link(), repeated.contains(request.id())), request.time(), request.id(),
                        receipts);
                boolean scoped = inScope.test(request.url());
                int port = url.getPort() < 0 ? (secure ? 443 : 80) : url.getPort();
                var selection = analysis.classify(new Capture.Request(id, request.time(), scoped, url.getHost(), port,
                        secure, request.method(), request.url(), new byte[0])).selection();
                insert.setString(1, id);
                insert.setLong(2, next);
                insert.setLong(3, rank + 1000);
                insert.setBoolean(4, scoped);
                insert.setString(5, url.getHost());
                insert.setInt(6, port);
                insert.setBoolean(7, secure);
                insert.setString(8, request.method());
                insert.setString(9, request.url());
                insert.setLong(10, request.time());
                insert.setObject(11, done.statusCode());
                insert.setString(12, request.id());
                insert.setString(13, link.route());
                insert.setString(14, link.confidence());
                insert.setString(15, link.reason());
                insert.setBoolean(16, selection.selected());
                insert.setString(17, selection.note());
                insert.setBoolean(18, selection.selectedByPath());
                try (var result = insert.executeQuery()) {
                    if (result.next() && result.getLong(1) == next) {
                        next++;
                        rank += 1000;
                    }
                }
            }
            delete.executeBatch();
        }
        try (var sql = db.prepareStatement("UPDATE meta SET nextCaptureNo=? WHERE nextCaptureNo<>?")) {
            sql.setLong(1, next);
            sql.setLong(2, next);
            sql.executeUpdate();
        }
    }
}
