package org.j73.suites;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.j73.corpus.Tsv;
import org.j73.spi.CheckLevel;
import org.j73.spi.CheckResult;
import org.j73.spi.EvalResult;
import org.j73.spi.ExecResult;
import org.j73.spi.J73Engine;
import org.j73.spi.LayoutResult;
import org.j73.spi.Profile;
import org.j73.spi.SourceSet;
import org.j73.spi.StartSymbol;
import org.j73.testing.Cases;
import org.j73.testing.EngineSuite;
import org.j73.testing.TestData;
import org.j73.testing.Values;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;

/**
 * Runs the exercises of the workbook whose answers can be checked mechanically
 * ({@code workbook/exercises.tsv}, described in {@code workbook/README.md}).
 *
 * <p>Kinds: {@code expr} (value and type of a formula), {@code exec} (value of a formula after
 * statements), {@code check} (code accepted or rejected), {@code layout} (storage layout). The kinds
 * {@code expand} and {@code text} are kept for reference and not run. Cases flagged
 * {@code differs-1589C} keep the answer of MIL-STD-1589A and are not run either, since the
 * engines implement MIL-STD-1589C.
 */
class WorkbookTest {

    record Exercise(String id, Map<String, String> row) implements EngineSuite.Case {
        @Override
        public String displayName() {
            return id + " (" + row.get("section") + " #" + row.get("item") + "): " + firstLine(row.get("input"));
        }
    }

    private static String firstLine(String s) {
        int nl = s.indexOf('\n');
        return nl < 0 ? s : s.substring(0, nl) + " ...";
    }

    private static List<Exercise> cases(String kind) throws IOException {
        Tsv table = Tsv.read(TestData.root().resolve("workbook/exercises.tsv"));
        return Cases.runnable(table).stream().filter(r -> r.get("kind").equals(kind))
                .filter(r -> !List.of(r.get("flags").split(",")).contains("differs-1589C"))
                .map(r -> new Exercise(r.get("id"), r)).toList();
    }

    /** The text of doc cases, by id. */
    private static Map<String, String> docFiles() throws IOException {
        Map<String, String> files = new HashMap<>();
        for (Map<String, String> r : Tsv.read(TestData.root().resolve("doc/cases.tsv")).rows()) {
            files.put(r.get("id"), r.get("file"));
        }
        return files;
    }

    private static String docText(Map<String, String> files, String id) throws IOException {
        String file = files.get(id);
        if (file == null) {
            throw new IOException("unknown doc case " + id);
        }
        return Files.readString(TestData.root().resolve("doc").resolve(file), StandardCharsets.UTF_8);
    }

    /** The declarations of an exercise: the texts of the doc cases listed in {@code decls}. */
    static String declarations(Map<String, String> files, Map<String, String> row) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (String id : row.get("decls").split("\\s+")) {
            if (!id.isEmpty()) {
                sb.append(docText(files, id)).append('\n');
            }
        }
        return sb.toString();
    }

    /** The input of an exercise: inline text, or {@code @id} for the text of a doc case. */
    static String input(Map<String, String> files, Map<String, String> row) throws IOException {
        String in = row.get("input");
        return in.startsWith("@") ? docText(files, in.substring(1).strip()) : in;
    }

    private static String compare(Map<String, String> row, EvalResult r, Profile profile) {
        if (!Values.valueMatches(row.get("expect"), r.value())) {
            return "value " + r.value() + ", expected " + row.get("expect") + " " + r.diagnostics();
        }
        if (!Values.typeMatches(row.get("type"), r.type(), profile)) {
            return "type " + r.type() + ", expected " + row.get("type");
        }
        return null;
    }

    @TestFactory
    Stream<DynamicNode> formulas() throws IOException {
        Map<String, String> files = docFiles();
        return EngineSuite.of("workbook-expr", J73Engine.Capability.EVALUATE, cases("expr"), (engine, c) -> {
            Profile profile = TestData.profile(c.row().get("profile"));
            EvalResult r = engine.evaluate(declarations(files, c.row()), input(files, c.row()), profile);
            return compare(c.row(), r, profile);
        });
    }

    @TestFactory
    Stream<DynamicNode> statements() throws IOException {
        Map<String, String> files = docFiles();
        return EngineSuite.of("workbook-exec", J73Engine.Capability.EXECUTE, cases("exec"), (engine, c) -> {
            Profile profile = TestData.profile(c.row().get("profile"));
            ExecResult r = engine.execute(declarations(files, c.row()), input(files, c.row()),
                    List.of(c.row().get("query")), profile);
            if (r.values().size() != 1) {
                return "no value " + r.diagnostics();
            }
            return compare(c.row(), r.values().getFirst(), profile);
        });
    }

    @TestFactory
    Stream<DynamicNode> checks() throws IOException {
        Map<String, String> files = docFiles();
        return EngineSuite.of("workbook-check", J73Engine.Capability.CHECK, cases("check"), (engine, c) -> {
            String text = declarations(files, c.row()) + input(files, c.row());
            StartSymbol start = StartSymbol.valueOf(c.row().get("query"));
            boolean accept = c.row().get("expect").equals("accept");
            CheckLevel level = EngineSuite.level(engine, CheckLevel.SEMANTICS, !accept, c.row().get("flags"));
            CheckResult result = engine.check(SourceSet.of(c.id() + ".jov", text), start,
                    level, TestData.profile(c.row().get("profile")));
            if (result.accepted() == accept) {
                return null;
            }
            return accept ? "rejected: " + result.diagnostics() : "accepted, but the workbook says it is illegal";
        });
    }

    @TestFactory
    Stream<DynamicNode> layouts() throws IOException {
        Map<String, String> files = docFiles();
        return EngineSuite.of("workbook-layout", J73Engine.Capability.LAYOUT, cases("layout"), (engine, c) -> {
            // the input is the name of the data object, optionally preceded by declarations
            String in = input(files, c.row()).strip();
            int nl = in.lastIndexOf('\n');
            String decls = declarations(files, c.row()) + (nl < 0 ? "" : in.substring(0, nl + 1));
            LayoutResult r = engine.layout(decls, in.substring(nl + 1).strip(),
                    TestData.profile(c.row().get("profile")));
            String query = c.row().get("query");
            String expect = c.row().get("expect").replace(" ", "");
            String actual = switch (query) {
                case "bitsize" -> Long.toString(r.bitSize());
                case "words" -> Long.toString(r.words());
                default -> r.items().stream().filter(i -> i.name().equalsIgnoreCase(query)).findFirst()
                        .map(i -> i.word() + "," + i.bit() + "," + i.bits()).orElse("(no item " + query + ")");
            };
            return actual.equals(expect) ? null : query + " is " + actual + ", expected " + expect;
        });
    }
}
