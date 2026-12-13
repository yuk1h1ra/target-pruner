package targetpruner;

import burp.api.montoya.BurpExtension;
import burp.api.montoya.MontoyaApi;
import targetpruner.capture.BridgeListener;
import targetpruner.capture.ProxyCapture;
import targetpruner.store.CaseWriter;
import targetpruner.ui.MainTab;

import javax.swing.SwingUtilities;
import java.awt.Toolkit;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicReference;

public final class TargetPruner implements BurpExtension {
    private static final String NAME = "Target Pruner";

    @Override
    public void initialize(MontoyaApi api) {
        api.extension().setName(NAME);
        var log = api.logging();
        var tab = new AtomicReference<MainTab>();
        var clock = Clock.systemDefaultZone();
        var writer = new CaseWriter(clock, state -> SwingUtilities.invokeLater(() -> {
            MainTab view = tab.get();
            if (view != null) {
                view.showStatus(state);
            }
        }), failure -> {
            log.logToError("Target Pruner: 案件ファイルの処理に失敗しました", failure);
            log.raiseErrorEvent("Target Pruner: " + failure.getMessage());
        });
        writer.browserScope(url -> api.scope().isInScope(url));
        var preferences = api.persistence().preferences();
        var bridge = new BridgeListener(preferences, writer);
        var capture = new ProxyCapture(writer, clock, log, bridge, failure -> {
            log.logToError("Target Pruner: Proxy の通信取得に失敗しました", failure);
            SwingUtilities.invokeLater(() -> {
                MainTab view = tab.get();
                if (view != null) {
                    view.captureFailed();
                }
            });
        });
        api.proxy().registerRequestHandler(capture);
        api.proxy().registerResponseHandler(capture);
        api.extension().registerUnloadingHandler(() -> {
            bridge.close();
            if (!SwingUtilities.isEventDispatchThread()) {
                writer.close();
                return;
            }
            var loop = Toolkit.getDefaultToolkit().getSystemEventQueue().createSecondaryLoop();
            new Thread(() -> {
                try {
                    writer.close();
                } finally {
                    SwingUtilities.invokeLater(loop::exit);
                }
            }, "tp-unload").start();
            loop.enter();
        });
        SwingUtilities.invokeLater(() -> {
            var view = new MainTab(writer, preferences, api.userInterface(), bridge);
            tab.set(view);
            api.userInterface().registerSuiteTab(NAME, view);
            log.logToOutput("Target Pruner tab registered.");
        });
    }
}
