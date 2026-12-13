package targetpruner.export;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

public final class CsvWriter {
    private CsvWriter() {}

    public static void save(Path destination, List<Column> columns, List<ExportSnapshot.Row> rows) throws IOException {
        Path temporary = Files.createTempFile(destination.toAbsolutePath().getParent(), ".targets-", ".tmp");
        try {
            try (var writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                writer.write('\uFEFF');
                record(writer, columns.stream().map(Column::toString).toList());
                for (var row : rows) record(writer, columns.stream().map(row::value).toList());
            }
            try {
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void record(Writer writer, List<String> values) throws IOException {
        writer.write(String.join(",", values.stream().map(value -> quote(value, ',')).toList()));
        writer.write("\r\n");
    }

    static String quote(String value, char separator) {
        if (value.indexOf(separator) < 0 && value.indexOf('"') < 0
                && value.indexOf('\r') < 0 && value.indexOf('\n') < 0) return value;
        return '"' + value.replace("\"", "\"\"") + '"';
    }
}
