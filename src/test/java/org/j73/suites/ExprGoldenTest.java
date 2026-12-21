package org.j73.suites;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.j73.corpus.Tsv;
import org.j73.spi.EvalResult;
import org.j73.spi.J73Engine;
import org.j73.spi.Profile;
import org.j73.testing.Cases;
import org.j73.testing.EngineSuite;
import org.j73.testing.TestData;
import org.j73.testing.Values;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;

/**
 * Evaluates the formulas of the result tables of the documents ({@code expr/expr.tsv}) in the
 * scope of their declarations and compares value and type with the documents.
 */
class ExprGoldenTest {

    record ExprCase(String id, Map<String, String> row) implements EngineSuite.Case {
        @Override
        public String displayName() {
            return id + ": " + row.get("formula");
        }
    }

    @TestFactory
    Stream<DynamicNode> resultTables() throws IOException {
        Tsv table = Tsv.read(TestData.root().resolve("expr/expr.tsv"));
        Map<String, String> docFiles = new HashMap<>();
        for (Map<String, String> r : Tsv.read(TestData.root().resolve("doc/cases.tsv")).rows()) {
            docFiles.put(r.get("id"), r.get("file"));
        }
        List<ExprCase> cases = Cases.runnable(table).stream().filter(r -> !r.get("value").isEmpty())
                .map(r -> new ExprCase(r.get("id"), r)).toList();
        return EngineSuite.of("expr", J73Engine.Capability.EVALUATE, cases, (engine, c) -> {
            String decls = "";
            String declId = c.row().get("decls");
            if (!declId.isEmpty()) {
                decls = Files.readString(TestData.root().resolve("doc").resolve(docFiles.get(declId)),
                        StandardCharsets.UTF_8);
            }
            Profile profile = TestData.profile(c.row().get("profile"));
            EvalResult r = engine.evaluate(decls, c.row().get("formula"), profile);
            if (!Values.valueMatches(c.row().get("value"), r.value())) {
                return "value " + r.value() + ", expected " + c.row().get("value") + " " + r.diagnostics();
            }
            if (!Values.typeMatches(c.row().get("type"), r.type(), profile)) {
                return "type " + r.type() + ", expected " + c.row().get("type");
            }
            return null;
        });
    }
}
