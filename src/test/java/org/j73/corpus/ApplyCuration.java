package org.j73.corpus;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.j73.spi.StartSymbol;

/**
 * Applies a curation file to a case table: the reviewed values of some columns, keyed by id.
 *
 * <pre>
 * java -cp target/test-classes;target/classes org.j73.corpus.ApplyCuration doc|expr CURATION.tsv [TESTDATA]
 * </pre>
 *
 * <p>The curation file is a TSV file with the column {@code id} and any of the curated columns
 * of the table: {@code start}, {@code expect}, {@code profile}, {@code flags}, {@code status},
 * {@code note} for {@code doc/cases.tsv}; {@code decls}, {@code value}, {@code type},
 * {@code profile}, {@code status}, {@code note} for {@code expr/expr.tsv}. Every value is
 * validated; nothing is written if any row is invalid.
 */
public final class ApplyCuration {

    private static final Map<String, Set<String>> CURATED = Map.of(
            "doc", Set.of("start", "expect", "profile", "flags", "status", "note"),
            "expr", Set.of("decls", "value", "type", "profile", "status", "note"));

    private static final Set<String> FLAGS = Set.of("open", "fragmentary", "form", "multi", "impl", "1589A");

    private ApplyCuration() {}

    public static void main(String[] args) throws IOException {
        if (args.length < 2 || !CURATED.containsKey(args[0])) {
            System.err.println("usage: ApplyCuration doc|expr CURATION.tsv [TESTDATA]");
            System.exit(2);
        }
        Path testdata = Path.of(args.length > 2 ? args[2] : "testdata").toAbsolutePath().normalize();
        List<String> problems = apply(args[0], Tsv.read(Path.of(args[1])), testdata, true);
        problems.forEach(System.err::println);
        System.exit(problems.isEmpty() ? 0 : 1);
    }

    /**
     * Validates the curation and, if it is valid and {@code write} is set, applies it.
     *
     * @return the problems; empty if the curation was applied
     */
    public static List<String> apply(String kind, Tsv curation, Path testdata, boolean write) throws IOException {
        Path file = testdata.resolve(kind.equals("doc") ? "doc/cases.tsv" : "expr/expr.tsv");
        Tsv table = Tsv.read(file);
        Set<String> columns = CURATED.get(kind);
        List<String> problems = new ArrayList<>();
        for (String h : curation.header()) {
            if (!h.equals("id") && !columns.contains(h)) {
                problems.add("column " + h + " is not curated in " + kind);
            }
        }
        Map<String, Map<String, String>> byId = new HashMap<>();
        for (Map<String, String> r : curation.rows()) {
            if (byId.put(r.get("id"), r) != null) {
                problems.add(r.get("id") + ": listed twice");
            }
        }
        Set<String> docIds = new java.util.HashSet<>();
        for (Map<String, String> r : Tsv.read(testdata.resolve("doc/cases.tsv")).rows()) {
            docIds.add(r.get("id"));
        }
        Set<String> profiles = new java.util.HashSet<>();
        try (var files = java.nio.file.Files.list(testdata.resolve("profiles"))) {
            files.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".properties"))
                    .forEach(n -> profiles.add(n.substring(0, n.length() - ".properties".length())));
        }
        List<Map<String, String>> rows = new ArrayList<>();
        Set<String> seen = new java.util.HashSet<>();
        for (Map<String, String> row : table.rows()) {
            Map<String, String> c = byId.get(row.get("id"));
            if (c == null) {
                rows.add(row);
                continue;
            }
            seen.add(row.get("id"));
            Map<String, String> updated = new LinkedHashMap<>(row);
            for (String col : curation.header()) {
                if (!col.equals("id") && columns.contains(col)) {
                    updated.put(col, c.get(col).strip());
                }
            }
            problems.addAll(validate(kind, updated, docIds, profiles));
            rows.add(updated);
        }
        for (String id : byId.keySet()) {
            if (!seen.contains(id)) {
                problems.add(id + ": not in " + file.getFileName());
            }
        }
        if (problems.isEmpty() && write) {
            new Tsv(table.header(), rows).write(file);
        }
        return problems;
    }

    private static List<String> validate(String kind, Map<String, String> r, Set<String> docIds, Set<String> profiles) {
        List<String> p = new ArrayList<>();
        String id = r.get("id");
        String status = r.get("status");
        if (!Set.of("draft", "reviewed", "disabled").contains(status)) {
            p.add(id + ": status " + status);
        }
        if (!profiles.contains(r.get("profile"))) {
            p.add(id + ": profile " + r.get("profile"));
        }
        if (r.get("note").contains("\t") || r.get("note").contains("\n")) {
            p.add(id + ": note contains a tab or line break");
        }
        if (kind.equals("doc")) {
            String start = r.get("start");
            boolean guess = start.endsWith("?") || r.get("expect").endsWith("?");
            if (status.equals("reviewed") && guess) {
                p.add(id + ": reviewed, but start or expect still ends with ?");
            }
            String s = start.replace("?", "");
            if (!s.equals("none")) {
                try {
                    StartSymbol.valueOf(s);
                } catch (IllegalArgumentException e) {
                    p.add(id + ": start " + start);
                }
            }
            if (!Set.of("accept", "reject", "none").contains(r.get("expect").replace("?", ""))) {
                p.add(id + ": expect " + r.get("expect"));
            }
            if (s.equals("none") != r.get("expect").replace("?", "").equals("none")) {
                p.add(id + ": start none and expect none go together");
            }
            for (String f : r.get("flags").split(",")) {
                if (!f.isBlank() && !FLAGS.contains(f.strip())) {
                    p.add(id + ": flag " + f);
                }
            }
        } else {
            if (!r.get("decls").isEmpty() && !docIds.contains(r.get("decls"))) {
                p.add(id + ": decls " + r.get("decls") + " is not a doc case");
            }
            if (status.equals("reviewed") && r.get("value").isEmpty()) {
                p.add(id + ": reviewed without a value");
            }
        }
        return p;
    }
}
