package targetpruner.store;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import targetpruner.core.RecordingSetting;

/** Rebuilds the browser links of a copied M7 case; an optional second argument sets the action window in ms. */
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
            if (args.length == 2) {
                store.saveRules(store.analysis(), TOP, false, false,
                        Map.of(RecordingSetting.ACTION, Integer.parseInt(args[1])));
            }
            store.record(null, store.analysis(), now, url -> SCOPE.stream().anyMatch(url::startsWith));
        }
    }
}
