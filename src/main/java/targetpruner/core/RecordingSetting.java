package targetpruner.core;

public enum RecordingSetting {
    BEFORE("match.windowBeforeMs", "照合窓・前", 500),
    AFTER("match.windowAfterMs", "照合窓・後", 3000),
    GRACE("match.graceMs", "照合の猶予", 10000),
    ACTION("attr.actionWindowMs", "操作の照合窓", 3000),
    NAVIGATION("attr.navigationMaxMs", "画面読み込みの上限", 10000),
    REPEAT("attr.repeatGapMs", "同時とみなす開始の差", 100),
    OFFLINE("bridge.offlineAfterMs", "未接続と判断するまで", 30000);

    public static final int MAX_MS = 600_000;
    public final String key;
    public final String label;
    public final int defaultMs;

    RecordingSetting(String key, String label, int defaultMs) {
        this.key = key;
        this.label = label;
        this.defaultMs = defaultMs;
    }

    public int read(String value) {
        try {
            int number = Integer.parseInt(value);
            return number < 0 || number > MAX_MS ? defaultMs : number;
        } catch (NumberFormatException invalid) {
            return defaultMs;
        }
    }
}
