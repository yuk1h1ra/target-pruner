package targetpruner.ui;

import burp.api.montoya.persistence.Preferences;
import burp.api.montoya.ui.UserInterface;
import targetpruner.store.CaseWriter;
import targetpruner.capture.BridgeListener;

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
    private final JButton export = new JButton("出力…");
    private final JButton saveAs = new JButton("別の場所に保存");
    private final JButton openBackup = new JButton("バックアップを開く");
    private final CaseWriter writer;
    private final BridgeListener bridge;
    private final JLabel browserStatus = new JLabel();
    private final Timer browserTimer = new Timer(1000, event -> showBrowserStatus());
    private final Preferences preferences;
    private final ExchangeList exchanges;
    private final RouteTreePane tree;
    private final SettingsPane settings;
    private final JTabbedPane pages = new JTabbedPane();
    private Path path;
    private Path backup;
    private int errorCount;
    private boolean loadingExport;

    public MainTab(CaseWriter writer, Preferences preferences, UserInterface ui, BridgeListener bridge) {
        super(new BorderLayout());
        this.writer = writer;
        this.bridge = bridge;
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
        export.setEnabled(false);
        export.addActionListener(event -> openExport());
        controls.add(export);
        JButton pair = new JButton("ブラウザー連携");
        pair.addActionListener(event -> browserSettings());
        controls.add(pair);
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
        footer.add(browserStatus);
        showBrowserStatus();
        footer.add(status);
        footer.add(errors);
        add(footer, BorderLayout.SOUTH);
    }

    @Override
    public void addNotify() {
        super.addNotify();
        browserTimer.start();
    }

    @Override
    public void removeNotify() {
        browserTimer.stop();
        super.removeNotify();
    }

    private void showBrowserStatus() {
        browserStatus.setText("ブラウザー連携 " + (!bridge.listening() ? "ポート " + bridge.port() + " で待ち受けできません"
                : writer.browserOnline() ? "接続中" : "未接続"));
        long last = writer.browserReceivedAt();
        String time = last == 0 ? "—" : java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")
                .withZone(java.time.ZoneId.systemDefault()).format(java.time.Instant.ofEpochMilli(last));
        browserStatus.setToolTipText("最終受信 " + time + "　認証拒否 " + bridge.rejectedRequests() + " 件");
    }

    private void browserSettings() {
        var credentials = writer.credentials();
        var panel = new JPanel(new java.awt.GridLayout(0, 1, 0, 4));
        var port = new JTextField(Integer.toString(bridge.port()));
        panel.add(new JLabel("待ち受けポート（127.0.0.1）"));
        panel.add(port);
        if (credentials != null) {
            panel.add(new JLabel("案件トークン"));
            var token = new JTextField(credentials.token(), 45);
            token.setEditable(false);
            panel.add(token);
            var origin = new JTextField(credentials.origin() == null ? "未ペアリング" : credentials.origin());
            origin.setEditable(false);
            panel.add(new JLabel("Firefox の Origin"));
            panel.add(origin);
        }
        Object[] choices = credentials == null ? new Object[]{"ポートを保存", "閉じる"}
                : new Object[]{"ポートを保存", "ペアリングを解除", "トークンを再発行", "閉じる"};
        int choice = JOptionPane.showOptionDialog(this, panel, "ブラウザー連携", JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, choices, choices[choices.length - 1]);
        if (choice == 0) {
            try {
                bridge.start(Integer.parseInt(port.getText().strip()));
                showBrowserStatus();
            } catch (java.io.IOException | IllegalArgumentException failure) {
                JOptionPane.showMessageDialog(this, "ポートを確認してください。\n" + failure.getMessage(),
                        "ブラウザー連携", JOptionPane.ERROR_MESSAGE);
            }
        } else if (credentials != null && (choice == 1 || choice == 2)) {
            writer.resetPairing(credentials.session(), choice == 2);
        }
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
        export.setEnabled(path != null && !loadingExport);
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

    private void openExport() {
        Object session = writer.session();
        loadingExport = true;
        export.setEnabled(false);
        writer.readExport(session, data -> SwingUtilities.invokeLater(() -> {
            loadingExport = false;
            export.setEnabled(path != null);
            if (session != writer.session()) return;
            if (data == null) {
                JOptionPane.showMessageDialog(this, "出力内容を読み込めませんでした。",
                        "出力", JOptionPane.ERROR_MESSAGE);
                return;
            }
            new ExportDialog(this, writer, session, data).setVisible(true);
        }));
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
                String topUrl = JOptionPane.showInputDialog(this, "TOP とする画面の URL", "案件を作る",
                        JOptionPane.PLAIN_MESSAGE);
                if (topUrl == null) return;
                if (!SettingsPane.validTopUrl(topUrl.strip())) {
                    JOptionPane.showMessageDialog(this, "TOP には完全な HTTP または HTTPS URL を入力してください");
                    return;
                }
                saveDisplay();
                writer.open(chosen, input.isEmpty() ? defaultName : input, topUrl.strip(), recovery -> false);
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
