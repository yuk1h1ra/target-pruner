package targetpruner.ui;

import targetpruner.model.ExchangeRow;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class DuplicateDisplay {
    private final Map<String, String> representatives = new HashMap<>();
    private final Map<String, Integer> sizes = new HashMap<>();

    DuplicateDisplay(List<ExchangeRow> ordered) {
        for (var row : ordered) {
            if (row.dupKey().isEmpty()) continue;
            sizes.merge(row.dupKey(), 1, Integer::sum);
            if (row.preferred()) representatives.put(row.dupKey(), row.id());
            else representatives.putIfAbsent(row.dupKey(), row.id());
        }
    }

    boolean duplicate(ExchangeRow row) {
        return sizes.getOrDefault(row.dupKey(), 0) > 1;
    }

    boolean representative(ExchangeRow row) {
        return !duplicate(row) || row.id().equals(representatives.get(row.dupKey()));
    }

    String label(ExchangeRow row) {
        if (row.group() == null) return "";
        return (duplicate(row) && representative(row) ? "★ " : "") + row.group();
    }
}
