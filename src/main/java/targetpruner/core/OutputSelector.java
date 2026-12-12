package targetpruner.core;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;

public final class OutputSelector {
    private OutputSelector() {}

    public record Row(String id, long manualRank, long captureNo, boolean selected, String source, String dupKey) {}

    public static List<Row> representatives(List<Row> rows, boolean includeBrowserOnly) {
        var seen = new HashSet<String>();
        return rows.stream().filter(Row::selected)
                .filter(row -> includeBrowserOnly || !"BROWSER".equals(row.source()))
                .sorted(Comparator.comparingLong(Row::manualRank).thenComparingLong(Row::captureNo))
                .filter(row -> row.dupKey().isEmpty() || seen.add(row.dupKey())).toList();
    }
}
