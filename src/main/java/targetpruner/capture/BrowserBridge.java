package targetpruner.capture;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.Strictness;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import targetpruner.core.BrowserRoutes.Event;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.regex.Pattern;

public final class BrowserBridge implements AutoCloseable {
    public static final int DEFAULT_PORT = 17321;
    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();
    private static final Pattern ORIGIN = Pattern.compile(
            "moz-extension://[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}|chrome-extension://[a-p]{32}");
    private static final int MAX_BODY = 1024 * 1024;

    public record Credentials(Object session, String name, String token, String origin) {}
    public record Batch(int protocol, String browserSessionId, List<Event> events) {}
    public record Reply(int status, Object body) {}
    public interface Receiver {
        Credentials credentials();
        Reply pair(Credentials checked, String origin);
        Reply events(Credentials checked, Batch batch);
    }

    private final Receiver receiver;
    private final HttpServer server;
    private final ExecutorService pool = Executors.newFixedThreadPool(4, task -> new Thread(task, "tp-httpbridge"));
    private final int port;
    private final java.util.concurrent.atomic.LongAdder refused = new java.util.concurrent.atomic.LongAdder();

    public BrowserBridge(int port, Receiver receiver) throws IOException {
        this.receiver = receiver;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 8);
        this.port = server.getAddress().getPort();
        server.createContext("/", this::receive);
        server.setExecutor(pool);
        server.start();
    }

    public int port() { return port; }

    public long rejectedRequests() { return refused.sum(); }

    private void receive(HttpExchange exchange) throws IOException {
        try (exchange) {
            String route = exchange.getRequestMethod() + " " + exchange.getRequestURI().toString();
            var credentials = receiver.credentials();
            String origin = header(exchange, "Origin");
            int rejected = authenticate(port, header(exchange, "Host"), header(exchange, "Authorization"), origin,
                    credentials, route.equals("POST /v1/pair"));
            if (rejected == 401 || rejected == 403 || rejected == 421) refused.increment();
            Reply reply = rejected == 0 ? dispatch(exchange, route, credentials, origin)
                    : new Reply(rejected, Map.of("status", rejected));
            byte[] body = JSON.toJson(reply.body).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(reply.status, body.length);
            exchange.getResponseBody().write(body);
        }
    }

    private static String header(HttpExchange exchange, String name) {
        var values = exchange.getRequestHeaders().get(name);
        return values == null || values.size() != 1 ? null : values.get(0);
    }

    static int authenticate(int port, String host, String authorization, String origin, Credentials credentials, boolean pairing) {
        if (!("127.0.0.1:" + port).equals(host)) return 421;
        if (credentials == null) return 409;
        if (authorization == null || !MessageDigest.isEqual(("Bearer " + credentials.token).getBytes(StandardCharsets.UTF_8),
                authorization.getBytes(StandardCharsets.UTF_8))) return 401;
        if (origin == null || !ORIGIN.matcher(origin).matches()
                || (!pairing || credentials.origin != null) && !origin.equals(credentials.origin)) return 403;
        return 0;
    }

    private Reply dispatch(HttpExchange exchange, String route, Credentials credentials, String origin) throws IOException {
        if (route.equals("GET /v1/ping")) {
            return new Reply(200, Map.of("protocol", 1, "caseOpen", true, "caseName", credentials.name,
                    "serverTime", System.currentTimeMillis()));
        }
        if (!route.equals("POST /v1/events") && !route.equals("POST /v1/pair")) return new Reply(404, Map.of());
        var contentType = header(exchange, "Content-Type");
        if (contentType == null || !contentType.split(";", 2)[0].strip().equalsIgnoreCase("application/json")) {
            return new Reply(415, Map.of());
        }
        byte[] bytes = exchange.getRequestBody().readNBytes(MAX_BODY + 1);
        if (bytes.length > MAX_BODY) return new Reply(413, Map.of());
        String body = new String(bytes, StandardCharsets.UTF_8);
        try {
            if (route.equals("POST /v1/pair")) {
                if (JSON.fromJson(body, com.google.gson.JsonObject.class) == null) return new Reply(400, Map.of());
                return receiver.pair(credentials, origin);
            }
            var batch = JSON.fromJson(body, Batch.class);
            if (batch == null) return new Reply(400, Map.of());
            if (batch.protocol != 1) return new Reply(426, Map.of("protocol", 1));
            if (batch.browserSessionId == null || !batch.browserSessionId.matches("[A-Za-z0-9_-]{1,80}")
                    || batch.events == null || batch.events.size() > 200 || batch.events.stream().anyMatch(
                            e -> e == null || e.seq() < 1 || e.seq() > 9_007_199_254_740_991L || e.type() == null
                                    || e.time() < 0 || e.time() > 9_007_199_254_740_991L
                                    || e.type().equals("action") && (e.label() == null || e.label().isBlank())
                                    || e.type().equals("request") && (e.url() == null || e.method() == null
                                    || e.requestId() == null))) {
                return new Reply(400, Map.of());
            }
            return receiver.events(credentials, batch);
        } catch (com.google.gson.JsonParseException | IllegalStateException failure) {
            return new Reply(400, Map.of());
        }
    }

    @Override
    public void close() {
        server.stop(0);
        pool.shutdownNow();
    }
}
