package org.j73.suites;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.j73.corpus.Tsv;
import org.j73.spi.CheckLevel;
import org.j73.spi.CheckResult;
import org.j73.spi.J73Engine;
import org.j73.spi.SourceSet;
import org.j73.spi.StartSymbol;
import org.j73.testing.EngineSuite;
import org.j73.testing.TestData;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;

/**
 * Compile-time conformance cases ({@code accept/expected.tsv}): small programs written for the
 * clauses of MIL-STD-1589C, which must be accepted, or rejected with errors on the given lines.
 *
 * <p>Columns: {@code case} (path below {@code accept/}), {@code start}, {@code expected}
 * ({@code accept} or {@code reject}), {@code lines} (the lines with errors, separated by
 * {@code ,}; {@code -} if not checked), {@code clauses} (ids from {@code spec/clauses.tsv}),
 * {@code profile}, {@code note}. Every row counts as reviewed.
 */
class AcceptTest {

    record AcceptCase(String id, Map<String, String> row) implements EngineSuite.Case {}

    @TestFactory
    Stream<DynamicNode> conformance() throws IOException {
        Tsv table = Tsv.read(TestData.root().resolve("accept/expected.tsv"));
        List<AcceptCase> cases = table.rows().stream().map(r -> new AcceptCase(r.get("case"), r)).toList();
        return EngineSuite.of("accept", J73Engine.Capability.CHECK, cases, (engine, c) -> {
            String text = Files.readString(TestData.root().resolve("accept").resolve(c.id()), StandardCharsets.UTF_8);
            boolean accept = c.row().get("expected").equals("accept");
            CheckLevel level = EngineSuite.level(engine, CheckLevel.SEMANTICS, !accept,
                    c.row().getOrDefault("flags", ""));
            List<SourceSet.Unit> units = new ArrayList<>();
            units.add(new SourceSet.Unit(c.id(), text));
            for (String u : c.row().get("units").split("\\s+")) {
                if (!u.isEmpty()) {
                    Path file = TestData.root().resolve("accept").resolve(u);
                    units.add(new SourceSet.Unit(file.getFileName().toString(),
                            Files.readString(file, StandardCharsets.UTF_8)));
                }
            }
            CheckResult r = engine.check(new SourceSet(units), StartSymbol.valueOf(c.row().get("start")),
                    level, TestData.profile(c.row().get("profile")));
            if (r.accepted() != accept) {
                return accept ? "rejected: " + r.diagnostics() : "accepted, expected errors";
            }
            String lines = c.row().get("lines");
            if (!accept && !lines.equals("-")) {
                List<Integer> expected = Arrays.stream(lines.split(",")).map(String::strip).map(Integer::parseInt)
                        .sorted().toList();
                if (!expected.equals(r.errorLines())) {
                    return "errors on lines " + r.errorLines() + ", expected " + expected + ": " + r.diagnostics();
                }
            }
            return null;
        });
    }
}
