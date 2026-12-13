package targetpruner.ui;

import com.google.gson.Gson;
import targetpruner.core.Analysis;
import targetpruner.core.Rules;
import targetpruner.core.RecordingSetting;
import targetpruner.store.CaseRows;
import targetpruner.store.CaseWriter;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.net.URI;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

final class SettingsPane extends JPanel {
    private final CaseWriter writer;
    private final JPanel fields = new JPanel(new GridLayout(0, 2, 8, 5));
    private final JTextField top = field("TOP とする画面の URL");
    private final JTextField note = field("ID のある GET の備考");
    private final JTextField exact = field("業務外パラメーター（完全一致）");
    private final JTextField prefix = field("業務外パラメーター（前方一致）");
    private final JTextField free = field("値を区別しないパラメーター名");
    private final JTextField json = field("JSON の動作キー");
    private final JTextField extensions = field("静的ファイルの拡張子");
    private final JTextField mime = field("静的ファイルの MIME");
    private final java.util.Map<RecordingSetting, JTextField> timing = new java.util.EnumMap<>(RecordingSetting.class);
    private java.util.Map<RecordingSetting, Integer> savedTiming = java.util.Map.of();
    private final DefaultTableModel overrides = new DefaultTableModel(new String[]{"種類", "ホスト", "適用範囲", "判定"}, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private final JTable table = new JTable(overrides);
    private Object session;
    private Analysis analysis;
    private String topUrl;
    private List<Rules.OverrideKey> keys = List.of();

    SettingsPane(CaseWriter writer) {
        super(new BorderLayout(0, 8));
        this.writer = writer;
        for (var key : RecordingSetting.values()) timing.put(key, field(key.label + "（ミリ秒）"));
        setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        var settings = new JPanel(new BorderLayout());
        settings.add(new JLabel("一覧の設定値はカンマ区切りです"), BorderLayout.NORTH);
        settings.add(fields, BorderLayout.CENTER);
        var actions = new JPanel(new FlowLayout(FlowLayout.LEADING));
        actions.add(button("設定を保存", () -> save(false, false)));
        actions.add(button("初期選定をやり直す", () -> save(true, false)));
        actions.add(button("重複キーを作り直す", () -> save(false, true)));
        settings.add(actions, BorderLayout.SOUTH);
        add(settings, BorderLayout.NORTH);

        var overridePanel = new JPanel(new BorderLayout());
        overridePanel.add(new JLabel("判定の上書き"), BorderLayout.NORTH);
        overridePanel.add(new JScrollPane(table), BorderLayout.CENTER);
        var controls = new JPanel(new FlowLayout(FlowLayout.LEADING));
        controls.add(button("上書きを追加", this::addOverride));
        controls.add(button("上書きを削除", () -> {
            int row = table.getSelectedRow();
            if (row >= 0) writer.setOverride(session, keys.get(row), null);
        }));
        overridePanel.add(controls, BorderLayout.SOUTH);
        add(overridePanel, BorderLayout.CENTER);
    }

    void showSnapshot(Object current, CaseRows.Snapshot snapshot) {
        if (session != current || analysis == null || !analysis.rules().equals(snapshot.analysis().rules())
                || !snapshot.topUrl().equals(topUrl)) {
            var rules = snapshot.analysis().rules();
            top.setText(snapshot.topUrl());
            note.setText(rules.pathIdNote());
            exact.setText(join(rules.ignoredNames()));
            prefix.setText(join(rules.ignoredPrefixes()));
            free.setText(join(rules.freeInputNames()));
            json.setText(join(rules.jsonActionKeys()));
            extensions.setText(join(rules.staticExtensions()));
            mime.setText(join(rules.staticMimeTypes()));
        }
        if (session != current || analysis == null || !analysis.overrides().equals(snapshot.analysis().overrides())) {
            var values = snapshot.analysis().overrides();
            keys = values.keySet().stream().sorted(Comparator.comparing(Rules.OverrideKey::host)
                    .thenComparing(Rules.OverrideKey::kind).thenComparing(Rules.OverrideKey::scopeKey)).toList();
            overrides.setRowCount(0);
            for (var key : keys) {
                boolean segment = key.kind() == Rules.Kind.SEGMENT;
                String decision = switch (values.get(key)) {
                    case ID -> "ID";
                    case ACTION -> "動作";
                    case LITERAL -> segment ? "固定" : "値";
                };
                overrides.addRow(new Object[]{segment ? "パス段" : "パラメーター", key.host(), key.scopeKey(), decision});
            }
        }
        if (session != current || !savedTiming.equals(snapshot.recordingSettings())) {
            savedTiming = snapshot.recordingSettings();
            timing.forEach((key, field) -> field.setText(savedTiming.get(key).toString()));
        }
        session = current;
        analysis = snapshot.analysis();
        topUrl = snapshot.topUrl();
    }

    private void save(boolean reselect, boolean rebuild) {
        String url = top.getText().strip();
        if (!validTopUrl(url)) {
            JOptionPane.showMessageDialog(this, "TOP には完全な HTTP または HTTPS URL を入力してください");
            return;
        }
        var rules = new Rules(note.getText(), list(exact), list(prefix), list(extensions), list(mime), list(free), list(json));
        var values = new java.util.EnumMap<RecordingSetting, Integer>(RecordingSetting.class);
        for (var entry : timing.entrySet()) {
            try {
                int value = Integer.parseInt(entry.getValue().getText().strip());
                if (value < 0 || value > RecordingSetting.MAX_MS) throw new NumberFormatException();
                values.put(entry.getKey(), value);
            } catch (NumberFormatException invalid) {
                JOptionPane.showMessageDialog(this, entry.getKey().label + "は 0〜600000 ミリ秒で指定してください");
                return;
            }
        }
        writer.saveRules(session, rules, url, reselect, rebuild, values);
    }

    static boolean validTopUrl(String url) {
        if (url.isEmpty()) return true;
        try {
            URI uri = URI.create(url);
            return uri.getHost() != null && ("https".equalsIgnoreCase(uri.getScheme())
                    || "http".equalsIgnoreCase(uri.getScheme()));
        } catch (IllegalArgumentException failure) {
            return false;
        }
    }

    private void addOverride() {
        var form = new JPanel(new GridLayout(0, 2, 8, 5));
        var kind = new JComboBox<>(new String[]{"パラメーター", "パス段"});
        var host = new JTextField(25);
        var scope = new JTextField(25);
        var scopeLabel = new JLabel("パラメーター名または JSON の経路");
        var decision = new JComboBox<>(new String[]{"動作", "値"});
        form.add(new JLabel("種類"));
        form.add(kind);
        form.add(new JLabel("ホスト"));
        form.add(host);
        form.add(scopeLabel);
        form.add(scope);
        form.add(new JLabel("判定"));
        form.add(decision);
        kind.addActionListener(event -> {
            boolean segment = kind.getSelectedIndex() == 1;
            scopeLabel.setText(segment ? "正規化済みの先行段（JSON）" : "パラメーター名または JSON の経路");
            scope.setText(segment ? "[[\"\"]]" : "");
            decision.setModel(new DefaultComboBoxModel<>(segment ? new String[]{"ID", "固定"} : new String[]{"動作", "値"}));
        });
        if (JOptionPane.showConfirmDialog(this, form, "判定の上書き", JOptionPane.OK_CANCEL_OPTION)
                != JOptionPane.OK_OPTION) return;
        String key = scope.getText().strip();
        boolean segment = kind.getSelectedIndex() == 1;
        if (key.isEmpty() || host.getText().isBlank()) {
            JOptionPane.showMessageDialog(this, "ホストと適用範囲を入力してください");
            return;
        }
        if (segment) {
            try {
                var gson = new Gson();
                String[][] segments = gson.fromJson(key, String[][].class);
                if (segments == null || segments.length == 0 || segments[0] == null || segments[0].length != 1
                        || !"".equals(segments[0][0]) || Arrays.stream(segments)
                        .anyMatch(part -> part == null || part.length > 1 || part.length == 1 && part[0] == null)) {
                    throw new IllegalArgumentException();
                }
                key = gson.toJson(segments);
            } catch (com.google.gson.JsonParseException | IllegalArgumentException failure) {
                JOptionPane.showMessageDialog(this, "先行段を JSON で指定してください。例: [[\"\"],[\"shop\"],[]]");
                return;
            }
        }
        writer.setOverride(session, new Rules.OverrideKey(segment ? Rules.Kind.SEGMENT : Rules.Kind.PARAM,
                host.getText().strip(), key), decision.getSelectedIndex() == 1 ? Rules.Decision.LITERAL
                : segment ? Rules.Decision.ID : Rules.Decision.ACTION);
    }

    private JTextField field(String text) {
        var label = new JLabel(text);
        var field = new JTextField(40);
        label.setLabelFor(field);
        fields.add(label);
        fields.add(field);
        return field;
    }

    private static JButton button(String text, Runnable action) {
        var button = new JButton(text);
        button.addActionListener(event -> action.run());
        return button;
    }

    private static String join(Set<String> items) {
        return items.stream().sorted().collect(Collectors.joining(", "));
    }

    private static Set<String> list(JTextField field) {
        return Arrays.stream(field.getText().split(",")).map(String::strip).filter(value -> !value.isEmpty())
                .collect(Collectors.toSet());
    }
}
