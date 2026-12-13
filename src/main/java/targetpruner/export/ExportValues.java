package targetpruner.export;

import targetpruner.core.Multipart;
import targetpruner.core.RequestData;
import targetpruner.model.ExchangeRow;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

final class ExportValues {
    private static final Pattern DIGITS = Pattern.compile("[0-9]+");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private ExportValues() {}

    static List<String> values(ExchangeRow row, byte[] bytes, int groupCount, ZoneId zone) {
        String target = row.target();
        int queryAt = target.indexOf('?');
        String path = queryAt < 0 ? target : target.substring(0, queryAt);
        String query = queryAt < 0 ? "" : target.substring(queryAt + 1);
        String host = row.host();
        if (host.indexOf(':') >= 0 && !host.startsWith("[")) host = "[" + host + "]";
        if (row.port() > 0 && row.port() != (row.secure() ? 443 : 80)) host += ":" + row.port();
        String url = (row.secure() ? "https://" : "http://") + host + path
                + (queryAt < 0 ? "" : "?" + maskedQuery(query));
        int offset = bytes == null ? -1 : RequestData.bodyOffset(bytes);
        List<String> headers = bytes == null ? List.of() : new String(bytes, 0, offset < 0 ? bytes.length : offset,
                StandardCharsets.ISO_8859_1).lines().skip(1).filter(line -> !line.isEmpty()).toList();
        String type = String.join(", ", headerValues(headers, "Content-Type"));
        String parameters = row.method().equalsIgnoreCase("GET") ? query
                : offset < 0 ? "" : body(type, Arrays.copyOfRange(bytes, offset, bytes.length));
        String note = row.note();
        if (row.needsReview()) note += (note.isEmpty() ? "" : "／") + "遷移要確認";
        String source = switch (row.source()) {
            case "BROWSER" -> "Burp 未通過";
            case "BOTH" -> "両方";
            default -> "Burp";
        };
        return List.of(row.method(), url, parameters, Objects.toString(row.transition(), ""), note,
                Long.toString(row.captureNo()), Objects.toString(row.group(), ""), Integer.toString(groupCount), host,
                path, type, Objects.toString(row.status(), ""), TIME.withZone(zone).format(Instant.ofEpochMilli(row.requestedAt())),
                String.join("\n", headers), String.join("; ", headerValues(headers, "Cookie")), source,
                Objects.toString(row.reason(), ""));
    }

    private static String maskedQuery(String query) {
        String[] parts = query.split("&", -1);
        for (int i = 0; i < parts.length; i++) {
            int separator = parts[i].indexOf('=');
            if (separator < 0) continue;
            String value = parts[i].substring(separator + 1);
            parts[i] = parts[i].substring(0, separator + 1)
                    + (DIGITS.matcher(value).matches() ? "{数値}" : "{文字列}");
        }
        return String.join("&", parts);
    }

    private static List<String> headerValues(List<String> headers, String name) {
        return headers.stream().filter(line -> line.regionMatches(true, 0, name + ":", 0, name.length() + 1))
                .map(line -> line.substring(name.length() + 1).strip()).toList();
    }

    private static String body(String type, byte[] bytes) {
        if (bytes.length == 0) return "";
        if (type.split(";", 2)[0].strip().toLowerCase(Locale.ROOT).startsWith("multipart/")) {
            var parts = Multipart.parts(type, bytes);
            return parts == null ? binary(bytes) : String.join("&", parts.stream().map(ExportValues::part).toList());
        }
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException invalidUtf8) {
            return binary(bytes);
        }
    }

    private static String part(Multipart.Part part) {
        String name = multipartLabel(part.name());
        if (part.filename() == null) return name + "=" + part.text();
        String filename = part.filename().isEmpty() ? "（名前なし）" : multipartLabel(part.filename());
        return name + "={file: " + filename + ", " + part.contentType() + ", " + part.size() + " bytes}";
    }

    private static String multipartLabel(String raw) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(
                    ByteBuffer.wrap(raw.getBytes(StandardCharsets.ISO_8859_1))).toString();
        } catch (CharacterCodingException invalidUtf8) {
            return raw;
        }
    }

    private static String binary(byte[] bytes) {
        return "{binary: " + bytes.length + " bytes}";
    }
}
