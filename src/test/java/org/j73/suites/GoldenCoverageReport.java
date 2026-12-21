package org.j73.suites;

import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.j73.diag.Diagnostics;
import org.j73.engine.InterpEngine;
import org.j73.lex.Lexer;
import org.j73.lex.Token;
import org.j73.lex.TokenKind;
import org.j73.parse.FrontEnd;
import org.j73.parse.ParseResult;
import org.j73.sema.Analysis;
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
 * do not exercise the language and hand-written cases are needed. The report is written to
 * {@code target/golden-coverage.txt}; the test itself always passes.
 */
class GoldenCoverageReport {

    @Test
    void report() throws IOException {
        Map<String, Integer> words = new TreeMap<>();
        Map<String, Integer> kinds = new TreeMap<>();
        int programs = 0;
        int constructs = Cases.constructs().size();
        List<Cases.Golden> all = new ArrayList<>(Cases.golden());
        all.addAll(Cases.constructs());
        for (Cases.Golden g : all) {
            SourceSet sources = g.sources();
            programs++;
            for (SourceSet.Unit u : sources.units()) {
                Lexer lexer = new Lexer(new SourceText(g.id() + "/" + u.name(), u.text()), new Diagnostics());
                for (Token t = lexer.next(); !t.is(TokenKind.EOF); t = lexer.next()) {
                    if (t.kind().isReserved()) {
                        words.merge(t.kind().name(), 1, Integer::sum);
                    }
                }
            }
            FrontEnd front = new FrontEnd(sources);
            ParseResult r = front.parse(StartSymbol.MODULE);
            if (r.hasErrors()) {
                continue;
            }
            Analysis a = InterpEngine.analyze(front, r, TestData.profile(g.profile()));
            if (a.hasErrors()) {
                continue;
            }
            for (BModule m : a.modules()) {
                walk(m, kinds);
            }
        }
        List<String> lines = new ArrayList<>();
        lines.add("# Golden programs: " + (programs - constructs) + ", construct cases: " + constructs);
        lines.add("");
        lines.add("# Reserved words used (occurrences)");
        words.forEach((k, v) -> lines.add(k + "\t" + v));
        lines.add("");
        lines.add("# Reserved words (not only reserved for the future) that no golden program uses");
        for (TokenKind k : TokenKind.values()) {
            if (k.isReserved() && !k.isFutureReserved() && !words.containsKey(k.name())) {
                lines.add(k.name());
            }
        }
        lines.add("");
        lines.add("# Statements, formulas and intrinsic functions of the bound trees (occurrences)");
        kinds.forEach((k, v) -> lines.add(k + "\t" + v));
        Path out = TestData.source().resolve("target").resolve("golden-coverage.txt");
        Files.createDirectories(out.getParent());
        Files.write(out, lines, StandardCharsets.UTF_8);
    }

    /** Counts the statement and formula records below {@code node}, following record components and lists. */
    private static void walk(Object node, Map<String, Integer> kinds) {
        if (node instanceof Collection<?> c) {
            c.forEach(x -> walk(x, kinds));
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
                walk(rc.getAccessor().invoke(node), kinds);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
