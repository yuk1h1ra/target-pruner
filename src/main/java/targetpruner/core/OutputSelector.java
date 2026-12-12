package targetpruner.core;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class OutputSelector {
    private OutputSelector() {}

    public record Row(String id, long manualRank, long captureNo, boolean selected, String source, String dupKey,
                      String transition, boolean preferred) implements RouteTree.Exchange {
        public Row(String id, long manualRank, long captureNo, boolean selected, String source, String dupKey) {
            this(id, manualRank, captureNo, selected, source, dupKey, null, false);
        }

        @Override public long rank() { return manualRank; }
    }

    public static List<Row> representatives(List<Row> rows, boolean includeBrowserOnly) {
        return representatives(rows, includeBrowserOnly, Map.of());
    }

    public static List<Row> representatives(List<Row> rows, boolean includeBrowserOnly,
                                            Map<List<String>, List<String>> siblingOrder) {
        var eligible = RouteTree.build(rows, siblingOrder).ordered().stream().filter(Row::selected)
                .filter(row -> includeBrowserOnly || !"BROWSER".equals(row.source())).toList();
        Map<String, String> representatives = new HashMap<>();
        for (var row : eligible) {
            if (row.preferred()) representatives.put(row.dupKey(), row.id());
            else representatives.putIfAbsent(row.dupKey(), row.id());
        }
        return eligible.stream().filter(row -> row.dupKey().isEmpty()
                || row.id().equals(representatives.get(row.dupKey()))).toList();
    }
}
