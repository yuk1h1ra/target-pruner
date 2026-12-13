package targetpruner.ui;

import burp.api.montoya.core.ByteArray;
import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.ui.UserInterface;
import burp.api.montoya.ui.editor.EditorOptions;
import burp.api.montoya.ui.editor.HttpRequestEditor;
import burp.api.montoya.ui.editor.HttpResponseEditor;
import targetpruner.core.Analysis;
import targetpruner.core.Rules;
import targetpruner.model.ExchangeRow;
import targetpruner.store.CaseRows;
import targetpruner.store.CaseWriter;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.HexFormat;
import java.util.List;

final class DetailPane extends JSplitPane {
    private final MessagePane request = new MessagePane();
    private final MessagePane response = new MessagePane();
    private final JLabel transition = new JLabel();
    private final JLabel confidence = new JLabel();
    private final JTextArea note = new JTextArea(3, 15);
    private final JButton editTransition = new JButton("経路を手で直す");
    private final JButton resetTransition = new JButton("手で直した経路を消す");
    private final JButton saveNote = new JButton("備考を保存");
    private final DefaultTableModel parameters = new DefaultTableModel(
            new String[]{"名前", "値", "判定", "上書き"}, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private final CaseWriter writer;
    private Object session;
    private ExchangeRow row;
    private List<Analysis.Field> fields = List.of();
    private HttpRequestEditor requestEditor;
    private HttpResponseEditor responseEditor;

    DetailPane(CaseWriter writer) {
        super(HORIZONTAL_SPLIT);
        this.writer = writer;
        setResizeWeight(0.55);
        var messages = new JTabbedPane();
        messages.addTab("Request", request);
        messages.addTab("Response", response);
        setLeftComponent(messages);

        var route = new JPanel(new BorderLayout());
        var labels = new JPanel(new java.awt.GridLayout(0, 1));
        transition.putClientProperty("html.disable", true);
        labels.add(transition);
        labels.add(confidence);
        route.add(labels, BorderLayout.CENTER);
        var routeButtons = new JPanel(new FlowLayout(FlowLayout.LEADING));
        routeButtons.add(editTransition);
        routeButtons.add(resetTransition);
        route.add(routeButtons, BorderLayout.SOUTH);
        editTransition.addActionListener(event -> editTransition());
        resetTransition.addActionListener(event -> edit(CaseRows.Edit.TRANSITION, null));

        var fieldTable = new JTable(parameters);
        var fieldRenderer = new javax.swing.table.DefaultTableCellRenderer();
        fieldRenderer.putClientProperty("html.disable", true);
        fieldTable.setDefaultRenderer(Object.class, fieldRenderer);
        fieldTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        fieldTable.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mousePressed(java.awt.event.MouseEvent event) { popup(event); }
            @Override public void mouseReleased(java.awt.event.MouseEvent event) { popup(event); }
            private void popup(java.awt.event.MouseEvent event) {
                int index = fieldTable.rowAtPoint(event.getPoint());
                if (!event.isPopupTrigger() || index < 0) return;
                var field = fields.get(index);
                if (field.key() == null) return;
                fieldTable.setRowSelectionInterval(index, index);
                var menu = new JPopupMenu();
                addDecisions(menu, field, writer, session);
                menu.show(fieldTable, event.getX(), event.getY());
            }
        });
        var remarks = new JPanel(new BorderLayout());
        remarks.add(new JLabel("備考"), BorderLayout.NORTH);
        remarks.add(new JScrollPane(note), BorderLayout.CENTER);
        remarks.add(saveNote, BorderLayout.SOUTH);
        note.setLineWrap(true);
        saveNote.addActionListener(event -> {
            edit(CaseRows.Edit.NOTE, note.getText());
            note.transferFocus();
        });
        var metadata = new JPanel(new BorderLayout());
        metadata.add(route, BorderLayout.NORTH);
        metadata.add(new JScrollPane(fieldTable), BorderLayout.CENTER);
        metadata.add(remarks, BorderLayout.SOUTH);
        setRightComponent(metadata);
        clear();
    }

    void clear() {
        row(null, null);
        request.notice("通信を選択してください");
        response.notice("通信を選択してください");
        showFields(List.of());
    }

    void row(Object caseSession, ExchangeRow next) {
        boolean changed = next == null || row == null || !row.id().equals(next.id()) || session != caseSession;
        String previousNote = row == null ? "" : row.note();
        session = caseSession;
        row = next;
        boolean open = next != null;
        transition.setText(open && next.transition() != null && !next.transition().isBlank() ? next.transition() : "経路なし");
        transition.setToolTipText(ExchangeList.plainTooltip(transition.getText()));
        String reason = open ? next.reason() : null;
        confidence.setText(!open ? "" : next.manualTransition() ? "手動経路"
                : "確度 " + next.confidence() + (reason == null ? "" : "  " + reason));
        editTransition.setEnabled(open);
        resetTransition.setEnabled(open && next.manualTransition());
        note.setEditable(open);
        saveNote.setEnabled(open);
        if (changed || note.getText().equals(previousNote)) {
            note.setText(open ? next.note() : "");
        }
        if (changed && open) {
            request.notice("読込中…");
            response.notice("読込中…");
            showFields(List.of());
        }
    }

    void show(CaseRows.Detail detail, UserInterface ui) {
        if (row == null) return;
        if (detail == null) {
            request.notice("原文を読み込めませんでした");
            response.notice("原文を読み込めませんでした");
            return;
        }
        showFields(detail.fields());
        var capture = detail.request();
        if (capture == null) {
            request.notice("Burp を通っていないため原文がありません");
            response.notice("Burp を通っていないため原文がありません");
        } else {
            request.message(capture.bytes(), () -> {
                if (requestEditor == null) requestEditor = ui.createHttpRequestEditor(EditorOptions.READ_ONLY);
                var service = HttpService.httpService(capture.host(), capture.port(), capture.secure());
                requestEditor.setRequest(HttpRequest.httpRequest(service, ByteArray.byteArray(capture.bytes())));
                return requestEditor.uiComponent();
            });
            if (detail.response() == null) {
                response.notice(row.responseOmitted() ? "範囲外のため応答は保存していません" : "応答はありません");
            } else {
                response.message(detail.response(), () -> {
                    if (responseEditor == null) responseEditor = ui.createHttpResponseEditor(EditorOptions.READ_ONLY);
                    responseEditor.setResponse(HttpResponse.httpResponse(ByteArray.byteArray(detail.response())));
                    return responseEditor.uiComponent();
                });
            }
        }
    }

    private void showFields(List<Analysis.Field> data) {
        fields = data;
        parameters.setRowCount(0);
        for (var field : fields) {
            parameters.addRow(new Object[]{field.name(), field.value(), field.classification(), field.overridden() ? "あり" : ""});
        }
    }

    List<Analysis.Field> fields() {
        return fields;
    }

    static void addDecisions(JComponent menu, Analysis.Field field, CaseWriter writer, Object session) {
        var key = field.key();
        boolean segment = key.kind() == Rules.Kind.SEGMENT;
        menu.add(item(segment ? "ID として扱う" : "動作として扱う",
                () -> writer.setOverride(session, key, segment ? Rules.Decision.ID : Rules.Decision.ACTION)));
        menu.add(item(segment ? "ID として扱わない" : "値として扱う",
                () -> writer.setOverride(session, key, Rules.Decision.LITERAL)));
        if (field.overridden()) menu.add(item("上書きを解除", () -> writer.setOverride(session, key, null)));
    }

    static JMenuItem item(String label, Runnable action) {
        var item = new JMenuItem(label);
        item.addActionListener(event -> action.run());
        return item;
    }

    private void editTransition() {
        if (row == null) return;
        Object value = JOptionPane.showInputDialog(this, "経路", "経路を手で直す", JOptionPane.PLAIN_MESSAGE,
                null, null, row.transition() == null ? "" : row.transition());
        if (value != null) edit(CaseRows.Edit.TRANSITION, value.toString());
    }

    private void edit(CaseRows.Edit field, Object value) {
        if (row != null) writer.editRow(session, row.id(), field, value);
    }

    private static final class MessagePane extends JPanel {
        private static final int EDITOR_LIMIT = 512 * 1024;
        private static final int PAGE_BYTES = 4096;
        private static final HexFormat HEX = HexFormat.of();

        MessagePane() {
            super(new BorderLayout());
        }

        void notice(String text) {
            replace(new JLabel(text, SwingConstants.CENTER));
        }

        void message(byte[] bytes, java.util.function.Supplier<java.awt.Component> editor) {
            if (bytes.length <= EDITOR_LIMIT) {
                replace(editor.get());
                return;
            }
            // Keep rendering bounded on the EDT while still making every saved byte accessible.
            var text = new JTextArea();
            text.setEditable(false);
            text.setFont(new java.awt.Font(java.awt.Font.MONOSPACED, java.awt.Font.PLAIN, 12));
            var panel = new JPanel(new BorderLayout());
            var tools = new JPanel(new FlowLayout(FlowLayout.LEADING));
            int lastPage = (bytes.length - 1) / PAGE_BYTES + 1;
            var page = new JSpinner(new SpinnerNumberModel(1, 1, lastPage, 1));
            var previousPage = new JButton("前のページ");
            var nextPage = new JButton("次のページ");
            tools.add(new JLabel(bytes.length + " バイト・原文（16 進）"));
            tools.add(previousPage);
            tools.add(page);
            tools.add(new JLabel("/ " + lastPage));
            tools.add(nextPage);
            Runnable render = () -> {
                int current = (int) page.getValue();
                int start = (current - 1) * PAGE_BYTES;
                int end = Math.min(start + PAGE_BYTES, bytes.length);
                var buffer = new StringBuilder(PAGE_BYTES * 5);
                for (int index = start; index < end; index += 16) {
                    int lineEnd = Math.min(index + 16, end);
                    buffer.append(HEX.toHexDigits(index)).append("  ");
                    for (int i = index; i < lineEnd; i++) buffer.append(HEX.toHexDigits(bytes[i])).append(' ');
                    buffer.append("   ".repeat(16 - (lineEnd - index))).append("  ");
                    for (int i = index; i < lineEnd; i++) {
                        int value = Byte.toUnsignedInt(bytes[i]);
                        buffer.append(value >= 32 && value < 127 ? (char) value : '.');
                    }
                    buffer.append('\n');
                }
                text.setText(buffer.toString());
                text.setCaretPosition(0);
                previousPage.setEnabled(current > 1);
                nextPage.setEnabled(current < lastPage);
            };
            nextPage.addActionListener(event -> page.setValue(page.getNextValue()));
            previousPage.addActionListener(event -> page.setValue(page.getPreviousValue()));
            page.addChangeListener(event -> render.run());
            render.run();
            panel.add(tools, BorderLayout.NORTH);
            panel.add(new JScrollPane(text), BorderLayout.CENTER);
            replace(panel);
        }

        private void replace(java.awt.Component component) {
            removeAll();
            add(component);
            revalidate();
            repaint();
        }
    }
}
