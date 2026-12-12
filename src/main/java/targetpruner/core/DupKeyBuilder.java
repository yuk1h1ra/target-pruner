package targetpruner.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

final class DupKeyBuilder {
    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();
    private static final Pattern ACTION = Pattern.compile("[A-Za-z][A-Za-z_-]{0,31}");
    private static final Pattern PROPERTY = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private final RequestData request;
    private final Rules rules;
    private final Map<Rules.OverrideKey, Rules.Decision> overrides;
    private List<Analysis.Field> inspection;

    DupKeyBuilder(RequestData request, Rules rules, Map<Rules.OverrideKey, Rules.Decision> overrides) {
        this.request = request;
        this.rules = rules;
        this.overrides = overrides;
    }

    String key(List<List<String>> path, String excludedId) {
        Map<String, Values> query = parameters(request.query());
        List<?> body = body();
        if (request.method().equals("GET")) {
            String operation = GraphQl.operation(queryValue("query"), queryValue("operationName"), endpoint());
            if (operation != null) {
                query.keySet().removeAll(Set.of("query", "operationName", "variables", "extensions"));
                body = List.of("G", List.of(operation), body);
            } else if (endpoint() || !queryValue("operationName").isEmpty()) {
                body = List.of("G?", request.query(), body);
            }
        }
        List<Object> components = new ArrayList<>(List.of(request.method(), request.secure() ? "https" : "http",
                request.host(), request.port(), path, query, body));
        if (excludedId != null) components.add(excludedId);
        return JSON.toJson(components);
    }

    void inspect(List<Analysis.Field> fields) {
        inspection = fields;
        boolean graphql = request.method().equals("GET")
                && GraphQl.operation(queryValue("query"), queryValue("operationName"), endpoint()) != null;
        parameters(graphql ? request.query().stream()
                .filter(parameter -> !Set.of("query", "operationName", "variables", "extensions").contains(parameter.name()))
                .toList() : request.query());
        if (graphql) fields.add(new Analysis.Field("GraphQL", GraphQl.operation(queryValue("query"),
                queryValue("operationName"), endpoint()), "動作", null, false));
        var bodyKey = body();
        if (!bodyKey.isEmpty() && "G".equals(bodyKey.get(0))) {
            fields.add(new Analysis.Field("GraphQL", bodyKey.get(1).toString(), "動作", null, false));
        } else if (!bodyKey.isEmpty() && "B".equals(bodyKey.get(0))) {
            fields.add(new Analysis.Field("本文", "", "解析できません", null, false));
        }
    }

    private String queryValue(String name) {
        return request.query().stream().filter(parameter -> parameter.name().equals(name))
                .map(RequestData.Parameter::value).findFirst().orElse("");
    }

    private boolean endpoint() {
        return request.lastSegment().equals("graphql");
    }

    private List<?> body() {
        byte[] bytes = request.body();
        if (bytes.length == 0) return List.of();
        String mediaType = request.contentType().split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
        if (mediaType.equals("application/x-www-form-urlencoded")) {
            return List.of("F", parameters(RequestData.parameters(new String(bytes, StandardCharsets.UTF_8))));
        }
        if (mediaType.equals("multipart/form-data")) {
            var parts = Multipart.parse(request.contentType(), bytes);
            if (parts != null) return List.of("M", parameters(parts));
        }
        if (mediaType.equals("application/json") || mediaType.endsWith("+json")) {
            try {
                var json = JSON.fromJson(new String(bytes, StandardCharsets.UTF_8), JsonElement.class);
                if (json != null) {
                    var operations = GraphQl.operations(json, endpoint());
                    if (!operations.isEmpty()) return List.of("G", operations);
                    if (!endpoint()) {
                        Map<String, Values> leaves = new TreeMap<>();
                        if (collectLeaves(json, "$", "", leaves, 0)) return List.of("J", leaves);
                    }
                }
            } catch (JsonParseException failure) {
                // Preserve identity by raw body when the format cannot be interpreted.
            }
        }
        return List.of("B", digest(bytes));
    }

    private Map<String, Values> parameters(List<RequestData.Parameter> parameters) {
        Map<String, Values> values = new TreeMap<>();
        for (var parameter : parameters) {
            String name = parameter.name();
            if (rules.ignored(name)) {
                if (inspection != null) inspection.add(new Analysis.Field(name, parameter.value(), "業務外", null, false));
                continue;
            }
            var entry = values.computeIfAbsent(name, key -> new Values());
            if (parameter.file()) {
                entry.file = true;
                if (inspection != null) inspection.add(new Analysis.Field(name, parameter.value(), "ファイル", null, false));
            }
            else recordAction(entry, name, parameter.value(), !rules.freeInputNames().contains(name));
        }
        return values;
    }

    private boolean collectLeaves(JsonElement element, String path, String name, Map<String, Values> leaves, int depth) {
        if (depth > 128) return false;
        if (element.isJsonObject() && !element.getAsJsonObject().isEmpty()) {
            for (var entry : element.getAsJsonObject().entrySet()) {
                String property = entry.getKey();
                String suffix = PROPERTY.matcher(property).matches() ? "." + property : "[" + JSON.toJson(property) + "]";
                if (!collectLeaves(entry.getValue(), path + suffix, property, leaves, depth + 1)) return false;
            }
        } else if (element.isJsonArray() && !element.getAsJsonArray().isEmpty()) {
            for (JsonElement item : element.getAsJsonArray()) {
                if (!collectLeaves(item, path + "[*]", name, leaves, depth + 1)) return false;
            }
        } else {
            var values = leaves.computeIfAbsent(path, key -> new Values());
            if (element.isJsonPrimitive()) recordAction(values, path, element.getAsString(), rules.jsonActionKeys().contains(name));
            else if (inspection != null) inspection.add(new Analysis.Field(path, element.toString(), "値", null, false));
        }
        return true;
    }

    private void recordAction(Values values, String scopeKey, String value, boolean automatic) {
        var key = new Rules.OverrideKey(Rules.Kind.PARAM, request.host(), scopeKey);
        var decision = overrides.get(key);
        boolean action = decision == Rules.Decision.ACTION || decision == null && automatic && ACTION.matcher(value).matches();
        if (action) {
            values.actions.add(value);
        }
        if (inspection != null) {
            inspection.add(new Analysis.Field(scopeKey, value, action ? "動作" : "値", key, decision != null));
        }
    }

    private static String digest(byte[] body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static final class Values {
        private final Set<String> actions = new TreeSet<>();
        private boolean file;
    }
}
