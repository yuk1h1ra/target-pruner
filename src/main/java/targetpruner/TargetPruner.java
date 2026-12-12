package targetpruner;

import burp.api.montoya.BurpExtension;
import burp.api.montoya.MontoyaApi;
import targetpruner.ui.MainTab;

import javax.swing.SwingUtilities;

public final class TargetPruner implements BurpExtension {
    private static final String NAME = "Target Pruner";

    @Override
    public void initialize(MontoyaApi api) {
        api.extension().setName(NAME);
        SwingUtilities.invokeLater(() -> {
            api.userInterface().registerSuiteTab(NAME, new MainTab());
            api.logging().logToOutput("Target Pruner tab registered.");
        });
    }
}
