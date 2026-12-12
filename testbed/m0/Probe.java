import burp.api.montoya.BurpExtension;
import burp.api.montoya.MontoyaApi;
import burp.api.montoya.proxy.http.*;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Driver;
import java.util.Properties;
import javax.swing.*;

public class Probe implements BurpExtension {
    private static final String SITE = "http://m0.test:8090";
    private static final String BRIDGE = "127.0.0.1:18790";
    private static final String ORIGIN = "moz-extension://7e759b71-da3b-47f3-b882-73db9775258e";
    private static final Path OUTPUT = Path.of("/evidence/burp.log");
    private MontoyaApi api;

    @Override
    public void initialize(MontoyaApi api) {
        this.api = api;
        api.extension().setName("Target Pruner M0");
        log("Burp=" + api.burpSuite().version() + " Java=" + System.getProperty("java.runtime.version")
            + " java.home=" + System.getProperty("java.home")
            + " jdk.httpserver=" + ModuleLayer.boot().findModule("jdk.httpserver").isPresent());
        JPanel panel = new JPanel();
        JButton snapshot = new JButton("Record scope and history");
        snapshot.addActionListener(event -> {
            log("scope inside=" + api.scope().isInScope(SITE + "/shop/")
                + " outside=" + api.scope().isInScope(SITE + "/outside"));
            api.proxy().history().forEach(item ->
                log("history id=" + item.id() + " " + item.request().method() + " " + item.request().url()));
        });
        panel.add(snapshot);
        api.userInterface().registerSuiteTab("Target Pruner M0", panel);
        api.proxy().registerRequestHandler(new ProxyRequestHandler() {
            public ProxyRequestReceivedAction handleRequestReceived(InterceptedRequest request) {
                log("proxy request id=" + request.messageId() + " " + request.method() + " " + request.url()
                    + " inScope=" + request.isInScope());
                return ProxyRequestReceivedAction.continueWith(request);
            }
            public ProxyRequestToBeSentAction handleRequestToBeSent(InterceptedRequest request) {
                return ProxyRequestToBeSentAction.continueWith(request);
            }
        });
        api.proxy().registerResponseHandler(new ProxyResponseHandler() {
            public ProxyResponseReceivedAction handleResponseReceived(InterceptedResponse response) {
                log("proxy response id=" + response.messageId() + " " + response.initiatingRequest().url());
                return ProxyResponseReceivedAction.continueWith(response);
            }
            public ProxyResponseToBeSentAction handleResponseToBeSent(InterceptedResponse response) {
                return ProxyResponseToBeSentAction.continueWith(response);
            }
        });
        try {
            Path db = Files.createTempFile("target-pruner-m0-", ".sqlite");
            Driver driver = new org.sqlite.JDBC();
            try (var connection = driver.connect("jdbc:sqlite:" + db, new Properties());
                 var statement = connection.createStatement()) {
                statement.execute("CREATE TABLE probe(value TEXT)");
                statement.execute("INSERT INTO probe VALUES ('m0')");
                try (var row = statement.executeQuery("SELECT value, sqlite_version() FROM probe")) {
                    if (row.next()) log("SQLite value=" + row.getString(1) + " version=" + row.getString(2));
                }
            } finally {
                Files.deleteIfExists(db);
            }
        } catch (Exception | LinkageError failure) {
            log("SQLite failure=" + failure);
        }
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 18790), 0);
            server.createContext("/event", this::receive);
            server.start();
            api.extension().registerUnloadingHandler(() -> server.stop(0));
            log("bridge listening " + BRIDGE);
        } catch (Exception | LinkageError failure) {
            log("bridge failure=" + failure);
        }
    }

    private void receive(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getRequestHeaders();
            String origin = headers.getFirst("Origin");
            String reason = !BRIDGE.equals(headers.getFirst("Host")) ? "host"
                : !"Bearer m0-fixture".equals(headers.getFirst("Authorization")) ? "token"
                : !ORIGIN.equals(origin) ? "origin" : "accepted";
            log("bridge " + reason + " origin=" + origin + " method=" + exchange.getRequestMethod());
            if (reason.equals("accepted")) {
                log("event " + new String(exchange.getRequestBody().readNBytes(8192), java.nio.charset.StandardCharsets.UTF_8));
            }
            exchange.sendResponseHeaders(reason.equals("accepted") ? 204 : 403, -1);
        }
    }

    private synchronized void log(String message) {
        api.logging().logToOutput(message);
        try {
            Files.writeString(OUTPUT, message + "\n", java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException failure) {
            api.logging().logToError(failure.toString());
        }
    }
}
