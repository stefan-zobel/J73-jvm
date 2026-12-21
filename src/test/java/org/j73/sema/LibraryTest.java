package org.j73.sema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.j73.engine.InterpEngine;
import org.j73.parse.SystemLibrary;
import org.j73.spi.CheckLevel;
import org.j73.spi.CheckResult;
import org.j73.spi.SourceSet;
import org.j73.spi.StartSymbol;
import org.j73.testing.Cases;
import org.j73.testing.TestData;
import org.junit.jupiter.api.Test;

/**
 * The supplied compools (docs/runtime-io.md) are correct J73 under every profile, and the golden
 * programs, which use them, pass the semantic analysis under their own profile and the 16-bit
 * profiles (unless the note of the case says that it runs under one profile only).
 */
class LibraryTest {

    private final InterpEngine engine = new InterpEngine();

    @Test
    void compoolsAreCorrect() throws IOException {
        List<String> problems = new ArrayList<>();
        for (String name : SystemLibrary.NAMES) {
            String text = SystemLibrary.text(name);
            assertNotNull(text, name);
            for (String profile : TestData.profileNames()) {
                CheckResult r = engine.check(SourceSet.of(name, text), StartSymbol.MODULE, CheckLevel.SEMANTICS,
                        TestData.profile(profile));
                if (!r.accepted()) {
                    problems.add(name + " [" + profile + "]: " + r.diagnostics());
                }
            }
        }
        assertEquals(List.of(), problems);
    }

    @Test
    void compoolIsFoundByName() {
        assertNotNull(SystemLibrary.text("j73io.jov"));
        assertEquals(null, SystemLibrary.text("NOSUCH"));
    }

    @Test
    void goldenProgramsPassTheSemanticAnalysis() throws IOException {
        List<Cases.Golden> golden = Cases.golden();
        assertFalse(golden.isEmpty());
        List<String> problems = new ArrayList<>();
        for (Cases.Golden g : golden) {
            // the profile of the case, and the 16-bit machines (MAXINTSIZE 31), unless the case needs more
            List<String> profiles = new ArrayList<>(List.of(g.profile()));
            if (!String.valueOf(g.meta().get("note")).contains("only")) {
                profiles.addAll(List.of("mil1750a", "pm16"));
            }
            for (String profile : profiles) {
                CheckResult r = engine.check(g.sources(), StartSymbol.MODULE, CheckLevel.SEMANTICS,
                        TestData.profile(profile));
                if (!r.accepted()) {
                    problems.add(g.id() + " [" + profile + "]: " + r.diagnostics());
                }
            }
        }
        assertEquals(List.of(), problems);
    }

    @Test
    void wrongCallsAreRejected() throws IOException {
        String text = """
                START !COMPOOL ('J73IO');
                PROGRAM BADIO;
                BEGIN
                  ITEM LINE C 80;
                  ITEM FX A 10,5;
                  ITEM SINGLE F;
                  PUTI(SYSOUT, LINE, 0);
                  PUTF(SYSOUT, FX, 8, 2);
                  PUTA(SYSOUT, 'x');
                  IF FSTAT(SYSIN) = 3;
                    STOP;
                  GETD(SYSIN : SINGLE);
                  GETF(SYSIN : SINGLE);
                END
                TERM
                """;
        CheckResult r = engine.check(SourceSet.of("bad.jov", text), StartSymbol.MODULE, CheckLevel.SEMANTICS,
                TestData.profile("j73-32"));
        assertEquals(List.of(7, 8, 9, 10, 12), r.errorLines());
        assertTrue(r.diagnostics().toString().contains("7.0"));
    }
}
