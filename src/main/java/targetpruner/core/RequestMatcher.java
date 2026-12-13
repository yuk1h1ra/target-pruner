package targetpruner.core;

import targetpruner.model.Capture;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

public final class RequestMatcher {
    private RequestMatcher() {}

    public record Request(String id, String method, String url, long time, String digest) {}
    public record Match(String exchange, String browser, boolean estimated) {}
    private record Candidate(Request exchange, Request browser) {
        long distance() { return Math.abs(exchange.time - browser.time); }
    }

    private static String key(Request request) {
        return request.method + " " + normalize(request.url);
    }

    public static String normalize(String url) {
        URI uri = URI.create(url);
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        int port = uri.getPort();
        String path = uri.getRawPath();
        return scheme + "://" + host
                + (port < 0 || port == (scheme.equals("https") ? 443 : 80) ? "" : ":" + port)
                + (path.isEmpty() ? "/" : path)
                + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
    }

    public static String digest(Capture.Request capture) {
        var data = RequestData.from(capture);
        if (data.body().length == 0) return null;
        byte[] bytes = data.body();
        if (data.contentType().toLowerCase(Locale.ROOT).startsWith("application/x-www-form-urlencoded")) {
            var pairs = RequestData.parameters(new String(bytes, StandardCharsets.UTF_8)).stream()
                    .map(p -> HexFormat.of().formatHex(p.name().getBytes(StandardCharsets.UTF_8)) + ":"
                            + HexFormat.of().formatHex(p.value().getBytes(StandardCharsets.UTF_8))).sorted().toList();
            return "form:" + sha256(String.join("\n", pairs).getBytes(StandardCharsets.UTF_8));
        }
        if (data.contentType().toLowerCase(Locale.ROOT).startsWith("multipart/form-data")) return null;
        return sha256(bytes);
    }

    private static String sha256(byte[] bytes) {
        try {
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static List<Match> match(List<Request> exchanges, List<Request> browser, long before, long after) {
        var candidates = new ArrayList<Candidate>();
        var browserByUrl = browser.stream().collect(Collectors.groupingBy(RequestMatcher::key,
                Collectors.collectingAndThen(Collectors.toList(), requests -> {
                    var times = new TreeMap<Long, List<Request>>();
                    for (var request : requests) times.computeIfAbsent(request.time, ignored -> new ArrayList<>()).add(request);
                    return times;
                })));
        for (var exchange : exchanges) {
            var times = browserByUrl.get(key(exchange));
            if (times == null) continue;
            for (var batch : times.subMap(exchange.time - after, true, exchange.time + before, true).values()) {
                for (var request : batch) {
                    if (exchange.digest == null || request.digest == null || exchange.digest.equals(request.digest)
                            || exchange.digest.startsWith("form:") != request.digest.startsWith("form:")) {
                        candidates.add(new Candidate(exchange, request));
                    }
                }
            }
        }
        var exchangeCounts = counts(candidates, c -> c.exchange.id);
        var browserCounts = counts(candidates, c -> c.browser.id);
        candidates.sort(Comparator.comparingLong(Candidate::distance)
                .thenComparingLong(c -> c.exchange.time).thenComparingLong(c -> c.browser.time)
                .thenComparing(c -> c.exchange.id).thenComparing(c -> c.browser.id));
        var usedExchanges = new HashSet<String>();
        var usedBrowser = new HashSet<String>();
        var result = new ArrayList<Match>();
        for (var candidate : candidates) {
            String exchange = candidate.exchange.id;
            String request = candidate.browser.id;
            if (usedExchanges.contains(exchange) || usedBrowser.contains(request)) continue;
            usedExchanges.add(exchange);
            usedBrowser.add(request);
            result.add(new Match(exchange, request, exchangeCounts.get(exchange) > 1 || browserCounts.get(request) > 1));
        }
        return result;
    }

    private static Map<String, Long> counts(List<Candidate> candidates, Function<Candidate, String> id) {
        return candidates.stream().collect(Collectors.groupingBy(id, Collectors.counting()));
    }
}
