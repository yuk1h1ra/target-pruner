package targetpruner.core;

import com.google.gson.JsonElement;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

final class GraphQl {
    private static final Set<String> OPERATIONS = Set.of("query", "mutation", "subscription");
    private static final Pattern NAME = Pattern.compile("[_A-Za-z][_0-9A-Za-z]*");
    private static final Pattern TOKEN = Pattern.compile(
            "#[^\\r\\n]*|\\\"\\\"\\\"[\\s\\S]*?\\\"\\\"\\\"|\\\"(?:\\\\.|[^\\\"\\\\]++)*+\\\"|[_A-Za-z][_0-9A-Za-z]*|\\.\\.\\.|[^\\s,\\uFEFF]");

    private GraphQl() {}

    static String operation(String query, String explicitName, boolean endpoint) {
        List<String> tokens = TOKEN.matcher(query).results().map(result -> result.group())
                .filter(token -> !token.startsWith("#")).toList();
        if (!endpoint && (tokens.isEmpty() || !(tokens.get(0).equals("{") || OPERATIONS.contains(tokens.get(0))))) {
            return null;
        }
        if (!explicitName.isBlank()) return explicitName;
        if (tokens.isEmpty()) return null;
        String kind = tokens.get(0);
        if (OPERATIONS.contains(kind) && tokens.size() > 1 && NAME.matcher(tokens.get(1)).matches()) {
            return tokens.get(1);
        }
        if (kind.equals("{")) kind = "query";
        if (!OPERATIONS.contains(kind)) return null;
        int parentheses = 0;
        for (int i = 0; i + 1 < tokens.size(); i++) {
            switch (tokens.get(i)) {
                case "(" -> parentheses++;
                case ")" -> parentheses--;
                case "{" -> {
                    if (parentheses == 0) {
                        String field = tokens.get(i + 1);
                        if (i + 3 < tokens.size() && tokens.get(i + 2).equals(":")) field = tokens.get(i + 3);
                        return NAME.matcher(field).matches() ? kind + "{" + field + "}" : null;
                    }
                }
                default -> { }
            }
        }
        return null;
    }

    static List<String> operations(JsonElement json, boolean endpoint) {
        List<String> names = new ArrayList<>();
        Iterable<JsonElement> entries = json.isJsonArray() ? json.getAsJsonArray() : List.of(json);
        for (JsonElement entry : entries) {
            if (!entry.isJsonObject()) return List.of();
            var object = entry.getAsJsonObject();
            String name = operation(string(object.get("query")), string(object.get("operationName")), endpoint);
            if (name == null) return List.of();
            names.add(name);
        }
        return names.stream().sorted().toList();
    }

    private static String string(JsonElement value) {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : "";
    }
}
