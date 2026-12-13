package targetpruner.ui;

import targetpruner.export.Column;
import targetpruner.export.CsvWriter;
import targetpruner.export.ExcelClipboard;
import targetpruner.export.ExportSnapshot;
import targetpruner.store.CaseWriter;

import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Toolkit;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

final class ExportDialog extends JDialog {
    private static final int PREVIEW_LIMIT = 50;
    private static final DateTimeFormatter NAME_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm");

    private final CaseWriter writer;
    private final Object session;
    private final DefaultListModel<Column.Choice> choices = new DefaultListModel<>();
    private final JList<Column.Choice> columnList = new JList<>(choices);
    private final JCheckBox browserOnly = new JCheckBox("Burp 未通過の行も出す");
    private final JButton save = new JButton("CSV に保存…");
    private final JButton copy = new JButton("Excel 用にコピー");
    private final JButton refresh = new JButton("最新にする");
    private final JLabel status = new JLabel();
    private final JTable preview = new JTable();
    private CaseWriter.ExportData data;
    private boolean busy;

    ExportDialog(MainTab owner, CaseWriter writer, Object session, CaseWriter.ExportData data) {
        super(SwingUtilities.getWindowAncestor(owner), "出力", Dialog.ModalityType.DOCUMENT_MODAL);
        this.writer = writer;
        this.session = session;
        this.data = data;

        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        Column.choices(data.choice()).forEach(choices::addElement);
        columnList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        columnList.setCellRenderer((list, value, index, selected, focus) -> {
            var check = new JCheckBox(value.column().toString(), value.enabled());
            check.setBackground(selected ? list.getSelectionBackground() : list.getBackground());
            check.setForeground(selected ? list.getSelectionForeground() : list.getForeground());
            return check;
        });
        columnList.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent event) {
                int index = columnList.locationToIndex(event.getPoint());
                if (SwingUtilities.isLeftMouseButton(event) && index >= 0
                        && columnList.getCellBounds(index, index).contains(event.getPoint())) toggle(index);
            }
        });
        columnList.getInputMap().put(KeyStroke.getKeyStroke("SPACE"), "toggleColumn");
        columnList.getActionMap().put("toggleColumn", new AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent event) {
                toggle(columnList.getSelectedIndex());
            }
        });

        var order = new JPanel(new FlowLayout(FlowLayout.LEADING));
        var up = new JButton("上へ");
        var down = new JButton("下へ");
        up.addActionListener(event -> move(-1));
        down.addActionListener(event -> move(1));
        order.add(up);
        order.add(down);
        var columnPanel = new JPanel(new BorderLayout());
        columnPanel.add(new JScrollPane(columnList), BorderLayout.CENTER);
        columnPanel.add(order, BorderLayout.SOUTH);
        columnPanel.setPreferredSize(new Dimension(205, 365));

        preview.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        var previewPanel = new JPanel(new BorderLayout());
        previewPanel.add(status, BorderLayout.NORTH);
        previewPanel.add(new JScrollPane(preview), BorderLayout.CENTER);
        previewPanel.setPreferredSize(new Dimension(675, 365));

        var buttons = new JPanel(new FlowLayout(FlowLayout.TRAILING));
        buttons.add(browserOnly);
        buttons.add(refresh);
        buttons.add(save);
        buttons.add(copy);
        var close = new JButton("閉じる");
        close.addActionListener(event -> dispose());
        buttons.add(close);

        browserOnly.addActionListener(event -> showPreview());
        refresh.addActionListener(event -> reload());
        save.addActionListener(event -> saveCsv());
        copy.addActionListener(event -> copyExcel());
        add(columnPanel, BorderLayout.WEST);
        add(previewPanel, BorderLayout.CENTER);
        add(buttons, BorderLayout.SOUTH);
        showPreview();
        pack();
        setLocationRelativeTo(owner);
    }

    private void toggle(int index) {
        if (index < 0) return;
        var choice = choices.get(index);
        choices.set(index, new Column.Choice(choice.column(), !choice.enabled()));
        saveChoices();
    }

    private void move(int offset) {
        int index = columnList.getSelectedIndex();
        int next = index + offset;
        if (index < 0 || next < 0 || next >= choices.size()) return;
        var choice = choices.remove(index);
        choices.add(next, choice);
        columnList.setSelectedIndex(next);
        columnList.ensureIndexIsVisible(next);
        saveChoices();
    }

    private void saveChoices() {
        writer.saveExportColumns(session, Column.save(Collections.list(choices.elements())));
        showPreview();
    }

    private List<Column> columns() {
        return Collections.list(choices.elements()).stream().filter(Column.Choice::enabled)
                .map(Column.Choice::column).toList();
    }

    private List<ExportSnapshot.Row> rows() {
        return data.snapshot().rows(browserOnly.isSelected());
    }

    private void showPreview() {
        var columns = columns();
        var rows = rows();
        preview.setModel(new AbstractTableModel() {
            @Override public int getRowCount() { return Math.min(PREVIEW_LIMIT, rows.size()); }
            @Override public int getColumnCount() { return columns.size(); }
            @Override public String getColumnName(int column) { return columns.get(column).toString(); }
            @Override public Object getValueAt(int row, int column) {
                return rows.get(row).value(columns.get(column));
            }
        });
        var renderer = new javax.swing.table.DefaultTableCellRenderer();
        renderer.putClientProperty("html.disable", true);
        preview.setDefaultRenderer(Object.class, renderer);
        for (int i = 0; i < columns.size(); i++) {
            int width = switch (columns.get(i)) {
                case NUMBER -> 45;
                case METHOD -> 70;
                case URL, ROUTE -> 150;
                case PARAMETERS, NOTE -> 128;
                case HEADERS -> 220;
                default -> 115;
            };
            preview.getColumnModel().getColumn(i).setPreferredWidth(width);
        }
        status.setText(rows.size() + " 件" + (rows.size() > PREVIEW_LIMIT ? "（先頭 " + PREVIEW_LIMIT + " 件を表示）" : ""));
        updateControls();
    }

    private void updateControls() {
        save.setEnabled(!busy && !columns().isEmpty());
        copy.setEnabled(save.isEnabled());
        refresh.setEnabled(!busy);
    }

    private void reload() {
        busy = true;
        updateControls();
        writer.readExport(session, result -> SwingUtilities.invokeLater(() -> {
            if (!isDisplayable()) return;
            busy = false;
            if (result == null) {
                updateControls();
                error("最新の出力内容を読み込めませんでした。");
                return;
            }
            data = result;
            showPreview();
        }));
    }

    private void saveCsv() {
        var chooser = new JFileChooser(data.path().getParent().toFile());
        chooser.setFileFilter(new FileNameExtensionFilter("CSV (*.csv)", "csv"));
        String name = data.name().replaceAll("[\\p{Cntrl}<>:\"/\\\\|?*]", "_");
        chooser.setSelectedFile(chooser.getCurrentDirectory().toPath()
                .resolve(name + "_targets_" + NAME_TIME.format(LocalDateTime.now()) + ".csv").toFile());
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        var selected = chooser.getSelectedFile().toPath().toAbsolutePath().normalize();
        var destination = selected.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".csv")
                ? selected : selected.resolveSibling(selected.getFileName() + ".csv");
        if (Files.exists(destination) && JOptionPane.showConfirmDialog(this, "既存のファイルを上書きしますか？",
                "CSV に保存", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
        var columns = columns();
        var rows = rows();
        busy = true;
        updateControls();
        new SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() throws Exception {
                CsvWriter.save(destination, columns, rows);
                return null;
            }

            @Override protected void done() {
                busy = false;
                updateControls();
                try {
                    get();
                    status.setText(rows.size() + " 件を保存しました");
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    error("CSV の保存が中断されました。");
                } catch (java.util.concurrent.ExecutionException failure) {
                    error("CSV を保存できませんでした。\n" + failure.getCause().getMessage());
                }
            }
        }.execute();
    }

    private void copyExcel() {
        var contents = ExcelClipboard.create(columns(), rows());
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(contents, null);
            if (contents.shortened().isEmpty()) {
                status.setText(rows().size() + " 件をコピーしました");
            } else {
                String numbers = contents.shortened().stream().map(Object::toString).collect(Collectors.joining(", "));
                JOptionPane.showMessageDialog(this, "長い値を切った行があります（No. " + numbers + "）",
                        "Excel 用にコピー", JOptionPane.INFORMATION_MESSAGE);
            }
        } catch (IllegalStateException failure) {
            error("クリップボードを使用できませんでした。");
        }
    }

    private void error(String message) {
        JOptionPane.showMessageDialog(this, message, "出力", JOptionPane.ERROR_MESSAGE);
    }
}
