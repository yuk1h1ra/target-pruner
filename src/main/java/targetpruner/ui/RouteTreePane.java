package targetpruner.ui;

import burp.api.montoya.ui.UserInterface;
import com.google.gson.Gson;
import targetpruner.core.Analysis;
import targetpruner.core.RouteTree;
import targetpruner.model.ExchangeRow;
import targetpruner.store.CaseRows;
import targetpruner.store.CaseWriter;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

final class RouteTreePane extends JPanel {
    private static final Gson JSON = new Gson();
    private static final List<String> UNRESOLVED = List.of();
    private static final String[] HEADERS = {"操作・通信", "選定", "重複", "状態", "長さ", "MIME", "備考"};
    private static final int[] WIDTHS = {385, 45, 62, 60, 79, 100, 260};
    private record Display(boolean inScope, boolean hideStatic, boolean hideDuplicates, String search,
                           Set<List<String>> collapsed) {}
    private record Line(List<String> path, String title, ExchangeRow exchange) {
        boolean operation() { return exchange == null; }
    }

    private final CaseWriter writer;
    private final UserInterface ui;
    private final ExchangeList list;
    private final Consumer<String> status;
    private final DetailPane detail;
    private final TreeModel model = new TreeModel();
    private final JTable table = new JTable(model);
    private final JCheckBox inScope = new JCheckBox("範囲内だけ", true);
    private final JCheckBox hideStatic = new JCheckBox("静的ファイルを隠す", true);
    private final JCheckBox hideDuplicates = new JCheckBox("重複を隠す");
    private final JTextField search = new JTextField(17);
    private final Set<List<String>> collapsed = new HashSet<>();
    private final Timer saveTimer;
    private RouteTree.Tree<ExchangeRow> tree = RouteTree.build(List.of());
    private DuplicateDisplay duplicates = new DuplicateDisplay(List.of());
    private Object session;
    private Analysis analysis;
    private Analysis detailAnalysis;
    private ExchangeRow inspected;
    private Object detailRequest;
    private boolean updating;
    private int shown;
    private int all;
    private long selected;

    RouteTreePane(CaseWriter writer, UserInterface ui, ExchangeList list, Consumer<String> status) {
        super(new BorderLayout());
        this.writer = writer;
        this.ui = ui;
        this.list = list;
        this.status = status;
        detail = new DetailPane(writer);
        saveTimer = new Timer(300, event -> saveDisplay());
        saveTimer.setRepeats(false);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowHeight(Math.max(table.getRowHeight(), 25));
        table.getTableHeader().setReorderingAllowed(false);
        if (!GraphicsEnvironment.isHeadless()) table.setDragEnabled(true);
        table.setDropMode(DropMode.ON_OR_INSERT_ROWS);
        table.setTransferHandler(new TreeTransfer());
        var renderer = new Cell();
        var checkbox = table.getDefaultRenderer(Boolean.class);
        for (int i = 0; i < WIDTHS.length; i++) {
            var column = table.getColumnModel().getColumn(i);
            column.setPreferredWidth(WIDTHS[i]);
            if (i == 1) {
                column.setCellRenderer((view, value, selected, focus, row, col) -> value == null
                        ? renderer.getTableCellRendererComponent(view, "", selected, focus, row, col)
                        : checkbox.getTableCellRendererComponent(view, value, selected, focus, row, col));
            } else column.setCellRenderer(renderer);
        }
        table.getSelectionModel().addListSelectionListener(event -> {
            if (!updating && !event.getValueIsAdjusting()) showSelection();
        });
        table.addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent event) { popup(event); }
            @Override public void mouseReleased(MouseEvent event) { popup(event); }
            @Override public void mouseClicked(MouseEvent event) {
                int row = table.rowAtPoint(event.getPoint());
                if (SwingUtilities.isLeftMouseButton(event) && row >= 0 && table.columnAtPoint(event.getPoint()) == 0) {
                    toggle(model.lines.get(row));
                }
            }
            private void popup(MouseEvent event) {
                int row = table.rowAtPoint(event.getPoint());
                if (!event.isPopupTrigger() || row < 0 || model.lines.get(row).operation()) return;
                table.setRowSelectionInterval(row, row);
                var exchange = model.lines.get(row).exchange();
                list.showRowMenu(event, session, exchange, inspected != null && inspected.id().equals(exchange.id())
                        ? detail.fields() : List.of());
            }
        });
        table.getInputMap().put(KeyStroke.getKeyStroke("SPACE"), "toggleOperation");
        table.getActionMap().put("toggleOperation", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) {
                var line = selection();
                if (line == null) return;
                if (line.operation()) toggle(line);
                else writer.editRow(session, line.exchange().id(), CaseRows.Edit.SELECTED, !line.exchange().selected());
            }
        });

        var filters = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 3));
        for (var toggle : List.of(inScope, hideStatic, hideDuplicates)) {
            toggle.addActionListener(event -> changed());
            filters.add(toggle);
        }
        filters.add(new JLabel("URL・備考"));
        filters.add(search);
        search.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { changed(); }
            @Override public void removeUpdate(DocumentEvent event) { changed(); }
            @Override public void changedUpdate(DocumentEvent event) { changed(); }
        });
        var controls = new JPanel(new FlowLayout(FlowLayout.TRAILING, 6, 3));
        var open = new JButton("すべて開く");
        open.addActionListener(event -> {
            collapsed.clear();
            changed();
        });
        var close = new JButton("すべて閉じる");
        close.addActionListener(event -> {
            collapseAll(List.of(), tree.roots());
            collapsed.add(UNRESOLVED);
            changed();
        });
        controls.add(open);
        controls.add(close);
        var bar = new JPanel(new BorderLayout());
        bar.add(filters, BorderLayout.CENTER);
        bar.add(controls, BorderLayout.EAST);
        add(bar, BorderLayout.NORTH);
        var split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(table), detail);
        split.setResizeWeight(0.54);
        add(split, BorderLayout.CENTER);
    }

    void snapshot(Object current, CaseRows.Snapshot snapshot) {
        if (current != session) {
            saveTimer.stop();
            session = current;
            inspected = null;
            detailRequest = null;
            detail.clear();
            restore(snapshot.treeDisplay());
        }
        analysis = snapshot.analysis();
        tree = RouteTree.build(snapshot.rows(), snapshot.siblingOrder());
        duplicates = new DuplicateDisplay(tree.ordered());
        all = snapshot.rows().size();
        selected = snapshot.rows().stream().filter(ExchangeRow::selected).count();
        redraw();
    }

    void clear() {
        session = null;
        saveTimer.stop();
        tree = RouteTree.build(List.of());
        model.lines = List.of();
        model.fireTableDataChanged();
        detail.clear();
        inspected = null;
        detailRequest = null;
    }

    private void restore(String saved) {
        updating = true;
        try {
            Display display = null;
            try {
                if (!saved.isEmpty()) display = JSON.fromJson(saved, Display.class);
            } catch (com.google.gson.JsonParseException ignored) {
                // Use the default display settings if the stored view is malformed.
            }
            inScope.setSelected(display == null || display.inScope());
            hideStatic.setSelected(display == null || display.hideStatic());
            hideDuplicates.setSelected(display != null && display.hideDuplicates());
            search.setText(display == null ? "" : display.search());
            collapsed.clear();
            if (display != null && display.collapsed() != null) collapsed.addAll(display.collapsed());
        } finally {
            updating = false;
        }
    }

    void saveDisplay() {
        if (session == null) return;
        saveTimer.stop();
        writer.saveTreeDisplay(session, JSON.toJson(new Display(inScope.isSelected(), hideStatic.isSelected(),
                hideDuplicates.isSelected(), search.getText(), collapsed)));
    }

    private void changed() {
        if (updating) return;
        redraw();
        if (session != null) saveTimer.restart();
    }

    private void toggle(Line line) {
        if (!line.operation()) return;
        if (!collapsed.remove(line.path())) collapsed.add(line.path());
        changed();
    }

    private void collapseAll(List<String> parent, List<RouteTree.Operation<ExchangeRow>> nodes) {
        for (var node : nodes) {
            var path = append(parent, node.label());
            collapsed.add(path);
            collapseAll(path, node.children());
        }
    }

    private static List<String> append(List<String> parent, String label) {
        var path = new ArrayList<>(parent);
        path.add(label);
        return List.copyOf(path);
    }

    private void redraw() {
        var old = selection();
        var lines = new ArrayList<Line>();
        shown = 0;
        addBranches(lines, List.of(), tree.roots());
        var unresolved = tree.unresolved().stream().filter(this::matches).toList();
        if (!unresolved.isEmpty()) {
            long reviews = unresolved.stream().filter(ExchangeRow::needsReview).count();
            lines.add(new Line(UNRESOLVED, "経路未確定（要確認 " + reviews + "）", null));
            if (!collapsed.contains(UNRESOLVED)) addExchanges(lines, UNRESOLVED, unresolved);
        }
        updating = true;
        try {
            if (table.isEditing()) table.getCellEditor().cancelCellEditing();
            model.lines = lines;
            model.fireTableDataChanged();
            table.clearSelection();
            if (old != null) {
                for (int i = 0; i < lines.size(); i++) {
                    var line = lines.get(i);
                    if (old.operation() ? line.operation() && old.path().equals(line.path())
                            : !line.operation() && old.exchange().id().equals(line.exchange().id())) {
                        table.setRowSelectionInterval(i, i);
                        break;
                    }
                }
            }
        } finally {
            updating = false;
        }
        showSelection();
        updateStatus();
    }

    private void addBranches(List<Line> result, List<String> parent, List<RouteTree.Operation<ExchangeRow>> nodes) {
        for (var node : nodes) {
            var path = append(parent, node.label());
            var exchanges = node.exchanges();
            long eligible = exchanges.stream().filter(ExchangeRow::selected).count();
            result.add(new Line(path, node.label() + "    " + eligible + " / " + exchanges.size(), null));
            if (!collapsed.contains(path)) {
                addExchanges(result, path, exchanges.stream().filter(this::matches).toList());
                addBranches(result, path, node.children());
            }
        }
    }

    private void addExchanges(List<Line> result, List<String> path, List<ExchangeRow> exchanges) {
        for (var row : exchanges) result.add(new Line(path, "#" + row.captureNo() + "  " + row.method() + "  " + row.target(), row));
        shown += exchanges.size();
    }

    private boolean matches(ExchangeRow row) {
        String term = search.getText().toLowerCase(Locale.ROOT);
        return (!inScope.isSelected() || row.inScope()) && (!hideStatic.isSelected() || !row.staticFile())
                && (!hideDuplicates.isSelected() || duplicates.representative(row))
                && (row.url().toLowerCase(Locale.ROOT).contains(term) || row.note().toLowerCase(Locale.ROOT).contains(term));
    }

    void updateStatus() {
        status.accept("全体 " + all + "  /  表示 " + shown + "  /  選定 " + selected);
    }

    private Line selection() {
        int index = table.getSelectedRow();
        return index >= 0 && index < model.lines.size() ? model.lines.get(index) : null;
    }

    private void showSelection() {
        var line = selection();
        var row = line == null ? null : line.exchange();
        if (row == null) {
            detail.clear();
            inspected = null;
            detailRequest = null;
            return;
        }
        detail.row(session, row);
        if (inspected != null && inspected.id().equals(row.id()) && analysis == detailAnalysis
                && Objects.equals(inspected.length(), row.length())) return;
        inspected = row;
        detailAnalysis = analysis;
        Object current = session;
        Object request = new Object();
        detailRequest = request;
        writer.readDetail(current, row.id(), result -> SwingUtilities.invokeLater(() -> {
            if (current == session && current == writer.session() && request == detailRequest) detail.show(result, ui);
        }));
    }

    private final class TreeModel extends AbstractTableModel {
        private List<Line> lines = List.of();
        @Override public int getRowCount() { return lines.size(); }
        @Override public int getColumnCount() { return HEADERS.length; }
        @Override public String getColumnName(int col) { return HEADERS[col]; }
        @Override public Class<?> getColumnClass(int col) { return col == 1 ? Boolean.class : String.class; }
        @Override public boolean isCellEditable(int row, int col) { return col == 1 && !lines.get(row).operation(); }
        @Override public void setValueAt(Object value, int row, int col) {
            writer.editRow(session, lines.get(row).exchange().id(), CaseRows.Edit.SELECTED, value);
        }

        @Override
        public Object getValueAt(int rowIndex, int col) {
            var line = lines.get(rowIndex);
            var row = line.exchange();
            if (col == 0) return line.title();
            if (row == null) return null;
            return switch (col) {
                case 1 -> row.selected();
                case 2 -> duplicates.label(row);
                case 3 -> row.status();
                case 4 -> row.length();
                case 5 -> row.mime();
                case 6 -> row.note();
                default -> null;
            };
        }
    }

    private final class Cell extends DefaultTableCellRenderer {
        Cell() { putClientProperty("html.disable", true); }

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focus,
                                                       int row, int column) {
            var line = model.lines.get(row);
            super.getTableCellRendererComponent(table, value, selected, focus, row, column);
            setFont(table.getFont().deriveFont(line.operation() ? Font.BOLD : table.getFont().getStyle()));
            if (!selected && !line.operation() && !duplicates.representative(line.exchange())) setForeground(Color.GRAY);
            else setForeground(selected ? table.getSelectionForeground() : table.getForeground());
            setToolTipText(null);
            if (column == 0) {
                int depth = line.operation() ? Math.max(0, line.path().size() - 1) : Math.max(1, line.path().size());
                setBorder(BorderFactory.createEmptyBorder(0, 5 + depth * 17, 0, 2));
                if (line.operation()) {
                    setText((collapsed.contains(line.path()) ? "▸  " : "▾  ") + line.title());
                    if (line.path().isEmpty()) setToolTipText("通信を操作の行にドラッグして経路を設定できます");
                }
                else setToolTipText(ExchangeList.plainTooltip(line.exchange().url()));
            }
            return this;
        }
    }

    private final class TreeTransfer extends TransferHandler {
        private Line moving;
        private Object sourceSession;
        private record Target(Line line, boolean after) {}

        @Override public int getSourceActions(JComponent component) { return MOVE; }
        @Override protected Transferable createTransferable(JComponent component) {
            var line = selection();
            if (line == null || line.operation() && line.path().isEmpty()) return null;
            moving = line;
            sourceSession = session;
            return new StringSelection("");
        }

        private Target target(TransferSupport support) {
            if (!support.isDrop() || moving == null || sourceSession != session) return null;
            var location = (JTable.DropLocation) support.getDropLocation();
            int index = location.getRow();
            if (index < 0) return null;
            var next = index < model.lines.size() ? model.lines.get(index) : null;
            if (moving.operation()) {
                if (!location.isInsertRow()) {
                    if (!sibling(next)) return null;
                    var cell = table.getCellRect(index, 0, true);
                    boolean after = location.getDropPoint().y >= cell.y + cell.height / 2;
                    return new Target(next, after);
                }
                if (sibling(next)) return new Target(next, false);
                var previous = index > 0 ? model.lines.get(index - 1) : null;
                return sibling(previous) ? new Target(previous, true) : null;
            }
            if (!location.isInsertRow()) {
                return next != null && next.operation() && !next.path().isEmpty() ? new Target(next, false) : null;
            }
            if (sameOperation(next)) return new Target(next, false);
            var previous = index > 0 ? model.lines.get(index - 1) : null;
            return sameOperation(previous) ? new Target(previous, true) : null;
        }

        private boolean sibling(Line line) {
            int size = moving.path().size();
            return line != null && line.operation() && line.path().size() == size
                    && !line.path().equals(moving.path())
                    && line.path().subList(0, size - 1).equals(moving.path().subList(0, size - 1));
        }

        private boolean sameOperation(Line line) {
            return line != null && !line.operation() && line.path().equals(moving.path())
                    && !line.exchange().id().equals(moving.exchange().id());
        }

        @Override public boolean canImport(TransferSupport support) { return target(support) != null; }
        @Override public boolean importData(TransferSupport support) {
            var target = target(support);
            if (target == null) return false;
            if (moving.operation()) {
                writer.reorderOperation(session, moving.path(), target.line().path(), target.after());
                return true;
            }
            String id = moving.exchange().id();
            if (target.line().operation()) {
                collapsed.remove(target.line().path());
                saveDisplay();
                writer.attachRow(session, id, target.line().path());
            } else {
                writer.reorderRow(session, id, target.line().exchange().id(), target.after());
            }
            return true;
        }

        @Override protected void exportDone(JComponent component, Transferable data, int action) {
            moving = null;
            sourceSession = null;
        }
    }
}
