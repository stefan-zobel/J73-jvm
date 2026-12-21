package org.j73.suites;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.j73.corpus.Tsv;
import org.j73.spi.J73Engine;
import org.j73.spi.LayoutResult;
import org.j73.testing.Cases;
import org.j73.testing.EngineSuite;
import org.j73.testing.TestData;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;

/**
 * Compares storage layouts ({@code layout/layout.tsv}) with the documents.
 *
 * <p>Columns: {@code id}, {@code decls} (a doc case id), {@code name}, {@code profile},
 * {@code bitsize} and {@code words} (empty: not checked), {@code items} (empty, or
 * {@code NAME@word.bit:bits} separated by {@code ;}), {@code status}, {@code source}, {@code note}.
 */
class LayoutTest {

    record LayoutCase(String id, Map<String, String> row) implements EngineSuite.Case {}

    @TestFactory
    Stream<DynamicNode> storageLayouts() throws IOException {
        Tsv table = Tsv.read(TestData.root().resolve("layout/layout.tsv"));
        Map<String, String> docFiles = new HashMap<>();
        for (Map<String, String> r : Tsv.read(TestData.root().resolve("doc/cases.tsv")).rows()) {
            docFiles.put(r.get("id"), r.get("file"));
        }
        List<LayoutCase> cases = Cases.runnable(table).stream().map(r -> new LayoutCase(r.get("id"), r)).toList();
        return EngineSuite.of("layout", J73Engine.Capability.LAYOUT, cases, (engine, c) -> {
            String decls = Files.readString(TestData.root().resolve("doc").resolve(docFiles.get(c.row().get("decls"))),
                    StandardCharsets.UTF_8);
            LayoutResult r = engine.layout(decls, c.row().get("name"), TestData.profile(c.row().get("profile")));
            String bitsize = c.row().get("bitsize");
            if (!bitsize.isEmpty() && Long.parseLong(bitsize) != r.bitSize()) {
                return "BITSIZE " + r.bitSize() + ", expected " + bitsize;
            }
            String words = c.row().get("words");
            if (!words.isEmpty() && Long.parseLong(words) != r.words()) {
                return "words " + r.words() + ", expected " + words;
            }
            String items = c.row().get("items");
            if (!items.isEmpty()) {
                String actual = r.items().stream()
                        .map(i -> i.name() + "@" + i.word() + "." + i.bit() + ":" + i.bits())
                        .collect(Collectors.joining(";"));
                if (!actual.equals(items.replace(" ", ""))) {
                    return "items " + actual + ", expected " + items;
                }
            }
            return null;
        });
    }
}
