package targetpruner.export;

import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.util.ArrayList;
import java.util.List;

public final class ExcelClipboard {
    private static final int LIMIT = 32_767;
    private static final String SUFFIX = "…（以下省略）";
    private static final String CELL = "<td style=\"mso-number-format:'\\@';white-space:pre-wrap\" x:str sdnum=\"1033;0;@\">";
    private static final String BREAK = "<br style=\"mso-data-placement:same-cell\">";
    private static final DataFlavor HTML = DataFlavor.fragmentHtmlFlavor;

    private ExcelClipboard() {}

    public record Contents(String html, String text, List<Integer> shortened) implements Transferable {
        public Contents { shortened = List.copyOf(shortened); }

        @Override public DataFlavor[] getTransferDataFlavors() {
            return new DataFlavor[]{HTML, DataFlavor.stringFlavor};
        }

        @Override public boolean isDataFlavorSupported(DataFlavor flavor) {
            return HTML.equals(flavor) || DataFlavor.stringFlavor.equals(flavor);
        }

        @Override public Object getTransferData(DataFlavor flavor) throws UnsupportedFlavorException {
            if (HTML.equals(flavor)) return html;
            if (DataFlavor.stringFlavor.equals(flavor)) return text;
            throw new UnsupportedFlavorException(flavor);
        }
    }

    public static Contents create(List<Column> columns, List<ExportSnapshot.Row> rows) {
        StringBuilder html = new StringBuilder("<table xmlns:x=\"urn:schemas-microsoft-com:office:excel\">");
        StringBuilder text = new StringBuilder();
        List<Integer> shortened = new ArrayList<>();
        append(html, text, columns.stream().map(Column::toString).toList());
        for (var row : rows) {
            var values = columns.stream().map(row::value).toList();
            if (values.stream().anyMatch(value -> value.length() > LIMIT)) shortened.add(row.number());
            append(html, text, values.stream().map(ExcelClipboard::limit).toList());
        }
        return new Contents(html.append("</table>").toString(), text.toString(), shortened);
    }

    private static String limit(String value) {
        if (value.length() <= LIMIT) return value;
        int end = LIMIT - SUFFIX.length();
        if (Character.isHighSurrogate(value.charAt(end - 1)) && Character.isLowSurrogate(value.charAt(end))) end--;
        return value.substring(0, end) + SUFFIX;
    }

    private static void append(StringBuilder html, StringBuilder text, List<String> values) {
        if (text.length() > 0) text.append("\r\n");
        text.append(String.join("\t", values.stream().map(value -> CsvWriter.quote(value, '\t')).toList()));
        html.append("<tr>");
        for (String value : values) {
            html.append(CELL).append(escape(value)).append("</td>");
        }
        html.append("</tr>");
    }

    private static String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;")
                .replace("\r\n", "\n").replace('\r', '\n').replace("\n", BREAK)
                .replace("\t", "&#9;");
    }
}
