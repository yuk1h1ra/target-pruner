import burp.api.montoya.BurpExtension;
import burp.api.montoya.MontoyaApi;
import burp.api.montoya.persistence.Preferences;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

public final class PreferencesProbe implements BurpExtension {
    @Override
    public void initialize(MontoyaApi api) {
        api.extension().setName("M1 Preferences Probe");
        Preferences preferences = api.persistence().preferences();
        String key = "m1.lastCase";
        String value = "/tmp/m1-fixture.sqlite";
        long pid = ProcessHandle.current().pid();
        String before = preferences.getString(key);
        record(api, "preferences pid=%d read=%s java=%s".formatted(pid, before, Runtime.version()));
        if ("write".equals(System.getenv("M1_PROBE_MODE"))) {
            preferences.setString(key, value);
            record(api, "preferences pid=%d wrote=%s".formatted(pid, preferences.getString(key)));
        }
    }

    private void record(MontoyaApi api, String line) {
        api.logging().logToOutput(line);
        try {
            Files.writeString(Path.of("/work/target/m1/preferences.log"),
                    line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException failure) {
            api.logging().logToError(failure);
        }
    }
}
