package targetpruner.ui;

import burp.api.montoya.persistence.Preferences;
import targetpruner.core.Analysis;
import targetpruner.core.Rules;
import targetpruner.store.CaseWriter;

import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.stream.Collectors;

public final class MainTab extends JPanel {
    public static final String LAST_CASE = "lastCase";
    private final JLabel status = new JLabel("案件が開かれていません");
    private final JLabel errors = new JLabel();
    private final JPanel alert = new JPanel(new FlowLayout(FlowLayout.LEADING));
    private final JLabel alertMessage = new JLabel();
    private final JButton previous = new JButton("前回の案件を開く");
    private final JButton close = new JButton("案件を閉じる");
    private final JButton settings = new JButton("判定の設定");
    private final JButton saveAs = new JButton("別の場所に保存");
    private final JButton openBackup = new JButton("バックアップを開く");
    private final CaseWriter writer;
    private final Preferences preferences;
    private Path path;
    private Path backup;
    private int errorCount;

    public MainTab(CaseWriter writer, Preferences preferences) {
        super(new BorderLayout());
        this.writer = writer;
        this.preferences = preferences;
        JButton create = new JButton("案件を作る");
        create.addActionListener(event -> choose(true, true));
        JButton open = new JButton("案件を開く");
        open.addActionListener(event -> choose(false, false));
        previous.setEnabled(preferences.getString(LAST_CASE) != null);
        previous.addActionListener(event -> open(Path.of(preferences.getString(LAST_CASE))));
        close.setEnabled(false);
        close.addActionListener(event -> writer.closeCase());
        settings.setEnabled(false);
        settings.addActionListener(event -> {
            Object session = writer.session();
            writer.readAnalysis(session, analysis -> SwingUtilities.invokeLater(() -> {
                if (session == writer.session()) editAnalysis(session, analysis);
            }));
        });
        saveAs.addActionListener(event -> choose(true, false));
        openBackup.addActionListener(event -> {
            Path source = backup;
            if (source != null) {
                choose(true, false, source);
            }
        });

        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEADING));
        controls.add(create);
        controls.add(open);
        controls.add(previous);
        controls.add(close);
        controls.add(settings);
        alert.setBackground(new Color(158, 32, 38));
        alertMessage.setForeground(Color.WHITE);
        alert.add(alertMessage);
        alert.add(saveAs);
        alert.add(openBackup);
        alert.setVisible(false);
        JPanel top = new JPanel(new BorderLayout());
        top.add(controls, BorderLayout.NORTH);
        top.add(alert, BorderLayout.SOUTH);
        add(top, BorderLayout.NORTH);

        JPanel footer = new JPanel(new FlowLayout(FlowLayout.LEADING));
        footer.add(status);
        footer.add(errors);
        add(footer, BorderLayout.SOUTH);
    }

    public void showStatus(CaseWriter.Status state) {
        Path previousPath = path;
        path = state.path();
        backup = state.backup();
        if (path != null && !path.equals(previousPath)) {
            preferences.setString(LAST_CASE, path.toString());
            previous.setEnabled(true);
        }
        status.setText(path == null ? "案件が開かれていません" : state.name() + "  |  保存済み " + state.saved() + " 行");
        status.setToolTipText(path == null ? null : path.toString());
        close.setEnabled(path != null);
        settings.setEnabled(path != null);
        alert.setVisible(state.error() != null);
        saveAs.setVisible(state.unsaved() > 0 && path != null);
        openBackup.setVisible(backup != null);
        alertMessage.setText(state.unsaved() > 0 ? "保存できていません（未保存 " + state.unsaved() + " 件）"
                : state.error());
        alertMessage.setToolTipText(state.error());
    }

    private void editAnalysis(Object session, Analysis analysis) {
        var rules = analysis.rules();
        JPanel fields = new JPanel(new GridLayout(0, 1, 0, 3));
        JTextField note = ruleField(fields, "ID のあるパスの備考", rules.pathIdNote());
        JTextField exact = ruleList(fields, "業務外パラメーター（完全一致）", rules.ignoredNames());
        JTextField prefix = ruleList(fields, "業務外パラメーター（前方一致）", rules.ignoredPrefixes());
        JTextField extensions = ruleList(fields, "静的ファイルの拡張子", rules.staticExtensions());
        JTextField mime = ruleList(fields, "静的ファイルの MIME", rules.staticMimeTypes());
        JTextField free = ruleList(fields, "値を区別しないパラメーター名", rules.freeInputNames());
        JTextField json = ruleList(fields, "JSON の動作キー", rules.jsonActionKeys());
        var reselect = new JCheckBox("初期選定をやり直す");
        var rebuild = new JCheckBox("重複キーを作り直す");
        fields.add(reselect);
        fields.add(rebuild);
        if (JOptionPane.showConfirmDialog(this, fields, "判定の設定", JOptionPane.OK_CANCEL_OPTION)
                == JOptionPane.OK_OPTION) {
            var updated = new Rules(note.getText(), list(exact), list(prefix), list(extensions), list(mime), list(free), list(json));
            writer.saveAnalysis(session, new Analysis(updated, analysis.overrides()), reselect.isSelected(), rebuild.isSelected());
        }
    }

    private static JTextField ruleList(JPanel panel, String label, Set<String> values) {
        return ruleField(panel, label + "（カンマ区切り）", values.stream().sorted().collect(Collectors.joining(", ")));
    }

    private static JTextField ruleField(JPanel panel, String label, String value) {
        var field = new JTextField(value, 42);
        var caption = new JLabel(label);
        caption.setLabelFor(field);
        panel.add(caption);
        panel.add(field);
        return field;
    }

    private static Set<String> list(JTextField field) {
        return Arrays.stream(field.getText().split(",")).map(String::strip).filter(value -> !value.isEmpty())
                .collect(Collectors.toSet());
    }

    public void captureFailed() {
        errors.setText("取得エラー " + ++errorCount + " 件");
    }

    private void choose(boolean save, boolean create) {
        choose(save, create, null);
    }

    private void choose(boolean save, boolean create, Path sourceBackup) {
        JFileChooser chooser = new JFileChooser();
        chooser.setFileFilter(new FileNameExtensionFilter("Target Pruner 案件 (*.tpcase)", "tpcase"));
        if (sourceBackup != null) {
            chooser.setDialogTitle("バックアップから復元する案件の保存先");
            chooser.setCurrentDirectory(sourceBackup.getParent().toFile());
        } else if (path != null) {
            chooser.setCurrentDirectory(path.getParent().toFile());
        }
        int result = save ? chooser.showSaveDialog(this) : chooser.showOpenDialog(this);
        if (result != JFileChooser.APPROVE_OPTION) {
            return;
        }
        Path chosen = chooser.getSelectedFile().toPath().toAbsolutePath().normalize();
        if (save && !chosen.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".tpcase")) {
            chosen = chosen.resolveSibling(chosen.getFileName() + ".tpcase");
        }
        if (create) {
            String defaultName = chosen.getFileName().toString().replaceFirst("(?i)\\.tpcase$", "");
            Object name = JOptionPane.showInputDialog(this, "案件名", "案件を作る",
                    JOptionPane.PLAIN_MESSAGE, null, null, defaultName);
            if (name != null) {
                String input = name.toString().strip();
                writer.open(chosen, input.isEmpty() ? defaultName : input, recovery -> false);
            }
        } else if (sourceBackup != null) {
            writer.restoreBackup(sourceBackup, chosen, this::confirmRecovery);
        } else if (save) {
            writer.saveAs(chosen);
        } else {
            open(chosen);
        }
    }

    private void open(Path chosen) {
        writer.open(chosen, null, this::confirmRecovery);
    }

    private boolean confirmRecovery(Path recovery) {
        FutureTask<Boolean> question = new FutureTask<>(() -> JOptionPane.showConfirmDialog(this,
                "未保存の通信を取り込みますか？\n" + recovery.getFileName(), "案件の復旧",
                JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION);
        SwingUtilities.invokeLater(question);
        try {
            return question.get();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return false;
        } catch (java.util.concurrent.ExecutionException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
