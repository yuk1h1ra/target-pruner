package targetpruner.ui;

import targetpruner.model.ExchangeRow;
import targetpruner.store.CaseRows;
import targetpruner.store.CaseWriter;

import javax.swing.table.AbstractTableModel;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class ExchangeTableModel extends AbstractTableModel {
    static final String[] HEADERS = {"#", "選定", "重複", "要確認", "通信元", "範囲", "ホスト", "メソッド",
            "URL", "状態", "長さ", "MIME", "遷移", "備考", "時刻"};
    static final int[] WIDTHS = {47, 50, 57, 67, 74, 65, 112, 71, 235, 51, 78, 105, 125, 180, 78};
    static final int SELECTED = 1;
    static final int GROUP = 2;
    static final int REVIEW = 3;
    static final int NOTE = 13;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());
    private final CaseWriter writer;
    private List<ExchangeRow> rows = List.of();
    private Set<String> representatives = Set.of();
    private Object session;

    ExchangeTableModel(CaseWriter writer) {
        this.writer = writer;
    }

    void replace(Object caseSession, List<ExchangeRow> updated) {
        session = caseSession;
        rows = updated;
        var seen = new HashSet<String>();
        var first = new HashSet<String>();
        for (var row : rows) {
            if (row.dupKey().isEmpty() || seen.add(row.dupKey())) first.add(row.id());
        }
        representatives = first;
        fireTableDataChanged();
    }

    List<ExchangeRow> rows() { return rows; }
    ExchangeRow row(int index) { return rows.get(index); }
    boolean representative(ExchangeRow row) { return representatives.contains(row.id()); }

    @Override public int getColumnCount() { return HEADERS.length; }
    @Override public int getRowCount() { return rows.size(); }
    @Override public String getColumnName(int column) { return HEADERS[column]; }

    @Override
    public Class<?> getColumnClass(int column) {
        return switch (column) {
            case 0, GROUP, 10, 14 -> Long.class;
            case SELECTED -> Boolean.class;
            case 9 -> Integer.class;
            default -> String.class;
        };
    }

    @Override
    public Object getValueAt(int index, int column) {
        ExchangeRow row = row(index);
        return switch (column) {
            case 0 -> row.captureNo();
            case SELECTED -> row.selected();
            case GROUP -> row.group();
            case REVIEW -> row.needsReview() ? "要確認" : "";
            case 4 -> switch (row.source()) {
                case "BROWSER" -> "Burp 未通過";
                case "BOTH" -> "両方";
                default -> "Burp";
            };
            case 5 -> row.inScope() ? "範囲内" : "範囲外";
            case 6 -> host(row);
            case 7 -> row.method();
            case 8 -> row.target();
            case 9 -> row.status();
            case 10 -> row.length();
            case 11 -> row.mime();
            case 12 -> row.transition();
            case NOTE -> row.note();
            case 14 -> row.requestedAt();
            default -> throw new IndexOutOfBoundsException(column);
        };
    }

    static String time(long milliseconds) {
        return TIME.format(Instant.ofEpochMilli(milliseconds));
    }

    private static String host(ExchangeRow row) {
        String host = row.host();
        if (host == null || row.port() <= 0 || row.port() == (row.secure() ? 443 : 80)) return host;
        return (host.contains(":") && !host.startsWith("[") ? "[" + host + "]" : host) + ":" + row.port();
    }

    @Override public boolean isCellEditable(int row, int column) { return column == SELECTED || column == NOTE; }

    @Override
    public void setValueAt(Object value, int index, int column) {
        writer.editRow(session, row(index).id(), column == SELECTED ? CaseRows.Edit.SELECTED : CaseRows.Edit.NOTE, value);
    }
}
