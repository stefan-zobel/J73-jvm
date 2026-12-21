package org.j73.corpus;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tab-separated tables with a header line, as used throughout {@code testdata/}.
 *
 * <p>In a field, a backslash, a tab and a line break are written {@code \\}, {@code \t} and
 * {@code \n}. Lines are separated by {@code \n}; the file ends with a line break.
 *
 * @param header the column names
 * @param rows the rows, each with a value for every column (missing values are empty)
 */
public record Tsv(List<String> header, List<Map<String, String>> rows) {

    public Tsv {
        header = List.copyOf(header);
        List<Map<String, String>> copy = new ArrayList<>();
        for (Map<String, String> row : rows) {
            Map<String, String> r = new LinkedHashMap<>();
            for (String h : header) {
                r.put(h, row.getOrDefault(h, ""));
            }
            copy.add(r);
        }
        rows = List.copyOf(copy);
    }

    /** Reads a table; fails if a row has a different number of fields than the header. */
    public static Tsv read(Path file) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        if (lines.isEmpty()) {
            throw new IOException(file + ": empty, a header line is required");
        }
        List<String> header = List.of(lines.getFirst().split("\t", -1));
        List<Map<String, String>> rows = new ArrayList<>();
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isEmpty()) {
                continue;
            }
            String[] f = line.split("\t", -1);
            if (f.length != header.size()) {
                throw new IOException(file + ":" + (i + 1) + ": " + f.length + " fields, header has "
                        + header.size());
            }
            Map<String, String> row = new LinkedHashMap<>();
            for (int k = 0; k < f.length; k++) {
                row.put(header.get(k), unescape(f[k]));
            }
            rows.add(row);
        }
        return new Tsv(header, rows);
    }

    /** Writes the table. */
    public void write(Path file) throws IOException {
        StringBuilder sb = new StringBuilder(String.join("\t", header)).append('\n');
        for (Map<String, String> row : rows) {
            List<String> f = new ArrayList<>();
            for (String h : header) {
                f.add(escape(row.get(h)));
            }
            sb.append(String.join("\t", f)).append('\n');
        }
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.writeString(file, sb, StandardCharsets.UTF_8);
    }

    static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\t", "\\t").replace("\r", "").replace("\n", "\\n");
    }

    static String unescape(String s) {
        if (s.indexOf('\\') < 0) {
            return s;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                sb.append(switch (n) {
                    case 't' -> '\t';
                    case 'n' -> '\n';
                    default -> n;
                });
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
