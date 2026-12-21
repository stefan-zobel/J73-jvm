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

import org.j73.corpus.Docs;
import org.j73.corpus.Extract;
import org.j73.corpus.Grammar;
import org.j73.testing.TestData;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Checks the extracted syntax equations ({@code docs/grammar-1589C.bnf}) against the transcription
 * and the list of misprints in {@code docs/grammar-notes.md}.
 */
class GrammarTest {

    private static Grammar grammar;

    @BeforeAll
    static void read() throws IOException {
        assumeTrue(Docs.present(TestData.docs()), "transcribed documents not found in " + TestData.docs());
        grammar = Grammar.read(TestData.docs());
    }

    @Test
    void extractIsCurrent() throws IOException {
        Path file = Extract.grammarFile(TestData.root());
        String text = Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
        assertEquals(grammar.render(), text, file + " is out of date; run scripts/extract.ps1");
    }

    @Test
    void everyMisprintIsListed() throws IOException {
        Set<String> listedUndefined = new TreeSet<>();
        Set<String> listedUnclosed = new TreeSet<>();
        for (List<String> row : notesTable("Kind")) {
            String printed = row.get(1).replace("`", "").strip();
            switch (row.get(0)) {
                case "undefined" -> listedUndefined.add(printed.substring(1, printed.length() - 1));
                case "unclosed" -> listedUnclosed.add(printed);
                default -> throw new AssertionError("unknown kind in grammar-notes.md: " + row);
            }
        }
        assertEquals(listedUndefined, grammar.undefined(), "undefined non-terminals");
        assertEquals(listedUnclosed, grammar.unclosed(), "unclosed non-terminal brackets");
    }

    @Test
    void everyUnreachedEquationIsListed() throws IOException {
        Set<String> listed = new TreeSet<>();
        for (List<String> row : notesTable("Non-terminal")) {
            String n = row.get(0).replace("`", "").strip();
            listed.add(n.substring(1, n.length() - 1));
        }
        assertEquals(listed, new TreeSet<>(grammar.unreferenced()), "equations not referenced");
    }

    @Test
    void sizeIsPlausible() {
        // 1589C has about 400 equations; a much smaller number means blocks were lost
        int n = grammar.productions().size();
        assertEquals(true, n > 380 && n < 420, "number of productions: " + n);
    }

    /** The rows of the table in grammar-notes.md whose first header cell is {@code first}. */
    private static List<List<String>> notesTable(String first) throws IOException {
        Path notes = Extract.grammarFile(TestData.root()).resolveSibling("grammar-notes.md");
        List<String> lines = Files.readAllLines(notes, StandardCharsets.UTF_8);
        for (int i = 0; i + 1 < lines.size(); i++) {
            if (lines.get(i).startsWith("| " + first + " |")) {
                int j = i + 2;
                List<List<String>> rows = new java.util.ArrayList<>();
                while (j < lines.size() && lines.get(j).startsWith("|")) {
                    String l = lines.get(j).strip();
                    rows.add(List.of(l.substring(1, l.length() - 1).split("\\|")).stream()
                            .map(String::strip).toList());
                    j++;
                }
                return rows;
            }
        }
        throw new AssertionError("no table starting with '" + first + "' in " + notes);
    }
}
