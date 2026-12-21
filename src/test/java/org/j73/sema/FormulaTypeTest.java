package org.j73.sema;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.j73.corpus.Tsv;
import org.j73.engine.InterpEngine;
import org.j73.parse.FrontEnd;
import org.j73.parse.ParseResult;
import org.j73.sema.bound.BFormula;
import org.j73.spi.Profile;
import org.j73.spi.SourceSet;
import org.j73.spi.StartSymbol;
import org.j73.testing.Cases;
import org.j73.testing.TestData;
import org.j73.testing.Values;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * The type of each formula of the documents' result tables ({@code expr/expr.tsv}) and of the
 * workbook's formula exercises, as the semantic analysis determines it (1589C 5, 6, 7). Where the
 * formula is known at compile time (5.0), its value is compared too; other values need the
 * interpreter.
 */
class FormulaTypeTest {

    private record Case(String id, String declarations, String formula, String value, String type, String profile) {}

    private static List<Case> cases() throws IOException {
        Map<String, String> files = new HashMap<>();
        for (Map<String, String> r : Tsv.read(TestData.root().resolve("doc/cases.tsv")).rows()) {
            files.put(r.get("id"), r.get("file"));
        }
        List<Case> out = new ArrayList<>();
        for (Map<String, String> r : Cases.runnable(Tsv.read(TestData.root().resolve("expr/expr.tsv")))) {
            out.add(new Case(r.get("id"), docTexts(files, r.get("decls")), r.get("formula"), r.get("value"),
                    r.get("type"), r.get("profile")));
        }
        for (Map<String, String> r : Cases.runnable(Tsv.read(TestData.root().resolve("workbook/exercises.tsv")))) {
            if (!r.get("kind").equals("expr") || r.get("flags").contains("differs-1589C")) {
                continue;
            }
            String in = r.get("input");
            if (in.startsWith("@")) {
                in = docTexts(files, in.substring(1).strip());
            }
            out.add(new Case(r.get("id"), docTexts(files, r.get("decls")), in, r.get("expect"), r.get("type"),
                    r.get("profile")));
        }
        return out;
    }

    private static String docTexts(Map<String, String> files, String ids) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (String id : ids.split("\\s+")) {
            if (!id.isEmpty()) {
                sb.append(Files.readString(TestData.root().resolve("doc").resolve(files.get(id)),
                        StandardCharsets.UTF_8)).append('\n');
            }
        }
        return sb.toString();
    }

    @TestFactory
    Stream<DynamicTest> types() throws IOException {
        return cases().stream().map(c -> DynamicTest.dynamicTest(c.id() + ": " + c.formula().strip(), () -> {
            Profile profile = TestData.profile(c.profile());
            String text = c.declarations() + c.formula();
            FrontEnd front = new FrontEnd(SourceSet.of(c.id() + ".jov", text));
            ParseResult r = front.parse(StartSymbol.FORMULA);
            assertTrue(!r.hasErrors(), () -> "syntax errors: " + r.diagnostics());
            Analysis a = InterpEngine.analyze(front, r, profile);
            assertTrue(!a.hasErrors(), () -> "semantic errors: " + a.diagnostics());
            BFormula f = a.formula();
            if (!Values.typeMatches(c.type(), f.type().toString(), profile)) {
                fail("type " + f.type() + ", expected " + c.type());
            }
            if (f.value() != null && !c.value().isEmpty() && !Values.valueMatches(c.value(), f.value().toString())) {
                fail("compile-time value " + f.value() + ", expected " + c.value());
            }
        }));
    }
}
