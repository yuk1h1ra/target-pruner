package targetpruner.store;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import targetpruner.core.Analysis;
import targetpruner.core.RecordingSetting;
import targetpruner.core.Rules;
import targetpruner.model.Capture;

class Replay {
    private static final String TOP = "http://shop.mock:8090/shop/measure/";

    private static Analysis keepOrderNumber(Analysis analysis) {
        var request = new Capture.Request("", 0, true, "shop.mock", 8090, false,
                "GET", TOP + "item/1", new byte[0]);
        var field = analysis.inspect(request).stream()
                .filter(item -> item.key().kind() == Rules.Kind.SEGMENT && item.value().equals("1"))
                .findFirst().orElseThrow();
        var overrides = new HashMap<>(analysis.overrides());
        overrides.put(field.key(), Rules.Decision.LITERAL);
        return new Analysis(analysis.rules(), overrides);
    }

    public static void main(String[] args) throws Exception {
        Path path = Path.of(args[0]);
        if (args.length == 1) {
            try (var store = CaseStore.create(path, "M5 measurement", System.currentTimeMillis())) {
                store.saveRules(store.analysis(), TOP, false, false);
            }
            return;
        }
        long now;
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + path);
             var sql = db.createStatement();
             var rows = sql.executeQuery("""
                     SELECT max((SELECT max(receivedAt) FROM browser_event),
                                (SELECT max(requestedAt) FROM exchange)) + 15000
                     """)) {
            rows.next();
            now = rows.getLong(1);
        }
        try (var store = CaseStore.open(path)) {
            var analysis = store.analysis();
            if (args.length == 5 && args[4].equals("--detail-page-as-literal")) {
                analysis = keepOrderNumber(analysis);
            }
            store.saveRules(analysis, TOP, false, false, Map.of(
                    RecordingSetting.BEFORE, Integer.parseInt(args[1]),
                    RecordingSetting.AFTER, Integer.parseInt(args[2]),
                    RecordingSetting.ACTION, Integer.parseInt(args[3])));
            long[] timings = new long[11];
            for (int i = 0; i < timings.length; i++) {
                long started = System.nanoTime();
                store.record(null, analysis, now, url -> url.startsWith(TOP));
                timings[i] = System.nanoTime() - started;
            }
            System.out.printf(Locale.ROOT, "first_ms=%.2f steady_ms=%s%n", timings[0] / 1e6,
                    java.util.Arrays.stream(timings).skip(1)
                            .mapToObj(n -> String.format(Locale.ROOT, "%.2f", n / 1e6)).toList());
        }
    }
}
