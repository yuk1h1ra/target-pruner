package targetpruner.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

final class Multipart {
    private static final Pattern BOUNDARY = attribute("boundary");
    private static final Pattern NAME = attribute("name");
    private static final Pattern FILE = attribute("filename\\*?");
    private static final Pattern DISPOSITION = Pattern.compile("(?im)^Content-Disposition:[ \\t]*form-data[ \\t]*(;[^\\r\\n]*)$");

    private Multipart() {}

    static List<RequestData.Parameter> parse(String contentType, byte[] body) {
        String boundary = value(BOUNDARY, contentType);
        if (boundary == null || boundary.isEmpty()) return null;
        String bytes = new String(body, StandardCharsets.ISO_8859_1);
        var markers = Pattern.compile("(?:\\A|\\r\\n)--" + Pattern.quote(boundary) + "(--)?[ \\t]*(?:\\r\\n|\\z)")
                .matcher(bytes);
        if (!markers.find()) return null;
        List<RequestData.Parameter> parameters = new ArrayList<>();
        while (markers.group(1) == null) {
            int start = markers.end();
            if (!markers.find()) return null;
            int headersEnd = bytes.indexOf("\r\n\r\n", start);
            if (headersEnd < 0 || headersEnd + 4 > markers.start()) return null;
            var disposition = DISPOSITION.matcher(bytes.substring(start, headersEnd));
            if (!disposition.find()) return null;
            String name = value(NAME, disposition.group(1));
            if (name == null) return null;
            boolean file = value(FILE, disposition.group(1)) != null;
            String text = file ? "" : new String(body, headersEnd + 4, markers.start() - headersEnd - 4, StandardCharsets.UTF_8);
            parameters.add(new RequestData.Parameter(name, text, file));
        }
        return parameters;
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
