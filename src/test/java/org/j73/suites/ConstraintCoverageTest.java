package org.j73.suites;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.j73.corpus.Tsv;
import org.j73.engine.InterpEngine;
import org.j73.interp.Execution;
import org.j73.spi.RunResult;
import org.j73.spi.CheckLevel;
import org.j73.spi.CheckResult;
import org.j73.spi.Diagnostic;
import org.j73.spi.SourceSet;
import org.j73.spi.StartSymbol;
import org.j73.testing.TestData;
import org.junit.jupiter.api.Test;

/**
 * Every constraint of MIL-STD-1589C is accounted for ({@code docs/constraints.tsv}):
 *
 * <ul>
 *   <li>each constraint clause of {@code spec/clauses.tsv} has exactly one class;
 *   <li>each static, warning or vacuous constraint is checked somewhere in the semantic analysis,
 *       which names it with a {@code @constraint} tag (runtime constraints are tagged where the
 *       analysis checks values known at compile time), and no tag names an unknown clause;
 *   <li>each static constraint has at least one reject case, and the engine rejects that case with
 *       a message that cites the section given in the {@code cites} column.
 * </ul>
 */
class ConstraintCoverageTest {

    private static final Set<String> CLASSES = Set.of("front-end", "static", "runtime", "program", "warning",
            "vacuous", "commentary");

    private static final Set<String> TAGGED = Set.of("static", "warning", "vacuous");

    private static final Pattern TAG = Pattern.compile("@constraint((?:\\s+\\d+(?:\\.\\d+)*/C\\d+)+)");

    private static Map<String, Map<String, String>> register() throws IOException {
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        for (Map<String, String> r : Tsv.read(TestData.source().resolve("docs/constraints.tsv")).rows()) {
            out.put(r.get("id"), r);
        }
        return out;
    }

    private static Set<String> tags() throws IOException {
        return tags("sema");
    }

    /** The {@code @constraint} tags in the sources of a package of org.j73. */
    private static Set<String> tags(String pkg) throws IOException {
        Set<String> tags = new TreeSet<>();
        Path dir = TestData.source().resolve("src/main/java/org/j73/" + pkg);
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                Matcher m = TAG.matcher(Files.readString(f, StandardCharsets.UTF_8));
                while (m.find()) {
                    tags.addAll(List.of(m.group(1).strip().split("\\s+")));
                }
            }
        }
        return tags;
    }

    @Test
    void everyConstraintHasOneClass() throws IOException {
        Set<String> clauses = new TreeSet<>();
        for (Map<String, String> r : Tsv.read(TestData.root().resolve("spec/clauses.tsv")).rows()) {
            if (r.get("kind").equals("constraint")) {
                clauses.add(r.get("id"));
            }
        }
        Map<String, Map<String, String>> reg = register();
        List<String> problems = new ArrayList<>();
        for (String c : clauses) {
            if (!reg.containsKey(c)) {
                problems.add(c + ": not classified");
            }
        }
        for (Map.Entry<String, Map<String, String>> e : reg.entrySet()) {
            if (!clauses.contains(e.getKey())) {
                problems.add(e.getKey() + ": no such constraint clause");
            }
            if (!CLASSES.contains(e.getValue().get("class"))) {
                problems.add(e.getKey() + ": unknown class " + e.getValue().get("class"));
            }
            if (!e.getValue().get("class").equals("static") && e.getValue().get("note").isBlank()) {
                problems.add(e.getKey() + ": a constraint that is not static needs a note");
            }
        }
        assertEquals(List.of(), problems);
    }

    @Test
    void checkedConstraintsAreTagged() throws IOException {
        Map<String, Map<String, String>> reg = register();
        Set<String> tags = tags();
        List<String> problems = new ArrayList<>();
        for (String t : tags) {
            if (!reg.containsKey(t)) {
                problems.add("@constraint " + t + ": no such constraint");
            }
        }
        for (Map.Entry<String, Map<String, String>> e : reg.entrySet()) {
            if (TAGGED.contains(e.getValue().get("class")) && !tags.contains(e.getKey())) {
                problems.add(e.getKey() + " (" + e.getValue().get("class") + "): no @constraint tag in the semantic"
                        + " analysis");
            }
        }
        assertEquals(List.of(), problems);
    }

    @Test
    void staticConstraintsHaveRejectCases() throws IOException {
        Map<String, Map<String, String>> reg = register();
        Map<String, List<Map<String, String>>> cases = new TreeMap<>();
        for (Map<String, String> r : Tsv.read(TestData.root().resolve("accept/expected.tsv")).rows()) {
            if (!r.get("expected").equals("reject")) {
                continue;
            }
            for (String c : r.get("clauses").split("\\s+")) {
                cases.computeIfAbsent(c, k -> new ArrayList<>()).add(r);
            }
        }
        InterpEngine engine = new InterpEngine();
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, Map<String, String>> e : reg.entrySet()) {
            if (!e.getValue().get("class").equals("static")) {
                continue;
            }
            List<Map<String, String>> list = cases.getOrDefault(e.getKey(), List.of());
            if (list.isEmpty()) {
                problems.add(e.getKey() + ": no reject case in accept/expected.tsv");
                continue;
            }
            String cites = e.getValue().get("cites");
            Pattern citation = Pattern.compile("\\((?:[^()]*[ ,])?" + Pattern.quote(cites) + "(?:[ ,][^()]*)?\\)");
            for (Map<String, String> r : list) {
                CheckResult result = run(engine, r);
                boolean cited = result.diagnostics().stream().filter(d -> d.severity() == Diagnostic.Severity.ERROR)
                        .anyMatch(d -> citation.matcher(d.message()).find());
                if (!cited) {
                    problems.add(e.getKey() + ": " + r.get("case") + " is not rejected with a message citing " + cites
                            + ": " + result.diagnostics());
                }
            }
        }
        assertEquals(List.of(), problems);
    }

    /**
     * Each run-time constraint is checked by the semantic analysis or the interpreter (a
     * {@code @constraint} tag) and has a case in {@code runtime/expected.tsv}: a program that the
     * interpreter stops with a run-time error naming the constraint.
     */
    @Test
    void runtimeConstraintsStopThePrograms() throws IOException {
        Map<String, Map<String, String>> reg = register();
        Set<String> tags = new TreeSet<>(tags("sema"));
        tags.addAll(tags("interp"));
        Map<String, List<Map<String, String>>> cases = new TreeMap<>();
        Path dir = TestData.root().resolve("runtime");
        for (Map<String, String> r : Tsv.read(dir.resolve("expected.tsv")).rows()) {
            for (String c : r.get("clauses").split("\\s+")) {
                cases.computeIfAbsent(c, k -> new ArrayList<>()).add(r);
            }
        }
        InterpEngine engine = new InterpEngine();
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, Map<String, String>> e : reg.entrySet()) {
            if (!e.getValue().get("class").equals("runtime")) {
                continue;
            }
            if (!tags.contains(e.getKey())) {
                problems.add(e.getKey() + ": no @constraint tag in the semantic analysis or the interpreter");
            }
            List<Map<String, String>> list = cases.getOrDefault(e.getKey(), List.of());
            if (list.isEmpty()) {
                problems.add(e.getKey() + ": no case in runtime/expected.tsv");
            }
            for (Map<String, String> r : list) {
                String text = Files.readString(dir.resolve(r.get("case")), StandardCharsets.UTF_8);
                RunResult res = engine.run(SourceSet.of(r.get("case"), text), "", List.of(),
                        TestData.profile(r.get("profile")), Duration.ofSeconds(20));
                if (res.outcome() != RunResult.Outcome.COMPLETED || res.exitStatus() != Execution.RUNTIME_ERROR_STATUS
                        || !res.stderr().contains(r.get("expect"))) {
                    problems.add(e.getKey() + ": " + r.get("case") + " ends with " + res.outcome() + ", exit status "
                            + res.exitStatus() + ", stderr " + res.stderr().strip() + " " + res.diagnostics());
                }
            }
        }
        assertEquals(List.of(), problems);
    }

    private static CheckResult run(InterpEngine engine, Map<String, String> r) throws IOException {
        Path accept = TestData.root().resolve("accept");
        List<SourceSet.Unit> units = new ArrayList<>();
        units.add(new SourceSet.Unit(r.get("case"), Files.readString(accept.resolve(r.get("case")),
                StandardCharsets.UTF_8)));
        for (String u : r.get("units").split("\\s+")) {
            if (!u.isEmpty()) {
                Path f = accept.resolve(u);
                units.add(new SourceSet.Unit(f.getFileName().toString(), Files.readString(f, StandardCharsets.UTF_8)));
            }
        }
        return engine.check(new SourceSet(units), StartSymbol.valueOf(r.get("start")), CheckLevel.SEMANTICS,
                TestData.profile(r.get("profile")));
    }
}
