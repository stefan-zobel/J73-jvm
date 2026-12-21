package org.j73.corpus;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.j73.corpus.MarkdownDoc.Block;
import org.j73.corpus.MarkdownDoc.Element;
import org.j73.corpus.MarkdownDoc.Table;

/**
 * The formula/result cases made of the result tables of the documents:
 * {@code testdata/expr/expr.tsv}.
 *
 * <p>A result table is a table whose header is one of {@link #HEADERS}, such as
 * {@code | Formula | Result |} or {@code | Function Call | Function Value |}. Each row becomes a
 * case; its declarations are the {@code jovial} block that precedes the table in the same section
 * (a doc case, see {@link DocExamples}).
 *
 * <p>Columns: {@code id}, {@code source}, {@code page}, {@code pdf}, {@code section},
 * {@code decls} (the id of the doc case with the declarations, or empty), {@code formula},
 * {@code value} (the expected value; alternatives separated by {@code |}; empty if the result text
 * could not be parsed), {@code type} (the expected type in J73 notation, or empty if the document
 * does not state it), {@code raw} (the result text as printed), {@code profile}, {@code status},
 * {@code hash} and {@code note}. As with doc cases, curated columns ({@code decls}, {@code value},
 * {@code type}, {@code profile}, {@code status}, {@code note}) are never changed by a later
 * extraction.
 */
public final class ResultTables {

    public static final List<String> HEADER = List.of("id", "source", "page", "pdf", "section",
            "decls", "formula", "value", "type", "raw", "profile", "status", "hash", "note");

    /** The header pairs of result tables, lower case. */
    static final Set<List<String>> HEADERS = Set.of(
            List.of("formula", "result"),
            List.of("bit formula", "result"),
            List.of("function call", "function value"),
            List.of("value of formula", "value of sgn function"),
            List.of("data type", "bitsize"));

    private static final Pattern VALUE_TYPE =
            Pattern.compile("(?i)^value\\s+(.+?),\\s*type\\s+([A-Z](?:\\s*\\d+(?:\\s*,\\s*\\d+)?)?)\\b.*$");
    private static final Pattern SIMPLE = Pattern.compile(
            "^([+-]?(\\d+(\\.\\d*)?|\\.\\d+)([Ee][+-]?\\d+)?|\\d+B'[0-9A-Va-v]*'|V\\([A-Z0-9$']+\\)|'([^']|'')*'|NULL|TRUE|FALSE)$");
    private static final Pattern ALTERNATIVES = Pattern.compile(
            "^(\\S+)\\s+or\\s+(\\S+?),?\\s+depending on (the )?implementation\\.?$", Pattern.CASE_INSENSITIVE);

    private ResultTables() {}

    /** The result of an extraction. */
    public record Result(Tsv table, int added, List<String> problems) {}

    /**
     * Extracts the cases.
     *
     * @param docCases the doc cases ({@code doc/cases.tsv}), to find the ids of declaration blocks
     */
    public static Result extract(Path docs, Path testdata, Tsv docCases, boolean write) throws IOException {
        Path file = testdata.resolve("expr/expr.tsv");
        List<Map<String, String>> old = Files.exists(file) ? Tsv.read(file).rows() : List.of();
        Map<String, Map<String, String>> byHash = new HashMap<>();
        int max = 0;
        for (Map<String, String> row : old) {
            byHash.put(row.get("hash"), row);
            max = Math.max(max, Integer.parseInt(row.get("id").substring("expr-".length())));
        }
        Map<String, String> docIdBySource = new HashMap<>();
        for (Map<String, String> row : docCases.rows()) {
            docIdBySource.put(row.get("source"), row.get("id"));
        }

        List<Map<String, String>> rows = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        List<String> problems = new ArrayList<>();
        int added = 0;
        // The exercises of the workbook are curated separately (workbook/exercises.tsv).
        for (Docs.Source source : List.of(Docs.Source.MANUAL, Docs.Source.STANDARD)) {
            for (MarkdownDoc doc : Docs.read(docs, source)) {
                Block lastBlock = null;
                String lastHeading = null;
                for (Element e : doc.elements()) {
                    if (!e.origin().heading().equals(lastHeading)) {
                        lastHeading = e.origin().heading();
                        lastBlock = null;
                    }
                    if (e instanceof Block b && b.lang().equals("jovial")) {
                        lastBlock = b;
                    } else if (e instanceof Table t && isResultTable(t)) {
                        String decls = lastBlock == null ? ""
                                : docIdBySource.getOrDefault(doc.path() + ":" + lastBlock.origin().line(), "");
                        String context = t.before() + (lastBlock == null ? "" : "\n" + lastBlock.before());
                        String profile = source == Docs.Source.MANUAL || context.contains("BITSINWORD is 16")
                                ? Docs.Source.MANUAL.profile : source.profile;
                        int k = 0;
                        for (List<String> cells : t.rows()) {
                            k++;
                            if (cells.size() < 2) {
                                problems.add(doc.path() + ":" + t.origin().line() + ": row " + k + " has < 2 cells");
                                continue;
                            }
                            String formula = unquote(cells.get(0));
                            String raw = cells.get(1);
                            String hash = Docs.hash(doc.path() + "\n" + t.origin().heading() + "\n" + formula + "\n" + raw);
                            if (!seen.add(hash)) {
                                hash = Docs.hash(hash + "#" + t.origin().line() + "#" + k);
                                seen.add(hash);
                            }
                            Map<String, String> row = new LinkedHashMap<>();
                            Map<String, String> prev = byHash.remove(hash);
                            if (prev != null) {
                                row.putAll(prev);
                            } else {
                                row.put("id", String.format("expr-%04d", ++max));
                                row.put("decls", decls);
                                row.put("formula", formula);
                                parseResult(raw, row);
                                row.put("raw", raw);
                                row.put("profile", profile);
                                boolean rule = t.header().getFirst().equalsIgnoreCase("Data Type")
                                        || t.header().getFirst().equalsIgnoreCase("Value of Formula");
                                row.put("status", rule ? "disabled" : "draft");
                                row.put("hash", hash);
                                row.put("note", rule ? "general rule, not an example"
                                        : row.get("value").isEmpty() ? "result text not parsed" : "");
                                added++;
                            }
                            row.put("source", doc.path() + ":" + t.origin().line());
                            row.put("page", t.origin().page());
                            row.put("pdf", Integer.toString(t.origin().pdf()));
                            row.put("section", t.origin().heading());
                            rows.add(row);
                        }
                    }
                }
            }
        }
        for (Map<String, String> orphan : byHash.values()) {
            Map<String, String> row = new LinkedHashMap<>(orphan);
            row.put("status", "orphaned");
            rows.add(row);
            problems.add(orphan.get("id") + ": its table row is no longer in " + orphan.get("source"));
        }
        Tsv table = new Tsv(HEADER, rows);
        if (write) {
            table.write(file);
        }
        return new Result(table, added, problems);
    }

    static boolean isResultTable(Table t) {
        return t.header().size() == 2 && HEADERS.contains(
                t.header().stream().map(h -> h.replace("`", "").strip().toLowerCase()).toList());
    }

    private static String unquote(String cell) {
        String c = cell.strip();
        if (c.length() >= 2 && c.startsWith("`") && c.endsWith("`")) {
            c = c.substring(1, c.length() - 1);
        }
        return c;
    }

    /** Sets {@code value} and {@code type} from the printed result, where the form is known. */
    static void parseResult(String raw, Map<String, String> row) {
        String r = unquote(raw).strip();
        Matcher vt = VALUE_TYPE.matcher(r);
        Matcher alt = ALTERNATIVES.matcher(r);
        if (vt.matches() && SIMPLE.matcher(vt.group(1).strip()).matches()) {
            row.put("value", vt.group(1).strip());
            row.put("type", vt.group(2).strip());
        } else if (SIMPLE.matcher(r).matches()) {
            row.put("value", r);
            row.put("type", "");
        } else if (alt.matches() && SIMPLE.matcher(alt.group(1)).matches()
                && SIMPLE.matcher(alt.group(2)).matches()) {
            row.put("value", alt.group(1) + "|" + alt.group(2));
            row.put("type", "");
        } else {
            Matcher v = PROSE_VALUE.matcher(r);
            String value = "";
            while (v.find()) {
                value = v.group(1).replaceAll("\\.$", ""); // the last value stated is the result
            }
            row.put("value", SIMPLE.matcher(value).matches() ? value : "");
            row.put("type", row.get("value").isEmpty() ? "" : proseType(r));
        }
    }

    private static final Pattern PROSE_VALUE = Pattern.compile(
            "(?i)\\bvalue(?: of the (?:result|formula))? (?:is )?"
            + "([+-]?(?:\\d*\\.\\d+|\\d+)(?:\\.\\d*)?|\\d+B'[0-9A-V]*'|TRUE|FALSE)(?=[.,\\s]|$)");
    private static final Pattern TYPE_IS = Pattern.compile("(?i)\\bthe type is ([A-Z](?: \\d+(?:,\\d+)?)?)\\b");
    private static final Pattern FLOAT_PRECISION = Pattern.compile(
            "(?i)floating (?:point )?type\\b.*?\\bprecision (?:of the result is |is )?(\\d+|FLOATPRECISION)\\b");
    private static final Pattern FIXED_SCALE = Pattern.compile(
            "(?i)fixed point (?:type|formula)\\b.*?\\bscale (?:of )?(-?\\d+),? (?:and )?(?:a )?fraction (?:of )?(-?\\d+)");
    private static final Pattern BIT_SIZE = Pattern.compile(
            "(?i)\\b(one|two|three|four|five|six|seven|eight|nine|ten|\\d+)[ -]bits? (?:long|string)");
    private static final List<String> NUMBERS =
            List.of("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten");

    /** The type stated in a prose result, in J73 notation; empty if none is stated. */
    static String proseType(String r) {
        Matcher m = TYPE_IS.matcher(r);
        if (m.find()) {
            return m.group(1);
        }
        m = FLOAT_PRECISION.matcher(r);
        if (m.find()) {
            return "F " + m.group(1);
        }
        m = FIXED_SCALE.matcher(r);
        if (m.find()) {
            return "A " + m.group(1) + "," + m.group(2);
        }
        m = BIT_SIZE.matcher(r);
        String bits = null;
        while (m.find()) {
            String n = m.group(1).toLowerCase();
            bits = n.matches("\\d+") ? n : Integer.toString(NUMBERS.indexOf(n) + 1);
        }
        return bits == null ? "" : "B " + bits;
    }
}
