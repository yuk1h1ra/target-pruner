package targetpruner.capture;

import burp.api.montoya.persistence.Preferences;

import java.io.IOException;

public final class BridgeListener implements AutoCloseable {
    private static final String KEY = "bridge.port";
    private final Preferences preferences;
    private final BrowserBridge.Receiver receiver;
    private volatile BrowserBridge bridge;
    private int port = BrowserBridge.DEFAULT_PORT;

    public BridgeListener(Preferences preferences, BrowserBridge.Receiver receiver) {
        this.preferences = preferences;
        this.receiver = receiver;
        try {
            String saved = preferences.getString(KEY);
            if (saved != null) port = Integer.parseInt(saved);
            start(port);
        } catch (IOException | IllegalArgumentException unavailable) {
            // The case remains usable while the browser connection is configured.
        }
    }

    public synchronized int port() { return port; }

    public synchronized boolean listening() { return bridge != null; }

    public long rejectedRequests() {
        var current = bridge;
        return current == null ? 0 : current.rejectedRequests();
    }

    public boolean isBridge(String host, int port) {
        var current = bridge;
        return current != null && host.equals("127.0.0.1") && port == current.port();
    }

    public synchronized void start(int requested) throws IOException {
        if (requested < 1 || requested > 65535) throw new IllegalArgumentException("ポートは 1〜65535 で指定してください");
        if (bridge != null && requested == port) return;
        var previous = bridge;
        bridge = new BrowserBridge(requested, receiver);
        if (previous != null) previous.close();
        port = requested;
        preferences.setString(KEY, Integer.toString(port));
    }

    @Override
    public synchronized void close() {
        if (bridge != null) bridge.close();
        bridge = null;
    }
}
