package org.j73.suites;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.j73.corpus.Tsv;
import org.j73.spi.CheckLevel;
import org.j73.spi.CheckResult;
import org.j73.spi.J73Engine;
import org.j73.spi.SourceSet;
import org.j73.spi.StartSymbol;
import org.j73.testing.Cases;
import org.j73.testing.EngineSuite;
import org.j73.testing.TestData;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;

/**
 * Checks the examples of the documents ({@code doc/cases.tsv}): each must be accepted or rejected
 * as stated, when parsed from its start symbol. Cases with the flag {@code open} use names that
 * are declared elsewhere in the document; they are only parsed ({@link CheckLevel#SYNTAX}).
 */
class DocExampleTest {

    /** Passed and failed cases by start symbol (as written, with ?) and status. */
    private static final java.util.Map<String, int[]> TALLY = new java.util.concurrent.ConcurrentSkipListMap<>();

    @org.junit.jupiter.api.AfterAll
    static void writeTally() throws IOException {
        if (TALLY.isEmpty()) {
            return;
        }
        List<String> lines = new java.util.ArrayList<>();
        lines.add("start\tstatus\tpassed\tfailed");
        TALLY.forEach((k, v) -> lines.add(k + "\t" + v[0] + "\t" + v[1]));
        Files.write(TestData.reports().resolve("doc-by-start-report.txt"), lines, StandardCharsets.UTF_8);
    }

    record DocCase(String id, String section, Map<String, String> row) implements EngineSuite.Case {
        @Override
        public String displayName() {
            return id + " (" + row.get("source") + ")";
        }
    }

    @TestFactory
    Stream<DynamicNode> documentExamples() throws IOException {
        Tsv table = Tsv.read(TestData.root().resolve("doc/cases.tsv"));
        List<DocCase> cases = Cases.runnable(table).stream()
                .filter(r -> !Cases.plain(r.get("start")).equals("none"))
                .filter(r -> !Cases.plain(r.get("expect")).equals("none"))
                .filter(r -> !List.of(r.get("flags").split(",")).contains("differs-1589C"))
                .map(r -> new DocCase(r.get("id"), r.get("section"), r)).toList();
        return EngineSuite.of("doc", J73Engine.Capability.CHECK, cases, (engine, c) -> {
            String text = Files.readString(TestData.root().resolve("doc").resolve(c.row().get("file")),
                    StandardCharsets.UTF_8);
            StartSymbol start = StartSymbol.valueOf(Cases.plain(c.row().get("start")));
            boolean accept = Cases.plain(c.row().get("expect")).equals("accept");
            CheckLevel wanted = List.of(c.row().get("flags").split(",")).contains("open")
                    ? CheckLevel.SYNTAX : CheckLevel.SEMANTICS;
            CheckLevel level = EngineSuite.level(engine, wanted, !accept, c.row().get("flags"));
            CheckResult result = engine.check(SourceSet.of(c.id() + ".jov", text), start, level,
                    TestData.profile(c.row().get("profile")));
            String key = c.row().get("start") + "\t" + c.row().get("status");
            TALLY.computeIfAbsent(key, k -> new int[2])[result.accepted() == accept ? 0 : 1]++;
            if (result.accepted() == accept) {
                return null;
            }
            return accept ? "rejected: " + result.diagnostics() : "accepted, but the document says it is illegal";
        });
    }
}
