package targetpruner.ui;

import burp.api.montoya.ui.UserInterface;
import com.google.gson.Gson;
import targetpruner.core.Analysis;
import targetpruner.core.Rules;
import targetpruner.model.ExchangeRow;
import targetpruner.store.CaseRows;
import targetpruner.store.CaseWriter;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableColumn;
import javax.swing.table.TableRowSorter;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

final class ExchangeList extends JPanel {
    private static final Gson JSON = new Gson();
    private final UserInterface ui;
    private final CaseWriter writer;
    private final Consumer<String> status;
    private final BiConsumer<Object, CaseRows.Snapshot> settings;
    private final ExchangeTableModel model;
    private final TableRowSorter<ExchangeTableModel> sorter;
    private final JTable table;
    private final DetailPane detail;
    private final TableColumn[] columns = new TableColumn[ExchangeTableModel.HEADERS.length];
    private final JCheckBox inScope = new JCheckBox("範囲内だけ", true);
    private final JCheckBox selected = new JCheckBox("選定だけ");
    private final JCheckBox review = new JCheckBox("要確認だけ");
    private final JCheckBox representatives = new JCheckBox("重複の代表だけ");
    private final JCheckBox hideStatic = new JCheckBox("静的ファイルを隠す", true);
    private final JCheckBox hideBrowser = new JCheckBox("Burp 未通過を隠す");
    private final JCheckBox regex = new JCheckBox("正規表現");
    private final JTextField search = new JTextField(14);
    private final JButton methodsButton = new JButton("メソッド");
    private final JButton manual = new JButton("手動順に戻す");
    private final Timer saveTimer;
    private final Set<String> methods = new TreeSet<>();
    private Object session;
    private Object detailRequest;
    private ExchangeRow detailRow;
    private Analysis analysis;
    private Analysis detailAnalysis;
    private boolean updating;
    private boolean loading;
    private boolean refreshPending;

    private record Column(int index, int width) {}
    private record Sort(int index, SortOrder order) {}
    private record Display(List<Column> columns, List<Sort> sort, boolean inScope, boolean selected,
                           boolean review, boolean representatives, boolean hideStatic, boolean hideBrowser,
                           Set<String> methods, String search, boolean regex) {}

    ExchangeList(CaseWriter writer, UserInterface ui, Consumer<String> status,
                 BiConsumer<Object, CaseRows.Snapshot> settings) {
        super(new BorderLayout());
        this.ui = ui;
        this.writer = writer;
        this.status = status;
        this.settings = settings;
        model = new ExchangeTableModel(writer);
        sorter = new TableRowSorter<>(model);
        table = new JTable(model) {
            @Override
            public String getToolTipText(MouseEvent event) {
                int view = rowAtPoint(event.getPoint());
                int column = columnAtPoint(event.getPoint());
                if (view < 0 || column < 0) return null;
                var row = model.row(convertRowIndexToModel(view));
                int index = convertColumnIndexToModel(column);
                if (index == ExchangeTableModel.REVIEW && row.needsReview()) {
                    return row.reason() == null ? "経路が確定していません" : plainTooltip(row.reason());
                }
                Object value = model.getValueAt(convertRowIndexToModel(view), index);
                return value instanceof String text && !text.isEmpty() ? plainTooltip(text) : null;
            }
        };
        detail = new DetailPane(writer);
        saveTimer = new Timer(300, event -> saveDisplay());
        saveTimer.setRepeats(false);
        table.setRowSorter(sorter);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        table.putClientProperty("terminateEditOnFocusLost", true);
        if (!GraphicsEnvironment.isHeadless()) table.setDragEnabled(true);
        table.setDropMode(DropMode.INSERT_ROWS);
        table.setTransferHandler(new RowTransfer());
        for (int index = 0; index < columns.length; index++) {
            var column = table.getColumnModel().getColumn(index);
            columns[index] = column;
            column.setPreferredWidth(ExchangeTableModel.WIDTHS[index]);
            column.setWidth(ExchangeTableModel.WIDTHS[index]);
            if (index != ExchangeTableModel.SELECTED) column.setCellRenderer(new Cell());
        }
        table.getSelectionModel().addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting() && !updating) showSelected();
        });
        sorter.addRowSorterListener(event -> {
            if (!updating) {
                count();
                scheduleSave();
            }
        });
        table.addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent event) { rowMenu(event); }
            @Override public void mouseReleased(MouseEvent event) { rowMenu(event); }
        });
        table.getTableHeader().addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent event) { columnMenu(event); }
            @Override public void mouseReleased(MouseEvent event) {
                columnMenu(event);
                scheduleSave();
            }
        });
        var filters = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 3));
        for (var filter : List.of(inScope, selected, review, representatives, hideStatic, hideBrowser, regex)) {
            filter.addActionListener(event -> changeFilter());
            if (filter != regex) filters.add(filter);
        }
        methodsButton.addActionListener(event -> methodMenu());
        filters.add(methodsButton);
        filters.add(new JLabel("URL・備考"));
        filters.add(search);
        filters.add(regex);
        manual.addActionListener(event -> sorter.setSortKeys(List.of()));
        filters.add(manual);
        search.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { changeFilter(); }
            @Override public void removeUpdate(DocumentEvent event) { changeFilter(); }
            @Override public void changedUpdate(DocumentEvent event) { changeFilter(); }
        });
        add(filters, BorderLayout.NORTH);
        var split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(table), detail);
        split.setResizeWeight(0.54);
        add(split, BorderLayout.CENTER);
        setVisible(false);
    }

    void refresh(Object current) {
        if (session != current) {
            saveTimer.stop();
            session = current;
            loading = false;
            refreshPending = false;
            detailRequest = null;
            detailRow = null;
            detail.clear();
            updating = true;
            model.replace(session, List.of());
            updating = false;
            setVisible(current != null);
            if (current == null) {
                status.accept("");
                return;
            }
            read(true);
        } else if (current != null) {
            if (loading) refreshPending = true;
            else read(false);
        }
    }

    private void read(boolean opening) {
        Object current = session;
        loading = true;
        writer.readRows(current, snapshot -> SwingUtilities.invokeLater(() -> {
            if (current != session || current != writer.session()) return;
            if (snapshot != null) apply(snapshot, opening);
            else status.accept("通信一覧を読み込めませんでした");
            loading = false;
            if (refreshPending) {
                refreshPending = false;
                read(false);
            }
        }));
    }

    private void apply(CaseRows.Snapshot snapshot, boolean opening) {
        Set<String> preserve = new HashSet<>(selectedIds());
        updating = true;
        try {
            if (table.isEditing()) table.getCellEditor().stopCellEditing();
            analysis = snapshot.analysis();
            model.replace(session, snapshot.rows());
            if (opening) restore(snapshot.display());
            applyFilter();
            table.clearSelection();
            for (int i = 0; i < model.getRowCount(); i++) {
                if (!preserve.contains(model.row(i).id())) continue;
                int view = table.convertRowIndexToView(i);
                if (view >= 0) table.addRowSelectionInterval(view, view);
            }
        } finally {
            updating = false;
        }
        count();
        showSelected();
        settings.accept(session, snapshot);
    }

    private void showSelected() {
        var row = selectedRow();
        if (row == null) {
            detail.clear();
            detailRow = null;
            detailRequest = null;
            return;
        }
        detail.row(session, row);
        if (detailRow != null && row.id().equals(detailRow.id()) && analysis == detailAnalysis
                && java.util.Objects.equals(row.length(), detailRow.length())) return;
        detailRow = row;
        detailAnalysis = analysis;
        Object current = session;
        Object request = new Object();
        detailRequest = request;
        writer.readDetail(current, row.id(), data -> SwingUtilities.invokeLater(() -> {
            if (current == session && current == writer.session() && request == detailRequest) detail.show(data, ui);
        }));
    }

    private ExchangeRow selectedRow() {
        int lead = table.getSelectionModel().getLeadSelectionIndex();
        int row = lead >= 0 && table.isRowSelected(lead) ? lead : table.getSelectedRow();
        return row < 0 ? null : model.row(table.convertRowIndexToModel(row));
    }

    private List<String> selectedIds() {
        return Arrays.stream(table.getSelectedRows()).map(table::convertRowIndexToModel)
                .mapToObj(index -> model.row(index).id()).toList();
    }

    private void changeFilter() {
        if (updating) return;
        applyFilter();
        count();
        scheduleSave();
    }

    private void applyFilter() {
        String value = search.getText();
        Pattern compiled = null;
        try {
            compiled = regex.isSelected() && !value.isEmpty() ? Pattern.compile(value) : null;
            search.setToolTipText(null);
        } catch (PatternSyntaxException invalid) {
            search.setToolTipText("正規表現の構文が正しくないため、文字列として検索します");
        }
        Pattern pattern = compiled;
        String term = value.toLowerCase(Locale.ROOT);
        sorter.setRowFilter(new RowFilter<>() {
            @Override
            public boolean include(Entry<? extends ExchangeTableModel, ? extends Integer> entry) {
                var row = model.row(entry.getIdentifier());
                return (!inScope.isSelected() || row.inScope())
                        && (!selected.isSelected() || row.selected())
                        && (!review.isSelected() || row.needsReview())
                        && (!representatives.isSelected() || model.representative(row))
                        && (!hideStatic.isSelected() || !row.staticFile())
                        && (!hideBrowser.isSelected() || !"BROWSER".equals(row.source()))
                        && (methods.isEmpty() || methods.contains(row.method()))
                        && (pattern == null ? row.url().toLowerCase(Locale.ROOT).contains(term)
                                || row.note().toLowerCase(Locale.ROOT).contains(term)
                                : pattern.matcher(row.url()).find() || pattern.matcher(row.note()).find());
            }
        });
    }

    private void count() {
        status.accept("全体 " + model.getRowCount() + "  /  表示 " + table.getRowCount()
                + "  /  選定 " + model.rows().stream().filter(ExchangeRow::selected).count());
        manual.setEnabled(!sorter.getSortKeys().isEmpty());
        methodsButton.setText(methods.isEmpty() ? "メソッド" : "メソッド (" + methods.size() + ")");
    }

    private void methodMenu() {
        var menu = new JPopupMenu();
        var choices = new TreeSet<>(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"));
        choices.addAll(methods);
        for (var row : model.rows()) choices.add(row.method());
        menu.add(DetailPane.item("すべて", () -> {
            methods.clear();
            changeFilter();
        }));
        for (String method : choices) {
            var item = new JCheckBoxMenuItem(method, methods.contains(method));
            item.addActionListener(event -> {
                if (item.isSelected()) methods.add(method);
                else methods.remove(method);
                changeFilter();
            });
            menu.add(item);
        }
        menu.show(methodsButton, 0, methodsButton.getHeight());
    }

    private void rowMenu(MouseEvent event) {
        if (!event.isPopupTrigger()) return;
        int view = table.rowAtPoint(event.getPoint());
        if (view < 0) return;
        table.setRowSelectionInterval(view, view);
        var row = model.row(table.convertRowIndexToModel(view));
        var current = session;
        var menu = new JPopupMenu();
        menu.add(DetailPane.item(row.selected() ? "選定から外す" : "選定する",
                () -> writer.editRow(current, row.id(), CaseRows.Edit.SELECTED, !row.selected())));
        var representative = DetailPane.item("この行を代表にする",
                () -> writer.moveRows(current, Set.of(row.id()), null, row.id()));
        representative.setEnabled(!model.representative(row));
        menu.add(representative);
        menu.add(DetailPane.item(row.excluded() ? "重複に戻す" : "重複から外す",
                () -> writer.editRow(current, row.id(), CaseRows.Edit.EXCLUDED, !row.excluded())));
        var clear = DetailPane.item("要確認を外す",
                () -> writer.editRow(current, row.id(), CaseRows.Edit.REVIEW, true));
        clear.setEnabled(row.needsReview());
        menu.add(clear);
        var parameters = new JMenu("パラメーターの判定");
        var remove = DetailPane.item("行を削除", () -> {
            if (JOptionPane.showConfirmDialog(this, "#" + row.captureNo() + " を削除しますか？", "行を削除",
                    JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) writer.deleteRow(current, row.id());
        });
        menu.add(parameters);
        menu.addSeparator();
        menu.add(remove);
        if (detailRow != null && detailRow.id().equals(row.id())) populateParameters(parameters, detail.fields(), current);
        if (parameters.getItemCount() == 0) {
            parameters.setEnabled(false);
            writer.readDetail(current, row.id(), data -> SwingUtilities.invokeLater(() -> {
                if (session == current && data != null && menu.isVisible()) {
                    populateParameters(parameters, data.fields(), current);
                    parameters.setEnabled(parameters.getItemCount() != 0);
                }
            }));
        }
        menu.show(table, event.getX(), event.getY());
    }

    private void populateParameters(JMenu menu, List<Analysis.Field> fields, Object current) {
        var keys = new HashSet<Rules.OverrideKey>();
        for (var field : fields) {
            if (field.key() == null || field.key().kind() != Rules.Kind.PARAM || !keys.add(field.key())) continue;
            var children = new JMenu(field.name());
            children.add(DetailPane.item("動作として扱う", () -> writer.setOverride(current, field.key(), Rules.Decision.ACTION)));
            children.add(DetailPane.item("値として扱う", () -> writer.setOverride(current, field.key(), Rules.Decision.LITERAL)));
            if (field.overridden()) children.add(DetailPane.item("上書きを解除", () -> writer.setOverride(current, field.key(), null)));
            menu.add(children);
        }
    }

    private void columnMenu(MouseEvent event) {
        if (!event.isPopupTrigger() || session == null) return;
        var menu = new JPopupMenu();
        for (TableColumn column : columns) {
            boolean visible = columnView(column) >= 0;
            var item = new JCheckBoxMenuItem(column.getHeaderValue().toString(), visible);
            item.setEnabled(!visible || table.getColumnCount() > 1);
            item.addActionListener(action -> {
                if (item.isSelected()) table.addColumn(column);
                else table.removeColumn(column);
                scheduleSave();
            });
            menu.add(item);
        }
        menu.show(table.getTableHeader(), event.getX(), event.getY());
    }

    private int columnView(TableColumn column) {
        for (int i = 0; i < table.getColumnCount(); i++) {
            if (table.getColumnModel().getColumn(i) == column) return i;
        }
        return -1;
    }

    private void scheduleSave() {
        if (session != null && !updating) saveTimer.restart();
    }

    void saveDisplay() {
        if (session == null) return;
        saveTimer.stop();
        List<Column> visible = new ArrayList<>();
        for (int i = 0; i < table.getColumnCount(); i++) {
            TableColumn column = table.getColumnModel().getColumn(i);
            visible.add(new Column(column.getModelIndex(), column.getWidth()));
        }
        var order = sorter.getSortKeys().stream().map(key -> new Sort(key.getColumn(), key.getSortOrder())).toList();
        writer.saveDisplay(session, JSON.toJson(new Display(visible, order, inScope.isSelected(), selected.isSelected(),
                review.isSelected(), representatives.isSelected(), hideStatic.isSelected(), hideBrowser.isSelected(),
                methods, search.getText(), regex.isSelected())));
    }

    private void restore(String saved) {
        Display display = display(saved);
        inScope.setSelected(display == null || display.inScope());
        selected.setSelected(display != null && display.selected());
        review.setSelected(display != null && display.review());
        representatives.setSelected(display != null && display.representatives());
        hideStatic.setSelected(display == null || display.hideStatic());
        hideBrowser.setSelected(display != null && display.hideBrowser());
        regex.setSelected(display != null && display.regex());
        search.setText(display == null ? "" : display.search());
        methods.clear();
        if (display != null) methods.addAll(display.methods());
        for (TableColumn column : columns) {
            if (columnView(column) >= 0) table.removeColumn(column);
        }
        var layout = display == null ? java.util.stream.IntStream.range(0, columns.length)
                .mapToObj(index -> new Column(index, ExchangeTableModel.WIDTHS[index])).toList() : display.columns();
        for (var savedColumn : layout) {
            var column = columns[savedColumn.index()];
            column.setPreferredWidth(savedColumn.width());
            column.setWidth(savedColumn.width());
            table.addColumn(column);
        }
        sorter.setSortKeys(display == null ? List.of() : display.sort().stream()
                .map(key -> new RowSorter.SortKey(key.index(), key.order())).toList());
    }

    private Display display(String saved) {
        if (saved.isEmpty()) return null;
        try {
            Display parsed = JSON.fromJson(saved, Display.class);
            if (parsed == null || parsed.columns() == null || parsed.columns().isEmpty()
                    || parsed.sort() == null || parsed.methods() == null || parsed.search() == null) return null;
            var seen = new HashSet<Integer>();
            for (var column : parsed.columns()) {
                if (column == null || column.index() < 0 || column.index() >= columns.length
                        || !seen.add(column.index())) return null;
            }
            for (var sort : parsed.sort()) {
                if (sort == null || sort.order() == null || sort.index() < 0 || sort.index() >= columns.length) return null;
            }
            return parsed;
        } catch (com.google.gson.JsonParseException invalid) {
            return null;
        }
    }

    private final class Cell extends DefaultTableCellRenderer {
        Cell() {
            putClientProperty("html.disable", true);
        }

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean highlighted,
                                                       boolean focus, int row, int column) {
            int index = table.convertColumnIndexToModel(column);
            Object displayed = index == 14 && value instanceof Long time ? ExchangeTableModel.time(time) : value;
            super.getTableCellRendererComponent(table, displayed, highlighted, focus, row, column);
            var exchange = model.row(table.convertRowIndexToModel(row));
            setFont(table.getFont().deriveFont(index == ExchangeTableModel.GROUP && model.representative(exchange)
                    ? Font.BOLD : table.getFont().getStyle()));
            if (!highlighted && "BROWSER".equals(exchange.source())) setForeground(Color.GRAY);
            else setForeground(highlighted ? table.getSelectionForeground() : table.getForeground());
            return this;
        }
    }

    static String plainTooltip(String value) {
        return value.regionMatches(true, 0, "<html>", 0, 6) ? " " + value : value;
    }

    private final class RowTransfer extends TransferHandler {
        private Set<String> moving = Set.of();
        private Object sourceSession;

        @Override public int getSourceActions(JComponent component) { return MOVE; }

        @Override
        protected Transferable createTransferable(JComponent component) {
            if (!sorter.getSortKeys().isEmpty()) {
                status.accept("手動順の表示でだけ動かせます");
                return null;
            }
            moving = Set.copyOf(selectedIds());
            sourceSession = session;
            return moving.isEmpty() ? null : new StringSelection("");
        }

        @Override
        public boolean canImport(TransferSupport support) {
            return support.isDrop() && sourceSession == session && !moving.isEmpty() && sorter.getSortKeys().isEmpty();
        }

        @Override
        public boolean importData(TransferSupport support) {
            if (!canImport(support) || table.getRowCount() == 0) return false;
            int view = ((JTable.DropLocation) support.getDropLocation()).getRow();
            int index = view < table.getRowCount() ? table.convertRowIndexToModel(view)
                    : table.convertRowIndexToModel(table.getRowCount() - 1) + 1;
            String before = index < model.getRowCount() ? model.row(index).id() : null;
            writer.moveRows(session, moving, before, null);
            return true;
        }

        @Override
        protected void exportDone(JComponent component, Transferable data, int action) {
            moving = Set.of();
            sourceSession = null;
        }
    }
}
