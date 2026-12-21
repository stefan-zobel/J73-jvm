package org.j73.suites;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.j73.corpus.Docs;
import org.j73.corpus.Grammar;
import org.j73.testing.TestData;
import org.junit.jupiter.api.Test;

/**
 * Every syntax equation of MIL-STD-1589C is implemented somewhere: the front end names each one
 * with a {@code @production} tag in the documentation of the method that recognizes it.
 */
class GrammarCoverageTest {

    private static final Pattern TAG = Pattern.compile("@production\\s+([a-z][a-z0-9$'-]*)");

    private static Set<String> tags() throws IOException {
        Set<String> tags = new TreeSet<>();
        Path main = TestData.source().resolve("src/main/java");
        try (Stream<Path> files = Files.walk(main)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                Matcher m = TAG.matcher(Files.readString(f, StandardCharsets.UTF_8));
                while (m.find()) {
                    tags.add(m.group(1));
                }
            }
        }
        return tags;
    }

    @Test
    void everyProductionIsImplemented() throws IOException {
        assumeTrue(Docs.present(TestData.docs()), "transcribed documents not found in " + TestData.docs());
        Set<String> missing = new TreeSet<>(Grammar.read(TestData.docs()).productions().keySet());
        missing.removeAll(tags());
        assertEquals(Set.of(), missing, "productions without an @production tag in src/main/java");
    }

    @Test
    void everyTagNamesAProduction() throws IOException {
        assumeTrue(Docs.present(TestData.docs()), "transcribed documents not found in " + TestData.docs());
        Set<String> unknown = tags();
        unknown.removeAll(Grammar.read(TestData.docs()).productions().keySet());
        assertEquals(List.of(), List.copyOf(unknown), "@production tags that name no production");
    }
}
