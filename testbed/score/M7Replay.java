package targetpruner.store;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import targetpruner.core.RecordingSetting;
import targetpruner.export.Column;
import targetpruner.export.CsvWriter;

/**
 * Rebuilds the browser links of a copied M7 case. Optional arguments: a number sets the action window in ms,
 * and a path ending in .csv saves the default six export columns there.
 */
class M7Replay {
    private static final String TOP = "http://shop.mock:8090/shop/";
    private static final List<String> SCOPE = List.of(
            "http://shop.mock:8090/shop/", "http://sso.mock:8091/", "http://127.0.0.1:8090/shop/");

    public static void main(String[] args) throws Exception {
        Path path = Path.of(args[0]);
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
            String csv = null;
            for (String arg : List.of(args).subList(1, args.length)) {
                if (arg.endsWith(".csv")) {
                    csv = arg;
                } else {
                    store.saveRules(store.analysis(), TOP, false, false,
                            Map.of(RecordingSetting.ACTION, Integer.parseInt(arg)));
                }
            }
            store.record(null, store.analysis(), now, url -> SCOPE.stream().anyMatch(url::startsWith));
            if (csv != null) {
                var columns = List.of(Column.NUMBER, Column.METHOD, Column.URL, Column.PARAMETERS, Column.ROUTE,
                        Column.NOTE);
                CsvWriter.save(Path.of(csv), columns, store.export(store.analysis()).rows(false));
            }
        }
    }
}
