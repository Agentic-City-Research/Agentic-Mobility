package org.matsim.agentic;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class JsonlTestSupport {
    private JsonlTestSupport() { }

    static List<String> readLines(Path file) throws IOException {
        try (var reader = JsonlIO.newReader(file)) { return reader.lines().toList(); }
    }

    static List<Map<String, String>> readCsvMaps(Path file) throws IOException {
        var lines = readLines(file);
        if (lines.isEmpty()) return List.of();
        var headers = parseCsvLine(lines.getFirst());
        var rows = new ArrayList<Map<String, String>>(lines.size() - 1);
        for (int i = 1; i < lines.size(); i++) {
            var values = parseCsvLine(lines.get(i));
            if (values.size() != headers.size()) {
                throw new IllegalStateException("CSV column count mismatch on line " + (i + 1)
                        + ": expected " + headers.size() + ", got " + values.size());
            }
            var row = new LinkedHashMap<String, String>(headers.size());
            for (int c = 0; c < headers.size(); c++) row.put(headers.get(c), values.get(c));
            rows.add(row);
        }
        return rows;
    }

    static List<String> parseCsvLine(String line) {
        var cells = new ArrayList<String>();
        var sb = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        sb.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    sb.append(ch);
                }
            } else {
                if (ch == ',') {
                    cells.add(sb.toString());
                    sb.setLength(0);
                } else if (ch == '"' && sb.isEmpty()) {
                    inQuotes = true;
                } else {
                    sb.append(ch);
                }
            }
        }
        cells.add(sb.toString());
        return cells;
    }
}
