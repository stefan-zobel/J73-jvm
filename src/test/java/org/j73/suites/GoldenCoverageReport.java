package org.j73.suites;

import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.j73.diag.Diagnostics;
import org.j73.engine.InterpEngine;
import org.j73.lex.Lexer;
import org.j73.lex.Token;
import org.j73.lex.TokenKind;
import org.j73.parse.FrontEnd;
import org.j73.parse.ParseResult;
import org.j73.sema.Analysis;
import org.j73.sema.Type;
import org.j73.sema.bound.BFormula;
import org.j73.sema.bound.BModule;
import org.j73.sema.bound.BStmt;
import org.j73.source.SourceText;
import org.j73.spi.SourceSet;
import org.j73.spi.StartSymbol;
import org.j73.testing.Cases;
import org.j73.testing.TestData;
import org.junit.jupiter.api.Test;

/**
 * Reports which parts of the language the golden programs and the hand-written construct cases
 * use: the reserved words of their
 * source text (8.2.2), and the kinds of statements, formulas and intrinsic functions of their
 * bound trees. The reserved words that no golden program uses show where the golden programs
 * do not exercise the language and hand-written cases are needed. Besides the occurrences, which
 * include the construct cases, the report gives for each entry the number of golden programs
 * that use it, and the number of golden programs with a fixed type or with units of their own.
 * The report is written to {@code target/golden-coverage.txt}; the test itself always passes.
 */
class GoldenCoverageReport {

    /** Marks a program with a fixed type in the set of used entries. */
    private static final String FIXED = "fixed type";

    /** Marks a program with units of its own in the set of used entries. */
    private static final String UNITS = "units";

    @Test
    void report() throws IOException {
        Map<String, Integer> words = new TreeMap<>();
        Map<String, Integer> kinds = new TreeMap<>();
        Map<String, Integer> users = new TreeMap<>();
        int programs = 0;
        int constructs = Cases.constructs().size();
        List<Cases.Golden> all = new ArrayList<>(Cases.golden());
        all.addAll(Cases.constructs());
        for (Cases.Golden g : all) {
            SourceSet sources = g.sources();
            programs++;
            Set<String> used = new HashSet<>();
            if (!g.units().isEmpty()) {
                used.add(UNITS);
            }
            for (SourceSet.Unit u : sources.units()) {
                Lexer lexer = new Lexer(new SourceText(g.id() + "/" + u.name(), u.text()), new Diagnostics());
                for (Token t = lexer.next(); !t.is(TokenKind.EOF); t = lexer.next()) {
                    if (t.kind().isReserved()) {
                        words.merge(t.kind().name(), 1, Integer::sum);
                        used.add(t.kind().name());
                    }
                }
            }
            FrontEnd front = new FrontEnd(sources);
            ParseResult r = front.parse(StartSymbol.MODULE);
            if (!r.hasErrors()) {
                Analysis a = InterpEngine.analyze(front, r, TestData.profile(g.profile()));
                if (!a.hasErrors()) {
                    Map<String, Integer> own = new TreeMap<>();
                    for (BModule m : a.modules()) {
                        walk(m, own, used);
                    }
                    own.forEach((k, v) -> kinds.merge(k, v, Integer::sum));
                    used.addAll(own.keySet());
                }
            }
            if (programs <= all.size() - constructs) {
                // a golden program; the construct cases follow them in all
                used.forEach(k -> users.merge(k, 1, Integer::sum));
            }
        }
        List<String> lines = new ArrayList<>();
        lines.add("# Golden programs: " + (programs - constructs) + ", construct cases: " + constructs);
        lines.add("");
        lines.add("# Golden programs with a fixed type or with units of their own");
        lines.add("fixed type\t" + users.getOrDefault(FIXED, 0));
        lines.add("units\t" + users.getOrDefault(UNITS, 0));
        lines.add("");
        lines.add("# Reserved words used (occurrences in all programs, golden programs that use the word)");
        words.forEach((k, v) -> lines.add(k + "\t" + v + "\t" + users.getOrDefault(k, 0)));
        lines.add("");
        lines.add("# Reserved words (not only reserved for the future) that no golden program uses");
        for (TokenKind k : TokenKind.values()) {
            if (k.isReserved() && !k.isFutureReserved() && !words.containsKey(k.name())) {
                lines.add(k.name());
            }
        }
        lines.add("");
        lines.add("# Statements, formulas and intrinsic functions of the bound trees (occurrences in all"
                + " programs, golden programs that use them)");
        kinds.forEach((k, v) -> lines.add(k + "\t" + v + "\t" + users.getOrDefault(k, 0)));
        Path out = TestData.source().resolve("target").resolve("golden-coverage.txt");
        Files.createDirectories(out.getParent());
        Files.write(out, lines, StandardCharsets.UTF_8);
    }

    /**
     * Counts the statement and formula records below {@code node}, following record components and
     * lists, and adds {@link #FIXED} to {@code used} when it meets a fixed type.
     */
    private static void walk(Object node, Map<String, Integer> kinds, Set<String> used) {
        if (node instanceof Collection<?> c) {
            c.forEach(x -> walk(x, kinds, used));
            return;
        }
        if (node instanceof Type.Fixed) {
            used.add(FIXED);
            return;
        }
        if (node == null || !node.getClass().isRecord() || !node.getClass().getPackageName().startsWith("org.j73.sema.bound")) {
            return;
        }
        if (node instanceof BStmt) {
            kinds.merge("statement " + node.getClass().getSimpleName(), 1, Integer::sum);
        } else if (node instanceof BFormula.Intrinsic i) {
            kinds.merge("function " + i.function().name(), 1, Integer::sum);
        } else if (node instanceof BFormula) {
            kinds.merge("formula " + node.getClass().getSimpleName(), 1, Integer::sum);
        }
        for (RecordComponent rc : node.getClass().getRecordComponents()) {
            try {
                walk(rc.getAccessor().invoke(node), kinds, used);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
