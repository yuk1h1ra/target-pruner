package targetpruner.core;

import targetpruner.model.Capture;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public record RequestData(String method, boolean inScope, String host, int port, boolean secure,
                          List<String> path, List<Parameter> query, String contentType, byte[] body) {

    public static RequestData from(Capture.Request request) {
        String url = request.url();
        int authority = url.indexOf("://");
        int start = authority < 0 ? 0 : authority + 3;
        int queryAt = url.indexOf('?', start);
        int pathAt = authority < 0 ? 0 : url.indexOf('/', start);
        int pathEnd = queryAt < 0 ? url.length() : queryAt;
        String rawPath = pathAt < 0 || pathAt >= pathEnd ? "/" : url.substring(pathAt, pathEnd);
        List<String> path = Arrays.stream(rawPath.split("/", -1))
                .map(segment -> segment.split(";", 2)[0])
                .map(segment -> decode(segment.replace("+", "%2B"), segment)).toList();
        List<Parameter> query = queryAt < 0 ? List.of() : parameters(url.substring(queryAt + 1));
        byte[] raw = request.bytes();
        String contentType = "";
        byte[] body = new byte[0];
        int bodyOffset = bodyOffset(raw);
        if (bodyOffset >= 0) {
            for (String header : new String(raw, 0, bodyOffset, StandardCharsets.ISO_8859_1).split("\\r?\\n")) {
                int colon = header.indexOf(':');
                if (colon > 0 && header.substring(0, colon).equalsIgnoreCase("Content-Type")) {
                    contentType = header.substring(colon + 1).strip();
                }
            }
            body = Arrays.copyOfRange(raw, bodyOffset, raw.length);
        }
        return new RequestData(request.method().toUpperCase(Locale.ROOT), request.inScope(),
                request.host().toLowerCase(Locale.ROOT), request.port(), request.secure(), path, query, contentType, body);
    }

    private static int bodyOffset(byte[] raw) {
        for (int i = 1; i < raw.length; i++) {
            if (raw[i - 1] == '\n' && (raw[i] == '\n' || raw[i] == '\r' && i + 1 < raw.length && raw[i + 1] == '\n')) {
                return raw[i] == '\n' ? i + 1 : i + 2;
            }
        }
        return -1;
    }

    record Parameter(String name, String value, boolean file) {}

    static List<Parameter> parameters(String query) {
        List<Parameter> parameters = new ArrayList<>();
        for (String part : query.split("&")) {
            if (part.isEmpty()) continue;
            String[] pair = part.split("=", 2);
            parameters.add(new Parameter(decode(pair[0], pair[0]),
                    pair.length == 1 ? "" : decode(pair[1], pair[1]), false));
        }
        return parameters;
    }

    private static String decode(String text, String fallback) {
        try {
            return URLDecoder.decode(text, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException failure) {
            return fallback;
        }
    }

    String lastSegment() {
        return path.get(path.size() - 1);
    }
}
