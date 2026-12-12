package targetpruner;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.extension.Extension;
import burp.api.montoya.logging.Logging;
import burp.api.montoya.persistence.Persistence;
import burp.api.montoya.persistence.Preferences;
import burp.api.montoya.ui.UserInterface;
import org.junit.jupiter.api.Test;
import targetpruner.ui.MainTab;

import javax.swing.SwingUtilities;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import burp.api.montoya.extension.ExtensionUnloadingHandler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TargetPrunerTest {
    @Test
    void initializesExtensionAndRegistersMainTabOnEdt() throws Exception {
        List<String> names = new ArrayList<>();
        List<Object> components = new ArrayList<>();
        List<Boolean> registrationThreads = new ArrayList<>();
        var unload = new AtomicReference<ExtensionUnloadingHandler>();
        Extension extension = stub(Extension.class, (method, args) -> {
            switch (method) {
                case "setName" -> names.add((String) args[0]);
                case "registerUnloadingHandler" -> unload.set((ExtensionUnloadingHandler) args[0]);
                default -> throw new AssertionError(method);
            }
            return null;
        });
        UserInterface ui = stub(UserInterface.class, (method, args) -> {
            assertEquals("registerSuiteTab", method);
            names.add((String) args[0]);
            components.add(args[1]);
            registrationThreads.add(SwingUtilities.isEventDispatchThread());
            return null;
        });
        Logging logging = stub(Logging.class, (method, args) -> null);
        Preferences preferences = stub(Preferences.class, (method, args) -> null);
        Persistence persistence = stub(Persistence.class, (method, args) -> preferences);
        var proxy = stub(burp.api.montoya.proxy.Proxy.class, (method, args) -> null);
        MontoyaApi api = stub(MontoyaApi.class, (method, args) -> switch (method) {
            case "extension" -> extension;
            case "userInterface" -> ui;
            case "logging" -> logging;
            case "persistence" -> persistence;
            case "proxy" -> proxy;
            default -> throw new AssertionError(method);
        });

        new TargetPruner().initialize(api);
        SwingUtilities.invokeAndWait(() -> {});
        unload.get().extensionUnloaded();

        assertEquals(List.of("Target Pruner", "Target Pruner"), names);
        assertEquals(1, components.size());
        assertInstanceOf(MainTab.class, components.get(0));
        assertTrue(registrationThreads.get(0));
    }

    private static <T> T stub(Class<T> type, Call call) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> call.invoke(method.getName(), args)));
    }

    private interface Call {
        Object invoke(String method, Object[] args);
    }
}
