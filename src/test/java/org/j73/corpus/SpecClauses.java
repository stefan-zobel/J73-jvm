package org.j73.corpus;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The checklist of MIL-STD-1589C: {@code testdata/spec/clauses.tsv}, one row per syntax
 * production and per paragraph of semantics, per sentence of constraints, and per note.
 *
 * <p>The table is derived data: it is regenerated completely. Tests that cover a clause refer to
 * it by its id, which is {@code <section>/<kind><n>} (for example {@code 4.2/C3}, the third
 * constraint sentence of section 4.2). Ids are stable as long as the transcription of the section
 * does not change.
 *
 * <p>Columns: {@code id}, {@code section}, {@code title}, {@code kind} ({@code syntax},
 * {@code semantics}, {@code constraint}, {@code note}, {@code type-equivalence},
 * {@code implicit-conversion}, {@code explicit-conversion}), {@code source}, {@code page},
 * {@code pdf}, {@code text}.
 */
public final class SpecClauses {

    public static final List<String> HEADER =
            List.of("id", "section", "title", "kind", "source", "page", "pdf", "text");

    private static final Pattern HEADING = Pattern.compile("^#{2,6}\\s+(\\d+(?:\\.\\d+)*)\\s+(.*?)\\s*$");
    private static final Pattern LABEL = Pattern.compile("^\\*\\*([A-Za-z ]+):?\\*\\*\\s*(.*)$");
    private static final Pattern PAGE = Pattern.compile("<!--\\s*page\\s+([^/]+?)\\s*/\\s*PDF\\s+(\\d+)");
    private static final Pattern PRODUCTION = Pattern.compile("^(<[a-z0-9-]+(?:\\s*\\n?\\s*[a-z0-9-]+)*>)\\s*::=");
    private static final Pattern SENTENCE = Pattern.compile("(?<=[.;])\\s+(?=[A-Z<`(])");

    private SpecClauses() {}

    /** Extracts the checklist from the standard's section files (not the front matter or appendix). */
    public static Tsv extract(Path docs) throws IOException {
        List<Map<String, String>> rows = new ArrayList<>();
        for (MarkdownDoc doc : Docs.read(docs, Docs.Source.STANDARD)) {
            String name = doc.path().substring(doc.path().lastIndexOf('/') + 1);
            if (!name.matches("^0[1-9].*")) {
                continue;
            }
            new Scanner(doc, rows).run();
        }
        return new Tsv(HEADER, rows);
    }

    private static final class Scanner {
        private final MarkdownDoc doc;
        private final List<Map<String, String>> rows;
        private String section = "";
        private String title = "";
        private String kind = null;
        private String page = "?";
        private int pdf;
        private final Map<String, Integer> counters = new LinkedHashMap<>();
        private final StringBuilder para = new StringBuilder();
        private int paraLine;
        private String paraPage;
        private int paraPdf;

        Scanner(MarkdownDoc doc, List<Map<String, String>> rows) {
            this.doc = doc;
            this.rows = rows;
        }

        void run() {
            List<String> lines = doc.lines();
            boolean fence = false;
            StringBuilder bnf = new StringBuilder();
            int bnfLine = 0;
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                Matcher pm = PAGE.matcher(line);
                if (pm.find()) {
                    page = pm.group(1).strip();
                    pdf = Integer.parseInt(pm.group(2));
                    continue;
                }
                if (line.strip().startsWith("```")) {
                    if (!fence) {
                        flush();
                        fence = true;
                        bnf.setLength(0);
                        bnfLine = i + 2;
                    } else {
                        fence = false;
                        if ("syntax".equals(kind)) {
                            productions(bnf.toString(), bnfLine);
                        }
                    }
                    continue;
                }
                if (fence) {
                    bnf.append(line).append('\n');
                    continue;
                }
                if (line.startsWith("## Transcriber notes")) {
                    flush();
                    return;
                }
                Matcher hm = HEADING.matcher(line);
                if (hm.matches()) {
                    flush();
                    section = hm.group(1);
                    title = hm.group(2);
                    kind = null;
                    continue;
                } else if (line.startsWith("#")) {
                    flush();
                    kind = null;
                    continue;
                }
                Matcher lm = LABEL.matcher(line);
                if (lm.matches()) {
                    flush();
                    kind = kindOf(lm.group(1));
                    if (!lm.group(2).isBlank()) {
                        start(i + 1);
                        para.append(lm.group(2)).append(' ');
                    }
                    continue;
                }
                if (line.isBlank() || line.strip().equals("---")) {
                    flush();
                    continue;
                }
                if (kind != null && !kind.equals("syntax")) {
                    if (para.isEmpty()) {
                        start(i + 1);
                    }
                    para.append(line.strip()).append(' ');
                }
            }
            flush();
        }

        private void start(int line) {
            paraLine = line;
            paraPage = page;
            paraPdf = pdf;
        }

        private void flush() {
            if (para.isEmpty() || kind == null) {
                para.setLength(0);
                return;
            }
            String text = para.toString().strip();
            para.setLength(0);
            if (kind.equals("constraint")) {
                for (String s : SENTENCE.split(text)) {
                    add("constraint", s, paraLine, paraPage, paraPdf);
                }
            } else {
                add(kind, text, paraLine, paraPage, paraPdf);
            }
        }

        private void productions(String bnf, int firstLine) {
            String[] lines = bnf.split("\n", -1);
            for (int k = 0; k < lines.length; k++) {
                String l = lines[k];
                if (l.startsWith("<")) {
                    String head = l.contains("::=") ? l : l + " " + (k + 1 < lines.length ? lines[k + 1].strip() : "");
                    Matcher m = PRODUCTION.matcher(head.replaceAll("\\s+", " "));
                    if (m.find()) {
                        add("syntax", m.group(1).replaceAll("\\s+", ""), firstLine + k, page, pdf);
                    }
                }
            }
        }

        private void add(String kind, String text, int line, String page, int pdf) {
            String letter = switch (kind) {
                case "syntax" -> "P";
                case "semantics" -> "S";
                case "constraint" -> "C";
                case "note" -> "N";
                case "type-equivalence" -> "E";
                case "implicit-conversion" -> "I";
                case "explicit-conversion" -> "X";
                default -> "O";
            };
            String key = section + "/" + letter;
            int n = counters.merge(key, 1, Integer::sum);
            Map<String, String> row = new LinkedHashMap<>();
            row.put("id", key + n);
            row.put("section", section);
            row.put("title", title);
            row.put("kind", kind);
            row.put("source", doc.path() + ":" + line);
            row.put("page", page);
            row.put("pdf", Integer.toString(pdf));
            row.put("text", text.length() > 400 ? text.substring(0, 397) + "..." : text);
            rows.add(row);
        }

        private static String kindOf(String label) {
            return switch (label.strip().toLowerCase()) {
                case "syntax" -> "syntax";
                case "semantics" -> "semantics";
                case "constraint", "constraints" -> "constraint";
                case "note", "notes", "examples" -> "note";
                case "type equivalence" -> "type-equivalence";
                case "implicit conversions" -> "implicit-conversion";
                case "explicit conversions" -> "explicit-conversion";
                default -> "note";
            };
        }
    }
}
