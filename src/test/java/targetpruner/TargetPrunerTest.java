package targetpruner;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.extension.Extension;
import burp.api.montoya.logging.Logging;
import burp.api.montoya.ui.UserInterface;
import org.junit.jupiter.api.Test;
import targetpruner.ui.MainTab;

import javax.swing.SwingUtilities;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TargetPrunerTest {
    @Test
    void initializesExtensionAndRegistersMainTabOnEdt() throws Exception {
        List<String> names = new ArrayList<>();
        List<Object> components = new ArrayList<>();
        List<Boolean> registrationThreads = new ArrayList<>();
        Extension extension = stub(Extension.class, (method, args) -> {
            assertEquals("setName", method);
            names.add((String) args[0]);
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
        MontoyaApi api = stub(MontoyaApi.class, (method, args) -> switch (method) {
            case "extension" -> extension;
            case "userInterface" -> ui;
            case "logging" -> logging;
            default -> throw new AssertionError(method);
        });

        new TargetPruner().initialize(api);
        SwingUtilities.invokeAndWait(() -> {});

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
