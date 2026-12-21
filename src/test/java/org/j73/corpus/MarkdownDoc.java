package org.j73.corpus;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A transcribed document page by page: its fenced blocks, tables and labelled paragraphs, each
 * with the page marker and heading in force where it starts.
 *
 * <p>The transcriptions mark every printed page with {@code <!-- page N / PDF M -->}, and pages
 * without a printed number with {@code <!-- PDF M -->}.
 *
 * @param path the file, relative to the documents folder, with forward slashes
 * @param lines the lines of the file
 * @param elements the fenced blocks and tables, in order
 */
public record MarkdownDoc(String path, List<String> lines, List<Element> elements) {

    private static final Pattern PAGE = Pattern.compile("<!--\\s*(?:page\\s+([^/]+?)\\s*/\\s*)?PDF\\s+(\\d+)");
    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.*?)\\s*$");
    private static final Pattern FENCE = Pattern.compile("^(\\s*(?:(?:\\d+\\.|[-*])\\s+)?)```+\\s*([A-Za-z0-9_-]*)\\s*$");

    /** Where an element starts. */
    public record Origin(String path, int line, String page, int pdf, String heading) {
        @Override
        public String toString() {
            return path + ":" + line + " (page " + page + " / PDF " + pdf + ")";
        }
    }

    /** A fenced block or a table. */
    public sealed interface Element permits Block, Table {
        Origin origin();
    }

    /**
     * A fenced code block.
     *
     * @param lang the info string, such as {@code jovial}, {@code bnf}, {@code text}
     * @param text the content, ending with a line break
     * @param before the prose between the previous block, table or heading and this block
     */
    public record Block(Origin origin, String lang, String text, String before) implements Element {}

    /**
     * A Markdown table.
     *
     * @param header the cells of the header row
     * @param rows the cells of the body rows
     * @param before the prose between the previous block, table or heading and this table
     */
    public record Table(Origin origin, List<String> header, List<List<String>> rows, String before)
            implements Element {}

    /** Reads a document; {@code path} is used in origins. */
    public static MarkdownDoc read(Path file, String path) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        List<Element> elements = new ArrayList<>();
        String page = "?";
        int pdf = 0;
        String heading = "";
        StringBuilder prose = new StringBuilder();
        int i = 0;
        while (i < lines.size()) {
            String line = lines.get(i);
            Matcher pm = PAGE.matcher(line);
            if (pm.find()) {
                page = pm.group(1) == null ? "?" : pm.group(1).strip();
                pdf = Integer.parseInt(pm.group(2));
            }
            Matcher hm = HEADING.matcher(line);
            Matcher fm = FENCE.matcher(line);
            if (hm.matches()) {
                heading = hm.group(2);
                prose.setLength(0);
                i++;
            } else if (fm.matches()) {
                String lang = fm.group(2);
                // a fence that opens a list item ("1. ```jovial"): its lines are indented by the
                // width of the list marker, which is not part of the text
                int listIndent = fm.group(1).isBlank() ? 0 : fm.group(1).length();
                int start = i;
                Origin origin = new Origin(path, start + 1, page, pdf, heading);
                StringBuilder text = new StringBuilder();
                i++;
                while (i < lines.size() && !lines.get(i).strip().startsWith("```")) {
                    // a page marker inside a block is not part of its text, but starts a page
                    Matcher inner = PAGE.matcher(lines.get(i));
                    if (inner.find()) {
                        page = inner.group(1) == null ? "?" : inner.group(1).strip();
                        pdf = Integer.parseInt(inner.group(2));
                    } else {
                        String l = lines.get(i);
                        int cut = 0;
                        while (cut < listIndent && cut < l.length() && l.charAt(cut) == ' ') {
                            cut++;
                        }
                        text.append(l.substring(cut)).append('\n');
                    }
                    i++;
                }
                i++; // closing fence
                elements.add(new Block(origin, lang, text.toString(), prose.toString().strip()));
                prose.setLength(0);
            } else if (line.startsWith("|") && i + 1 < lines.size()
                    && lines.get(i + 1).matches("^\\|[\\s:|-]+\\|?\\s*$")) {
                int start = i;
                List<String> header = cells(line);
                List<List<String>> rows = new ArrayList<>();
                i += 2;
                while (i < lines.size() && lines.get(i).startsWith("|")) {
                    rows.add(cells(lines.get(i)));
                    i++;
                }
                elements.add(new Table(new Origin(path, start + 1, page, pdf, heading), header, rows,
                        prose.toString().strip()));
                prose.setLength(0);
            } else {
                if (!line.startsWith("<!--")) {
                    prose.append(line).append('\n');
                }
                i++;
            }
        }
        return new MarkdownDoc(path, List.copyOf(lines), List.copyOf(elements));
    }

    /** The cells of a table row, without the outer bars; {@code \|} is a literal bar. */
    static List<String> cells(String row) {
        String r = row.strip();
        if (r.startsWith("|")) {
            r = r.substring(1);
        }
        if (r.endsWith("|") && !r.endsWith("\\|")) {
            r = r.substring(0, r.length() - 1);
        }
        List<String> cells = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (int k = 0; k < r.length(); k++) {
            char c = r.charAt(k);
            if (c == '\\' && k + 1 < r.length() && r.charAt(k + 1) == '|') {
                cur.append('|');
                k++;
            } else if (c == '|') {
                cells.add(cur.toString().strip());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        cells.add(cur.toString().strip());
        return cells;
    }

    /** The blocks with the given info string. */
    public List<Block> blocks(String lang) {
        return elements.stream().filter(e -> e instanceof Block b && b.lang().equals(lang))
                .map(e -> (Block) e).toList();
    }

    /** The tables. */
    public List<Table> tables() {
        return elements.stream().filter(e -> e instanceof Table).map(e -> (Table) e).toList();
    }
}
