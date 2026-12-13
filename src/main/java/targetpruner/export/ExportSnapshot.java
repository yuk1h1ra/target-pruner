package targetpruner.export;

import targetpruner.core.OutputSelector;
import targetpruner.model.ExchangeRow;

import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public record ExportSnapshot(List<Row> burp, List<Row> all) {
    public ExportSnapshot {
        burp = List.copyOf(burp);
        all = List.copyOf(all);
    }

    public record Row(int number, List<String> values) {
        public Row { values = List.copyOf(values); }

        public String value(Column column) {
            return column == Column.NUMBER ? Integer.toString(number) : values.get(column.ordinal() - 1);
        }
    }

    @FunctionalInterface
    public interface ReadRequest<E extends Exception> {
        byte[] read(String id) throws E;
    }

    public static <E extends Exception> ExportSnapshot create(List<ExchangeRow> rows,
            Map<List<String>, List<String>> siblingOrder, ZoneId zone, ReadRequest<E> requests) throws E {
        var ordered = OutputSelector.ordered(rows, siblingOrder);
        var burp = OutputSelector.fromOrdered(ordered, false);
        var all = OutputSelector.fromOrdered(ordered, true);
        Map<String, Integer> groupCounts = new HashMap<>();
        ordered.stream().filter(row -> !row.dupKey().isEmpty())
                .forEach(row -> groupCounts.merge(row.dupKey(), 1, Integer::sum));
        Map<String, List<String>> values = new HashMap<>();
        for (var representatives : List.of(burp, all)) {
            for (var row : representatives) {
                if (!values.containsKey(row.id())) {
                    values.put(row.id(), ExportValues.values(row, requests.read(row.id()),
                            groupCounts.getOrDefault(row.dupKey(), 1), zone));
                }
            }
        }
        return new ExportSnapshot(number(burp, values), number(all, values));
    }

    public List<Row> rows(boolean includeBrowserOnly) {
        return includeBrowserOnly ? all : burp;
    }

    private static List<Row> number(List<ExchangeRow> rows, Map<String, List<String>> values) {
        return java.util.stream.IntStream.range(0, rows.size())
                .mapToObj(index -> new Row(index + 1, values.get(rows.get(index).id()))).toList();
    }
}
