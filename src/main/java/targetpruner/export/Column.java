package targetpruner.export;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.stream.Stream;

public enum Column {
    NUMBER("No."), METHOD("メソッド"), URL("URL"), PARAMETERS("パラメーター"), ROUTE("遷移"), NOTE("備考欄"),
    CAPTURE_NUMBER("取得番号"), GROUP_NUMBER("重複番号"), GROUP_COUNT("同じグループの行数"), HOST("ホスト"),
    PATH("パス"), CONTENT_TYPE("Content-Type"), STATUS("状態コード"), TIME("取得時刻"),
    HEADERS("リクエストヘッダー"), COOKIE("Cookie"), SOURCE("通信元"), LINK_REASON("要確認の理由");

    private final String label;

    Column(String label) { this.label = label; }

    @Override public String toString() { return label; }

    public record Choice(Column column, boolean enabled) {}

    public static List<Choice> choices(String saved) {
        List<Choice> result = new ArrayList<>();
        var seen = EnumSet.noneOf(Column.class);
        for (String token : saved.split(",")) {
            String name = token.startsWith("-") ? token.substring(1) : token;
            Stream.of(values()).filter(column -> column.name().equals(name)).findFirst().ifPresent(column -> {
                if (seen.add(column)) result.add(new Choice(column, !token.startsWith("-")));
            });
        }
        for (var column : values()) {
            if (seen.add(column)) result.add(new Choice(column, column.ordinal() <= NOTE.ordinal()));
        }
        return List.copyOf(result);
    }

    public static String save(List<Choice> choices) {
        return String.join(",", choices.stream()
                .map(choice -> (choice.enabled() ? "" : "-") + choice.column().name()).toList());
    }
}
