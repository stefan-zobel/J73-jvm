package org.j73.suites;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

import org.j73.corpus.Tsv;
import org.j73.spi.CheckLevel;
import org.j73.spi.CheckResult;
import org.j73.spi.EvalResult;
import org.j73.spi.ExecResult;
import org.j73.spi.J73Engine;
import org.j73.spi.SourceSet;
import org.j73.spi.StartSymbol;
import org.j73.testing.EngineSuite;
import org.j73.testing.TestData;
import org.j73.testing.Values;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * Checks the example programs of the book "JOVIAL (J73) in Modern Terms" ({@code book/examples}
 * next to this project), as listed in {@code book/examples.tsv}.
 *
 * <ul>
 *   <li>{@code book}: every example is accepted when it is checked from its start symbol. An
 *       example with the flag {@code open} uses names that other text declares; it is only parsed.
 *       In an example with the flag {@code elision}, a line {@code ...} stands for text the book
 *       leaves out; the line is removed.
 *   <li>{@code book-run}: an example with a file {@code NAME.expect} is run, and each line
 *       {@code FORMULA = VALUE} of that file is evaluated in the final state of the program. A
 *       value that is no literal, such as {@code LOC(BUFA)}, is a formula: the formula
 *       {@code (FORMULA) = (VALUE)} must then yield TRUE.
 * </ul>
 *
 * <p>The column {@code compools} names examples of the same chapter that a compool-directive
 * designates, and the column {@code modules} names examples whose procedure modules belong to the
 * same program. Both are given as units named after their files, as the command line gives them:
 * a compool-directive finds {@code limits.jov} by the name {@code LIMITS}, and the procedure
 * modules are linked with the program. The column {@code scopes} lists
 * the shown data objects that a subroutine declares, as {@code NAME=SUBROUTINE}; they are asked
 * for in the scope of that subroutine. The column {@code profile} names the machine models an
 * example is checked on; {@code *} stands for all of them, since the book is meant to hold for
 * every implementation.
 */
class BookExampleTest {

    /** An example on one machine model: its id is {@code EXAMPLE@PROFILE}. */
    record BookCase(String example, String profile, Map<String, String> row) implements EngineSuite.Case {
        @Override
        public String id() {
            return example + "@" + profile;
        }

        @Override
        public String displayName() {
            return id();
        }

        String chapter() {
            return example.substring(0, example.indexOf('/'));
        }

        boolean flag(String f) {
            return List.of(row.get("flags").split(",")).contains(f);
        }

        /** The data objects the book shows that are declared in a subroutine, by name. */
        Map<String, String> scopes() {
            Map<String, String> m = new java.util.HashMap<>();
            for (String s : list("scopes")) {
                int eq = s.indexOf('=');
                m.put(s.substring(0, eq).strip().toUpperCase(Locale.ROOT), s.substring(eq + 1).strip());
            }
            return m;
        }

        List<String> list(String column) {
            String v = row.get(column);
            return v == null || v.isBlank() ? List.of() : List.of(v.split(","));
        }
    }

    private static Path examples() {
        return TestData.docs().resolve("book/examples");
    }

    private static List<BookCase> cases() throws IOException {
        Tsv table = Tsv.read(TestData.root().resolve("book/examples.tsv"));
        List<BookCase> out = new ArrayList<>();
        for (Map<String, String> r : table.rows()) {
            List<String> profiles = r.get("profile").equals("*") ? TestData.profileNames()
                    : List.of(r.get("profile").split(","));
            for (String p : profiles) {
                out.add(new BookCase(r.get("example"), p, r));
            }
        }
        return out;
    }

    private static String read(Path p) throws IOException {
        return Files.readString(p, StandardCharsets.UTF_8);
    }

    /** The source set of an example: its text, then its modules and its compools, one file each. */
    private static SourceSet source(BookCase c) throws IOException {
        Path dir = examples().resolve(c.chapter());
        String name = c.example().substring(c.example().indexOf('/') + 1);
        StringBuilder text = new StringBuilder(read(dir.resolve(name + ".jov")));
        if (c.flag("elision")) {
            text = new StringBuilder(text.toString().replaceAll("(?m)^[ \\t]*\\.\\.\\.[ \\t]*\\R", ""));
        }
        List<SourceSet.Unit> units = new ArrayList<>();
        units.add(new SourceSet.Unit(name + ".jov", text.toString()));
        for (String m : c.list("modules")) {
            units.add(new SourceSet.Unit(m + ".jov", read(dir.resolve(m + ".jov"))));
        }
        for (String cp : c.list("compools")) {
            units.add(new SourceSet.Unit(cp + ".jov", read(dir.resolve(cp + ".jov"))));
        }
        return new SourceSet(units);
    }

    @Test
    void everyExampleIsListed() throws IOException {
        Assumptions.assumeTrue(Files.isDirectory(examples()), "no book examples at " + examples());
        List<String> listed = cases().stream().map(BookCase::example).distinct().toList();
        List<String> files;
        try (Stream<Path> s = Files.walk(examples())) {
            files = s.filter(p -> p.toString().endsWith(".jov"))
                    .map(p -> examples().relativize(p).toString().replace('\\', '/'))
                    .map(f -> f.substring(0, f.length() - 4)).sorted().toList();
        }
        List<String> missing = files.stream().filter(f -> !listed.contains(f)).toList();
        List<String> stale = listed.stream().filter(f -> !files.contains(f)).toList();
        if (!missing.isEmpty() || !stale.isEmpty()) {
            throw new AssertionError("book/examples.tsv: not listed " + missing + ", no such example " + stale);
        }
    }

    @TestFactory
    Stream<DynamicNode> examplesAreAccepted() throws IOException {
        Assumptions.assumeTrue(Files.isDirectory(examples()), "no book examples at " + examples());
        return EngineSuite.of("book", J73Engine.Capability.CHECK, cases(), (engine, c) -> {
            CheckLevel level = EngineSuite.level(engine, c.flag("open") ? CheckLevel.SYNTAX : CheckLevel.SEMANTICS,
                    false, c.row().get("flags"));
            CheckResult result = engine.check(source(c), StartSymbol.valueOf(c.row().get("start")), level,
                    TestData.profile(c.profile()));
            return result.accepted() ? null : "rejected: " + result.diagnostics();
        });
    }

    @TestFactory
    Stream<DynamicNode> examplesComputeTheStatedValues() throws IOException {
        Assumptions.assumeTrue(Files.isDirectory(examples()), "no book examples at " + examples());
        List<BookCase> run = new ArrayList<>();
        for (BookCase c : cases()) {
            Path expect = examples().resolve(c.example() + ".expect");
            if (Files.exists(expect)) {
                run.add(c);
            }
        }
        return EngineSuite.of("book-run", J73Engine.Capability.EXECUTE, run, (engine, c) -> {
            List<String> formulas = new ArrayList<>();
            List<String> expected = new ArrayList<>();
            for (String line : read(examples().resolve(c.example() + ".expect")).split("\\R")) {
                if (line.isBlank()) {
                    continue;
                }
                int eq = line.indexOf('=');
                String formula = line.substring(0, eq).strip();
                String routine = c.scopes().get(formula.toUpperCase(Locale.ROOT));
                String value = line.substring(eq + 1).strip();
                String prefix = routine == null ? "" : routine + ": ";
                if (LITERAL.matcher(value).matches()) {
                    formulas.add(prefix + formula);
                    expected.add(value);
                } else {
                    // the book states the value as a formula, such as LOC(BUFA): the two must be equal
                    formulas.add(prefix + "(" + formula + ") = (" + value + ")");
                    expected.add("TRUE");
                }
            }
            ExecResult r = engine.execute(source(c), formulas, TestData.profile(c.profile()));
            if (r.values().size() != formulas.size()) {
                return "not run: " + r.diagnostics();
            }
            List<String> wrong = new ArrayList<>();
            for (int i = 0; i < formulas.size(); i++) {
                EvalResult v = r.values().get(i);
                if (!matches(expected.get(i), v.value())) {
                    wrong.add(formulas.get(i) + " = " + v.value() + " (expected " + expected.get(i) + ")"
                            + (v.diagnostics().isEmpty() ? "" : " " + v.diagnostics()));
                }
            }
            return wrong.isEmpty() ? null : String.join("; ", wrong);
        });
    }

    /** A literal, as the book writes values: a number, a bit, character or boolean literal, or a status. */
    private static final java.util.regex.Pattern LITERAL = java.util.regex.Pattern.compile(
            "[+-]?[0-9.]+([Ee][+-]?[0-9]+)?|[1-5]B'[0-9A-V]*'|'([^']|'')*'|TRUE|FALSE|V\\([A-Z0-9$']+\\)");

    /** Character values must agree exactly, blanks and case included; others as {@link Values} has it. */
    private static boolean matches(String expected, String actual) {
        if (expected.startsWith("'")) {
            return expected.equals(actual);
        }
        return Values.valueMatches(expected, actual);
    }
}
