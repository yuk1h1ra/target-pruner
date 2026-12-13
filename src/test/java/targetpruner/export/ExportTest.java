package targetpruner.export;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import targetpruner.model.ExchangeRow;

import java.awt.datatransfer.DataFlavor;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ExportTest {
    @TempDir Path directory;

    @Test void choosesRepresentativesAtTheirOwnTreePositionsAndRenumbersEachSelection() {
        var rows = List.of(
                row(1, 1, "TOP > A", "group", true, "BOTH", false),
                row(2, 1, "TOP > B", "", false, "BOTH", false),
                row(3, 2, "TOP > B", "group", true, "BROWSER", true),
                row(4, 3, "TOP > B", "second", true, "BURP", false),
                row(5, 2, "TOP > A", "second", false, "BURP", true),
                row(6, 0, "TOP > B", "", true, "BURP", false),
                row(7, 0, "TOP > B > Child", "", true, "BURP", false),
                row(8, 0, null, "", true, "BURP", false));
        var snapshot = ExportSnapshot.create(rows, Map.of(List.of("TOP"), List.of("B", "A")), ZoneOffset.UTC, id -> null);

        assertEquals(List.of("6", "4", "7", "1", "8"), captureNumbers(snapshot.burp()));
        assertEquals(List.of("6", "3", "4", "7", "8"), captureNumbers(snapshot.all()));
        assertEquals(List.of("1", "2", "3", "4", "5"),
                snapshot.all().stream().map(row -> row.value(Column.NUMBER)).toList());
        assertEquals("2", snapshot.burp().get(3).value(Column.GROUP_COUNT));
    }

    @Test void preservesRawParametersAndUsesTheSavedService() {
        var row = exchange(1, 1, "BOTH", "GET", "http://previous.test/a%2fb?q=%E5%95%86+%2B&page=002&flag&empty=&k=a=b&&",
                "TOP > Search", "ESTIMATED", "設定したパス ID の備考", "", true, false);
        var values = values(row, "GET /placeholder HTTP/1.1\r\nCookie: sid=001\r\nX-Key: =secret\r\n\r\n");
        assertEquals("https://[::1]:8443/a%2fb?q={文字列}&page={数値}&flag&empty={文字列}&k={文字列}&&",
                values.value(Column.URL));
        assertEquals("q=%E5%95%86+%2B&page=002&flag&empty=&k=a=b&&", values.value(Column.PARAMETERS));
        assertEquals("TOP > Search", values.value(Column.ROUTE));
        assertEquals("設定したパス ID の備考／遷移要確認", values.value(Column.NOTE));
        assertEquals("Cookie: sid=001\nX-Key: =secret", values.value(Column.HEADERS));
        assertEquals("sid=001", values.value(Column.COOKIE));
        assertEquals("両方", values.value(Column.SOURCE));
        assertEquals("1970-01-01 00:00:00", values.value(Column.TIME));
    }

    @Test void usesOnlyTheBodyForUpdatesAndSummarizesUploadsInBytes() {
        var row = exchange(1, 1, "BURP", "POST", "/submit?token=in-query", "TOP", "CONFIRMED", "", "", true, false);
        assertEquals("", values(row, "POST /submit HTTP/1.1\r\n\r\n").value(Column.PARAMETERS));
        String form = "name=%E5%95%86%E5%93%81+%2B&password=001";
        assertEquals(form, values(row, "POST /submit HTTP/1.1\r\nContent-Type: application/x-www-form-urlencoded\r\n\r\n"
                + form).value(Column.PARAMETERS));
        String json = "{\n  \"token\": \"plain\"\n}";
        assertEquals(json, values(row, "POST /submit HTTP/1.1\r\nContent-Type: application/json\r\n\r\n"
                + json).value(Column.PARAMETERS));
        String multipart = """
                POST /submit HTTP/1.1
                Content-Type: multipart/form-data; boundary="abc"

                --abc
                Content-Disposition: form-data; name="label"

                %E5%95%86+%2B
                --abc
                Content-Disposition: form-data; name="upload"; filename="name.pdf"
                Content-Type: application/pdf

                商
                --abc
                Content-Disposition: form-data; name="upload"; filename=""

                empty
                --abc--
                """.replace("\n", "\r\n");
        assertEquals("label=%E5%95%86+%2B&upload={file: name.pdf, application/pdf, 3 bytes}"
                + "&upload={file: （名前なし）, application/octet-stream, 5 bytes}", values(row, multipart).value(Column.PARAMETERS));
        var raw = "POST /submit HTTP/1.1\r\n\r\n\0".getBytes(StandardCharsets.UTF_8);
        raw[raw.length - 1] = (byte) 0xff;
        assertEquals("{binary: 1 bytes}", ExportSnapshot.create(List.of(row), Map.of(), ZoneOffset.UTC, id -> raw)
                .burp().get(0).value(Column.PARAMETERS));
    }

    @Test void freezesValuesAndWritesBomCrlfAndRfc4180WithoutChangingValues() throws Exception {
        var row = exchange(9, 1, "BURP", "POST", "/submit", "TOP", "ESTIMATED", "", "", true, false);
        String body = "=one,\"two\"\nline\rnext";
        var snapshot = values(row, "POST / HTTP/1.1\r\n\r\n" + body);
        var file = directory.resolve("targets.csv");
        Files.writeString(file, "old");
        CsvWriter.save(file, List.of(Column.NUMBER, Column.PARAMETERS, Column.NOTE), List.of(snapshot));
        var expected = "\uFEFFNo.,パラメーター,備考欄\r\n1,\"=one,\"\"two\"\"\nline\rnext\",遷移要確認\r\n";
        assertArrayEquals(expected.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(file));
    }

    @Test void copiesTextAndEscapedHtmlWithCellBreaksAndTruncatesOnlyOnCopy() throws Exception {
        String longValue = "a".repeat(32_759) + "\uD83D\uDE00" + "b".repeat(20);
        var columns = List.of(Column.METHOD, Column.URL, Column.PARAMETERS, Column.ROUTE, Column.NOTE);
        var rows = List.of(new ExportSnapshot.Row(8, List.of("0007", "12345678901234567890",
                "=1<2&\"x\"\r\nnext\tend", "TOP", longValue)));
        var contents = ExcelClipboard.create(columns, rows);
        assertEquals(List.of(8), contents.shortened());
        assertTrue(contents.isDataFlavorSupported(DataFlavor.fragmentHtmlFlavor));
        assertTrue(contents.html().contains("mso-number-format:'\\@'"));
        assertTrue(contents.html().contains(">0007</td>"));
        assertTrue(contents.html().contains(">12345678901234567890</td>"));
        assertTrue(contents.html().contains("=1&lt;2&amp;&quot;x&quot;<br style=\"mso-data-placement:same-cell\">next&#9;end"));
        assertTrue(contents.text().contains("\"=1<2&\"\"x\"\"\r\nnext\tend\""));
        assertEquals("a".repeat(32_759) + "…（以下省略）", contents.text().substring(contents.text().lastIndexOf('\t') + 1));
        var file = directory.resolve("long.csv");
        CsvWriter.save(file, columns, rows);
        assertTrue(Files.readString(file).contains(longValue));
        assertFalse(Files.readString(file).contains("以下省略"));
    }

    @Test void roundTripsColumnOrderAndVisibility() {
        var choices = new ArrayList<>(Column.choices(""));
        assertEquals(6, choices.stream().filter(Column.Choice::enabled).count());
        choices.remove(new Column.Choice(Column.COOKIE, false));
        choices.add(0, new Column.Choice(Column.COOKIE, true));
        choices.set(1, new Column.Choice(Column.NUMBER, false));
        assertEquals(choices, Column.choices(Column.save(choices)));
    }

    private static List<String> captureNumbers(List<ExportSnapshot.Row> rows) {
        return rows.stream().map(row -> row.value(Column.CAPTURE_NUMBER)).toList();
    }

    private static ExportSnapshot.Row values(ExchangeRow row, String request) {
        byte[] raw = request.getBytes(StandardCharsets.UTF_8);
        var snapshot = ExportSnapshot.create(List.of(row), Map.of(), ZoneOffset.UTC, id -> raw);
        java.util.Arrays.fill(raw, (byte) 0);
        return snapshot.burp().get(0);
    }

    private static ExchangeRow row(long number, long rank, String transition, String key, boolean chosen,
                                   String source, boolean preferred) {
        return exchange(number, rank, source, "GET", "/", transition, "CONFIRMED", "", key, chosen, preferred);
    }

    private static ExchangeRow exchange(long number, long rank, String source, String method, String url,
            String transition, String confidence, String note, String key, boolean chosen, boolean preferred) {
        return new ExchangeRow("id-" + number, number, rank, source, true, "::1", 8443, true, method, url,
                0, 200, null, null, chosen, note, key, null, false, confidence, "reason", transition,
                false, false, false, preferred, false);
    }
}
