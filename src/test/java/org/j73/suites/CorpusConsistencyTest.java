package org.j73.suites;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.j73.corpus.CrossReference;
import org.j73.corpus.DocExamples;
import org.j73.corpus.Docs;
import org.j73.corpus.Extract;
import org.j73.corpus.ResultTables;
import org.j73.corpus.SpecClauses;
import org.j73.corpus.Tsv;
import org.j73.spi.Profile;
import org.j73.spi.StartSymbol;
import org.j73.testing.Cases;
import org.j73.testing.TestData;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

/**
 * Checks the test corpus itself; runs without any engine. Writes {@code target/corpus-report.txt}.
 */
class CorpusConsistencyTest {

    private static final Map<String, String> REPORT = new TreeMap<>();

    private static final Set<String> STARTS = Arrays.stream(StartSymbol.values()).map(Enum::name)
            .collect(Collectors.toCollection(HashSet::new));

    static {
        STARTS.add("none");
    }

    @AfterAll
    static void writeReport() throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add("J73 test corpus: " + TestData.root());
        REPORT.forEach((k, v) -> lines.add(k + ": " + v));
        Files.write(TestData.reports().resolve("corpus-report.txt"), lines, StandardCharsets.UTF_8);
    }

    @Test
    void profilesAreComplete() throws IOException {
        List<String> names = TestData.profileNames();
        assertTrue(names.containsAll(List.of("j73-32", "j73-64", "mil1750a", "pm16")), "profiles: " + names);
        List<String> problems = new ArrayList<>();
        for (String name : names) {
            Profile p = TestData.profile(name);
            p.problems().forEach(x -> problems.add(name + ": " + x));
        }
        assertEquals(List.of(), problems);
        REPORT.put("profiles", String.join(", ", names));
    }

    @Test
    void docCases() throws IOException {
        Tsv t = Tsv.read(TestData.root().resolve("doc/cases.tsv"));
        assertEquals(DocExamples.HEADER, t.header());
        Set<String> profiles = new HashSet<>(TestData.profileNames());
        List<String> problems = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (Map<String, String> r : t.rows()) {
            String id = r.get("id");
            if (!ids.add(id)) {
                problems.add(id + ": duplicate id");
            }
            String status = r.get("status");
            if (!DocExamples.STATUSES.contains(status)) {
                problems.add(id + ": unknown status " + status);
            }
            if (status.equals("orphaned")) {
                problems.add(id + ": orphaned (its block is no longer in " + r.get("source")
                        + "); fix the case or remove it");
            }
            if (!STARTS.contains(Cases.plain(r.get("start")))) {
                problems.add(id + ": unknown start " + r.get("start"));
            }
            if (!Set.of("accept", "reject", "none").contains(Cases.plain(r.get("expect")))) {
                problems.add(id + ": unknown expect " + r.get("expect"));
            }
            if (status.equals("reviewed") && (r.get("start").endsWith("?") || r.get("expect").endsWith("?"))) {
                problems.add(id + ": reviewed, but start or expect is still a guess");
            }
            if (!profiles.contains(r.get("profile"))) {
                problems.add(id + ": unknown profile " + r.get("profile"));
            }
        }
        problems.addAll(jovProblems(t));
        assertEquals(List.of(), problems);
        REPORT.put("doc cases", count(t, "status"));
        REPORT.put("doc cases by start", count(t, "start"));
    }

    private static List<String> jovProblems(Tsv t) throws IOException {
        // the same check the extraction makes, without needing the documents
        List<String> problems = new ArrayList<>();
        for (Map<String, String> r : t.rows()) {
            if (r.get("status").equals("orphaned")) {
                continue;
            }
            Path f = TestData.root().resolve("doc").resolve(r.get("file"));
            if (!Files.exists(f)) {
                problems.add(r.get("id") + ": missing doc/" + r.get("file"));
            } else if (!Docs.hash(Files.readString(f, StandardCharsets.UTF_8)).equals(r.get("hash"))) {
                problems.add(r.get("id") + ": doc/" + r.get("file") + " was changed; it must stay equal to "
                        + "the block in " + r.get("source"));
            }
        }
        return problems;
    }

    @Test
    void noStrayJovFiles() throws IOException {
        Tsv t = Tsv.read(TestData.root().resolve("doc/cases.tsv"));
        Set<String> listed = t.rows().stream().map(r -> r.get("file")).collect(Collectors.toSet());
        Path dir = TestData.root().resolve("doc");
        List<String> stray;
        try (Stream<Path> files = Files.walk(dir)) {
            stray = files.filter(p -> p.toString().endsWith(".jov"))
                    .map(p -> dir.relativize(p).toString().replace('\\', '/'))
                    .filter(p -> !listed.contains(p)).sorted().toList();
        }
        assertEquals(List.of(), stray, "files below doc/ that are not in cases.tsv");
    }

    @Test
    void exprCases() throws IOException {
        Tsv t = Tsv.read(TestData.root().resolve("expr/expr.tsv"));
        assertEquals(ResultTables.HEADER, t.header());
        Set<String> docIds = Tsv.read(TestData.root().resolve("doc/cases.tsv")).rows().stream()
                .map(r -> r.get("id")).collect(Collectors.toSet());
        Set<String> profiles = new HashSet<>(TestData.profileNames());
        List<String> problems = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (Map<String, String> r : t.rows()) {
            String id = r.get("id");
            if (!ids.add(id)) {
                problems.add(id + ": duplicate id");
            }
            if (!r.get("decls").isEmpty() && !docIds.contains(r.get("decls"))) {
                problems.add(id + ": unknown doc case " + r.get("decls"));
            }
            if (!profiles.contains(r.get("profile"))) {
                problems.add(id + ": unknown profile " + r.get("profile"));
            }
            if (r.get("status").equals("reviewed") && r.get("value").isEmpty()) {
                problems.add(id + ": reviewed without an expected value");
            }
            if (r.get("status").equals("orphaned")) {
                problems.add(id + ": orphaned (its table row is no longer in " + r.get("source") + ")");
            }
        }
        assertEquals(List.of(), problems);
        REPORT.put("expr cases", count(t, "status") + ", without value: "
                + t.rows().stream().filter(r -> r.get("value").isEmpty()).count());
    }

    /** The columns of {@code workbook/exercises.tsv}. */
    static final List<String> EXERCISE_HEADER = List.of("id", "source", "page", "pdf", "section", "item",
            "kind", "decls", "input", "query", "expect", "type", "raw", "profile", "dialect", "flags",
            "status", "note");

    @Test
    void workbookExercises() throws IOException {
        Path file = TestData.root().resolve("workbook/exercises.tsv");
        Tsv t = Tsv.read(file);
        assertEquals(EXERCISE_HEADER, t.header());
        Set<String> docIds = Tsv.read(TestData.root().resolve("doc/cases.tsv")).rows().stream()
                .map(r -> r.get("id")).collect(Collectors.toSet());
        Set<String> profiles = new HashSet<>(TestData.profileNames());
        Set<String> kinds = Set.of("expr", "exec", "check", "layout", "expand", "text");
        Set<String> statuses = Set.of("draft", "reviewed", "disabled");
        List<String> problems = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (Map<String, String> r : t.rows()) {
            String id = r.get("id");
            String kind = r.get("kind");
            if (!ids.add(id)) {
                problems.add(id + ": duplicate id");
            }
            if (!kinds.contains(kind)) {
                problems.add(id + ": unknown kind " + kind);
            }
            if (!statuses.contains(r.get("status"))) {
                problems.add(id + ": unknown status " + r.get("status"));
            }
            if (!profiles.contains(r.get("profile"))) {
                problems.add(id + ": unknown profile " + r.get("profile"));
            }
            for (String d : r.get("decls").split("\\s+")) {
                if (!d.isEmpty() && !docIds.contains(d)) {
                    problems.add(id + ": unknown doc case " + d + " in decls");
                }
            }
            String input = r.get("input");
            if (input.startsWith("@") && !docIds.contains(input.substring(1).strip())) {
                problems.add(id + ": unknown doc case " + input);
            }
            if (!r.get("status").equals("reviewed")) {
                continue;
            }
            if (input.isBlank() && !kind.equals("text") && !kind.equals("exec")) {
                problems.add(id + ": reviewed without input");
            }
            switch (kind) {
                case "expr" -> {
                    if (r.get("expect").isEmpty()) {
                        problems.add(id + ": reviewed expr without an expected value");
                    }
                }
                case "exec" -> {
                    if (r.get("expect").isEmpty() || r.get("query").isEmpty()) {
                        problems.add(id + ": reviewed exec needs query and expect");
                    }
                }
                case "check" -> {
                    if (!Set.of("accept", "reject").contains(r.get("expect"))
                            || !STARTS.contains(r.get("query")) || r.get("query").equals("none")) {
                        problems.add(id + ": check needs a start symbol in query and accept or reject");
                    }
                }
                case "layout" -> {
                    if (r.get("query").isEmpty() || r.get("expect").isEmpty()) {
                        problems.add(id + ": reviewed layout needs query and expect");
                    }
                }
                default -> { }
            }
        }
        assertEquals(List.of(), problems);
        REPORT.put("workbook exercises", count(t, "kind") + "; " + count(t, "status"));
    }

    @Test
    void derivedTables() throws IOException {
        Tsv clauses = Tsv.read(TestData.root().resolve("spec/clauses.tsv"));
        assertEquals(SpecClauses.HEADER, clauses.header());
        assertEquals(clauses.rows().size(), clauses.rows().stream().map(r -> r.get("id")).distinct().count(),
                "clause ids are unique");
        Tsv constructs = Tsv.read(TestData.root().resolve("coverage/constructs.tsv"));
        assertEquals(CrossReference.HEADER, constructs.header());
        assertTrue(constructs.rows().size() > 500, "constructs: " + constructs.rows().size());
        REPORT.put("spec clauses", count(clauses, "kind") + "; sections: "
                + clauses.rows().stream().map(r -> r.get("section")).distinct().count());
        REPORT.put("constructs", constructs.rows().size() + " (" + count(constructs, "terminal") + " terminal)");
    }

    @Test
    void layoutAndAcceptTables() throws IOException {
        Tsv layout = Tsv.read(TestData.root().resolve("layout/layout.tsv"));
        assertEquals(List.of("id", "decls", "name", "profile", "bitsize", "words", "items", "status", "source",
                "note"), layout.header());
        Tsv accept = Tsv.read(TestData.root().resolve("accept/expected.tsv"));
        assertEquals(List.of("case", "start", "expected", "lines", "clauses", "profile", "units", "note"), accept.header());
        Set<String> clauseIds = Tsv.read(TestData.root().resolve("spec/clauses.tsv")).rows().stream()
                .map(r -> r.get("id")).collect(Collectors.toSet());
        List<String> problems = new ArrayList<>();
        for (Map<String, String> r : accept.rows()) {
            if (!Files.exists(TestData.root().resolve("accept").resolve(r.get("case")))) {
                problems.add(r.get("case") + ": missing file");
            }
            for (String u : r.get("units").split("\\s+")) {
                if (!u.isEmpty() && !Files.exists(TestData.root().resolve("accept").resolve(u))) {
                    problems.add(r.get("case") + ": missing unit " + u);
                }
            }
            for (String c : r.get("clauses").split("\\s+")) {
                if (!c.isEmpty() && !clauseIds.contains(c)) {
                    problems.add(r.get("case") + ": unknown clause " + c);
                }
            }
        }
        assertEquals(List.of(), problems);
        REPORT.put("layout cases", count(layout, "status"));
        REPORT.put("accept cases", count(accept, "expected"));
    }

    @Test
    void goldenCases() throws IOException {
        List<String> problems = new ArrayList<>();
        List<Cases.Golden> golden = new ArrayList<>(Cases.golden());
        List<Cases.Golden> constructs = Cases.constructs();
        golden.addAll(constructs);
        Set<String> profiles = new HashSet<>(TestData.profileNames());
        Set<String> engines = org.j73.spi.Engines.all().stream().map(org.j73.spi.J73Engine::name)
                .collect(Collectors.toSet());
        Set<String> sections = Tsv.read(TestData.root().resolve("spec/clauses.tsv")).rows().stream()
                .map(r -> r.get("section")).collect(Collectors.toSet());
        for (Cases.Golden g : constructs) {
            Object clauses = g.meta().get("clauses");
            if (!(clauses instanceof List<?> list) || list.isEmpty()) {
                problems.add("constructs/" + g.id() + ": case.json has no clauses");
            } else {
                for (Object c : list) {
                    if (!sections.contains(String.valueOf(c))) {
                        problems.add("constructs/" + g.id() + ": unknown section " + c);
                    }
                }
            }
        }
        for (Cases.Golden g : golden) {
            for (String key : constructs.contains(g) ? List.of("oracle", "status")
                    : List.of("task", "url", "oracle", "status")) {
                if (!g.meta().containsKey(key)) {
                    problems.add(g.id() + ": case.json has no " + key);
                }
            }
            if (!Files.exists(g.dir().resolve("src.jov")) || !Files.exists(g.dir().resolve("stdout.txt"))) {
                problems.add(g.id() + ": src.jov or stdout.txt missing");
            }
            if (!profiles.contains(g.profile())) {
                problems.add(g.id() + ": unknown profile " + g.profile());
            }
            for (String name : g.data()) {
                if (!Files.isRegularFile(TestData.root().resolve("data").resolve(name))) {
                    problems.add(g.id() + ": unknown data file " + name);
                }
            }
            for (String name : g.lib()) {
                if (!Files.isRegularFile(Cases.libDir().resolve(name))) {
                    problems.add(g.id() + ": unknown copy file " + name);
                }
            }
            for (String name : g.units()) {
                if (!Files.isRegularFile(g.dir().resolve(name))) {
                    problems.add(g.id() + ": unknown source unit " + name);
                }
            }
            for (String name : g.engines()) {
                if (!engines.contains(name)) {
                    problems.add(g.id() + ": unknown engine " + name);
                }
            }
        }
        assertEquals(List.of(), problems);
        REPORT.put("golden cases", golden.size() + " ("
                + golden.stream().collect(Collectors.groupingBy(Cases.Golden::status, TreeMap::new,
                        Collectors.counting())) + ")");
    }

    @Test
    void rosettaCorpus() throws IOException {
        Path tasks = TestData.root().resolve("corpus/rosetta/tasks.tsv");
        assumeTrue(Files.exists(tasks), "corpus/rosetta/tasks.tsv not built yet");
        Tsv t = Tsv.read(tasks);
        assertTrue(t.header().containsAll(List.of("task", "slug", "url", "tier")), "header: " + t.header());
        REPORT.put("rosetta tasks", t.rows().size() + " (" + count(t, "tier") + ")");
    }

    @Test
    void extractionIsUpToDate() throws IOException {
        Path docs = TestData.docs();
        assumeTrue(Docs.present(docs), "transcribed documents not found in " + docs);
        List<String> changes = Extract.run(TestData.root(), docs, false);
        assertEquals(List.of(), changes, "run scripts/extract.ps1 (or .sh) to update the corpus");
    }

    private static String count(Tsv t, String column) {
        return t.rows().stream().collect(Collectors.groupingBy(r -> r.get(column), TreeMap::new,
                Collectors.counting())).toString();
    }
}
