package targetpruner.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

public final class Multipart {
    private static final Pattern BOUNDARY = attribute("boundary");
    private static final Pattern NAME = attribute("name");
    private static final Pattern FILE = attribute("filename\\*?");
    private static final Pattern DISPOSITION = Pattern.compile("(?im)^Content-Disposition:[ \\t]*form-data[ \\t]*(;[^\\r\\n]*)$");
    private static final Pattern CONTENT_TYPE = Pattern.compile("(?im)^Content-Type:[ \\t]*([^\\r\\n]*)$");

    private Multipart() {}

    static List<RequestData.Parameter> parse(String contentType, byte[] body) {
        var parts = parts(contentType, body);
        return parts == null ? null : parts.stream()
                .map(part -> new RequestData.Parameter(part.name(), part.text(), part.filename() != null)).toList();
    }

    public record Part(String name, String text, String filename, String contentType, int size) {}

    public static List<Part> parts(String contentType, byte[] body) {
        String boundary = value(BOUNDARY, contentType);
        if (boundary == null || boundary.isEmpty()) return null;
        String bytes = new String(body, StandardCharsets.ISO_8859_1);
        var markers = Pattern.compile("(?:\\A|\\r\\n)--" + Pattern.quote(boundary) + "(--)?[ \\t]*(?:\\r\\n|\\z)")
                .matcher(bytes);
        if (!markers.find()) return null;
        List<Part> parts = new ArrayList<>();
        while (markers.group(1) == null) {
            int start = markers.end();
            if (!markers.find()) return null;
            int headersEnd = bytes.indexOf("\r\n\r\n", start);
            if (headersEnd < 0 || headersEnd + 4 > markers.start()) return null;
            String headers = bytes.substring(start, headersEnd);
            var disposition = DISPOSITION.matcher(headers);
            if (!disposition.find()) return null;
            String name = value(NAME, disposition.group(1));
            if (name == null) return null;
            String filename = value(FILE, disposition.group(1));
            var partType = CONTENT_TYPE.matcher(headers);
            String type = partType.find() ? partType.group(1).strip() : "application/octet-stream";
            int size = markers.start() - headersEnd - 4;
            String text = filename == null ? new String(body, headersEnd + 4, size, StandardCharsets.UTF_8) : "";
            parts.add(new Part(name, text, filename, type, size));
        }
        return parts;
    }

    private static Pattern attribute(String name) {
        return Pattern.compile(";\\s*" + name + "\\s*=\\s*(?:\"((?:\\\\.|[^\"\\\\])*)\"|([^;\\s]+))", Pattern.CASE_INSENSITIVE);
    }

    private static String value(Pattern pattern, String header) {
        var match = pattern.matcher(header);
        if (!match.find()) return null;
        return match.group(1) == null ? match.group(2) : match.group(1).replaceAll("\\\\(.)", "$1");
    }
}
