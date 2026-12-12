package targetpruner.ui;

import burp.api.montoya.persistence.Preferences;
import burp.api.montoya.ui.UserInterface;
import targetpruner.store.CaseWriter;

import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.FutureTask;

public final class MainTab extends JPanel {
    public static final String LAST_CASE = "lastCase";
    private final JLabel status = new JLabel("案件が開かれていません");
    private final JLabel counts = new JLabel();
    private final JLabel caseInfo = new JLabel();
    private final JLabel errors = new JLabel();
    private final JPanel alert = new JPanel(new FlowLayout(FlowLayout.LEADING));
    private final JLabel alertMessage = new JLabel();
    private final JButton previous = new JButton("前回の案件を開く");
    private final JButton close = new JButton("案件を閉じる");
    private final JButton saveAs = new JButton("別の場所に保存");
    private final JButton openBackup = new JButton("バックアップを開く");
    private final CaseWriter writer;
    private final Preferences preferences;
    private final ExchangeList exchanges;
    private final RouteTreePane tree;
    private final SettingsPane settings;
    private final JTabbedPane pages = new JTabbedPane();
    private Path path;
    private Path backup;
    private int errorCount;

    public MainTab(CaseWriter writer, Preferences preferences, UserInterface ui) {
        super(new BorderLayout());
        this.writer = writer;
        this.preferences = preferences;
        caseInfo.putClientProperty("html.disable", true);
        settings = new SettingsPane(writer);
        exchanges = new ExchangeList(writer, ui, this::listStatus, this::snapshot);
        tree = new RouteTreePane(writer, ui, exchanges, this::treeStatus);
        JButton create = new JButton("案件を作る");
        create.addActionListener(event -> choose(true, true));
        JButton open = new JButton("案件を開く");
        open.addActionListener(event -> choose(false, false));
        previous.setEnabled(preferences.getString(LAST_CASE) != null);
        previous.addActionListener(event -> open(Path.of(preferences.getString(LAST_CASE))));
        close.setEnabled(false);
        close.addActionListener(event -> {
            saveDisplay();
            writer.closeCase();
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
        controls.add(caseInfo);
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

        pages.addTab("経路ツリー", tree);
        pages.addTab("一覧", exchanges);
        pages.addTab("設定", new JScrollPane(settings));
        pages.setEnabledAt(1, false);
        pages.setEnabledAt(2, false);
        pages.addChangeListener(event -> {
            if (pages.getSelectedIndex() == 1) exchanges.count();
            else tree.updateStatus();
        });
        pages.setVisible(false);
        add(pages, BorderLayout.CENTER);

        JPanel footer = new JPanel(new FlowLayout(FlowLayout.LEADING));
        footer.add(counts);
        footer.add(new JLabel("ブラウザー連携: 未接続"));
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
        status.setText(path == null ? "案件が開かれていません" : "保存済み " + state.saved() + " 行");
        caseInfo.setText(path == null ? "" : state.name() + "  |  " + path);
        close.setEnabled(path != null);
        pages.setEnabledAt(1, path != null);
        pages.setEnabledAt(2, path != null);
        pages.setVisible(path != null);
        if (path == null) {
            pages.setSelectedIndex(0);
            tree.clear();
            counts.setText("");
        }
        exchanges.refresh(state.session());
        alert.setVisible(state.error() != null);
        saveAs.setVisible(state.unsaved() > 0 && path != null);
        openBackup.setVisible(backup != null);
        alertMessage.setText(state.unsaved() > 0 ? "保存できていません（未保存 " + state.unsaved() + " 件）"
                : state.error());
        alertMessage.setToolTipText(state.error());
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
                saveDisplay();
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
        saveDisplay();
        writer.open(chosen, null, this::confirmRecovery);
    }

    private void snapshot(Object session, targetpruner.store.CaseRows.Snapshot snapshot) {
        settings.showSnapshot(session, snapshot);
        tree.snapshot(session, snapshot);
    }

    private void listStatus(String text) {
        if (pages.getSelectedIndex() == 1) counts.setText(text);
    }

    private void treeStatus(String text) {
        if (path != null && pages.getSelectedIndex() != 1) counts.setText(text);
    }

    private void saveDisplay() {
        exchanges.saveDisplay();
        tree.saveDisplay();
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
