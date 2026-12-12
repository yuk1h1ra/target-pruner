package targetpruner.core;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public record Rules(String pathIdNote, Set<String> ignoredNames, Set<String> ignoredPrefixes,
                    Set<String> staticExtensions, Set<String> staticMimeTypes,
                    Set<String> freeInputNames, Set<String> jsonActionKeys) {
    public Rules {
        java.util.Objects.requireNonNull(pathIdNote);
        ignoredNames = lower(ignoredNames);
        ignoredPrefixes = lower(ignoredPrefixes);
        staticExtensions = lower(staticExtensions);
        staticMimeTypes = lower(staticMimeTypes);
        freeInputNames = Set.copyOf(freeInputNames);
        jsonActionKeys = Set.copyOf(jsonActionKeys);
    }

    public static Rules defaults() {
        return new Rules("パスパラメーターではない場合、診断対象外です",
                Set.of("_", "v", "ver", "cb", "fbclid", "gclid", "_ga"), Set.of("utm_"),
                Set.of("css", "js", "mjs", "map", "png", "jpg", "jpeg", "gif", "svg", "ico", "webp", "avif",
                        "bmp", "woff", "woff2", "ttf", "otf", "eot", "mp3", "mp4", "webm", "wav"),
                Set.of("CSS", "SCRIPT", "IMAGE_*", "FONT_WOFF", "FONT_WOFF2", "SOUND", "VIDEO"),
                Set.of("q", "query", "keyword", "keywords", "search", "s", "word", "name", "email", "tel",
                        "comment", "message", "title", "text", "password", "token"),
                Set.of("action", "method", "op", "operation", "operationName", "cmd", "command", "mode", "type", "event"));
    }

    boolean ignored(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return ignoredNames.contains(lower) || ignoredPrefixes.stream().anyMatch(lower::startsWith);
    }

    public boolean staticMime(String mime) {
        if (mime == null) return false;
        String lower = mime.toLowerCase(Locale.ROOT);
        return staticMimeTypes.contains(lower) || staticMimeTypes.stream()
                .anyMatch(pattern -> pattern.endsWith("*") && lower.startsWith(pattern.substring(0, pattern.length() - 1)));
    }

    public boolean staticPath(String segment) {
        int dot = segment.lastIndexOf('.');
        return dot >= 0 && staticExtensions.contains(segment.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    private static Set<String> lower(Set<String> values) {
        return values.stream().map(value -> value.toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
    }

    public enum Kind { PARAM, SEGMENT }
    public enum Decision { ID, ACTION, LITERAL }
    public record OverrideKey(Kind kind, String host, String scopeKey) {
        public OverrideKey {
            host = host.toLowerCase(Locale.ROOT);
        }
    }

    Decision override(Map<OverrideKey, Decision> overrides, Kind kind, String host, String scopeKey) {
        return overrides.get(new OverrideKey(kind, host, scopeKey));
    }
}
