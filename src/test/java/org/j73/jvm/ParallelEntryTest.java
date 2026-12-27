package org.j73.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import org.j73.engine.InterpEngine;
import org.j73.spi.J73Engine;
import org.j73.spi.Profile;
import org.j73.spi.RunResult;
import org.j73.spi.SourceSet;
import org.j73.testing.TestData;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Entries of a parallel table with several words per entry as a whole (4.1). Their words lie apart:
 * the first words of all entries come before the second word of any (2.1.2.2).
 */
class ParallelEntryTest {

    private static final String SHOW = """
              PROC SHOW;
                BEGIN
                FOR I : 1 BY 1 WHILE I <= 4;
                  BEGIN
                  PUTI(SYSOUT, NUM(I), 4);
                  PUTF(SYSOUT, (* F *)(REAL(I)), 6, 1);
                  PUTA(SYSOUT, ' ', 1);
                  PUTA(SYSOUT, CH(I), 2);
                  PUTA(SYSOUT, ' ', 1);
                  PUTB(SYSOUT, MASK(I), 1, 9);
                  ENDREC(SYSOUT);
                  END
                END
            """;

    private static final String FILL = """
              FOR I : 1 BY 1 WHILE I <= 4;
                BEGIN
                NUM(I) = I;
                MASK(I) = (* B 9 *)(I);
                END
              REAL(1) = 0.5; REAL(2) = 1.0; REAL(3) = 1.5; REAL(4) = 2.0;
              CH(1) = 'AA'; CH(2) = 'BB'; CH(3) = 'CC'; CH(4) = 'DD';
            """;

    private static final String ONE = "   1   0.5 AA 000000001\n";
    private static final String TWO = "   2   1.0 BB 000000010\n";
    private static final String THREE = "   3   1.5 CC 000000011\n";
    private static final String FOUR = "   4   2.0 DD 000000100\n";

    /** @param extra declarations, for example one that keeps the table in the word memory */
    private static String program(String extra, String statements) {
        return "START !COMPOOL ('J73IO');\nPROGRAM PARALL;\nBEGIN\n" + """
              TABLE TT (1:4) PARALLEL;
                BEGIN
                ITEM NUM S 15;
                ITEM REAL A 6, 8;
                ITEM CH C 2;
                ITEM MASK B 9;
                END
              ITEM KK S 15 = 2;
            """ + extra + FILL + statements + "  SHOW;\n" + SHOW + "END\nTERM\n";
    }

    private static final String MOVES = """
              TT(1) = TT(KK + 1);
              TT(4), TT(KK) = TT(KK);
            """;

    private static final String IN_STORAGE = "  ITEM PP P;\n";

    private static RunResult run(J73Engine engine, String text, String profile) throws IOException {
        Profile p = TestData.profile(profile);
        return engine.run(SourceSet.of("parallel.jov", text), "", List.of(), p, Duration.ofMinutes(1));
    }

    private static String output(RunResult r) {
        return (r.stdout() + r.stderr()).replace("\r\n", "\n");
    }

    private static void expect(String text, String profile, String expected) throws IOException {
        for (J73Engine engine : List.of(new InterpEngine(), new JvmEngine())) {
            RunResult r = run(engine, text, profile);
            assertEquals(expected, output(r), engine.name() + " " + profile + " " + r.diagnostics());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"j73-32", "j73-64", "mil1750a", "pm16", "tiny16"})
    void entriesOfATable(String profile) throws IOException {
        expect(program("", MOVES), profile, THREE + TWO + THREE + TWO);
    }

    @ParameterizedTest
    @ValueSource(strings = {"j73-32", "j73-64", "mil1750a", "pm16", "tiny16"})
    void entriesOfATableInStorage(String profile) throws IOException {
        expect(program(IN_STORAGE, "  PP = LOC(TT);\n" + MOVES), profile, THREE + TWO + THREE + TWO);
    }

    /** An entry reached through a pointer, and one of a table with two dimensions. */
    @ParameterizedTest
    @ValueSource(strings = {"j73-32", "j73-64", "mil1750a", "pm16", "tiny16"})
    void pointersAndDimensions(String profile) throws IOException {
        expect("""
                START !COMPOOL ('J73IO');
                PROGRAM PARALL;
                BEGIN
                  TYPE PAIRS TABLE (1:2, 0:2) PARALLEL;
                    BEGIN
                    ITEM LEFT S 15;
                    ITEM RIGHT C 2;
                    END
                  TABLE AA PAIRS;
                  TABLE BB PAIRS;
                  ITEM PA P PAIRS;
                  ITEM PB P PAIRS;
                  PA = LOC(AA);
                  PB = LOC(BB);
                  FOR I : 1 BY 1 WHILE I <= 2;
                    FOR J : 0 BY 1 WHILE J <= 2;
                      BEGIN
                      LEFT(I, J) @ PA = 10 * I + J;
                      RIGHT(I, J) @ PA = 'aa';
                      LEFT(I, J) @ PB = 0;
                      RIGHT(I, J) @ PB = 'bb';
                      END
                  RIGHT(2, 1) @ PA = 'xy';
                  BB(1, 2) = AA(2, 1);
                  @PB(2, 0) = @PA(1, 1);
                  FOR I : 1 BY 1 WHILE I <= 2;
                    BEGIN
                    FOR J : 0 BY 1 WHILE J <= 2;
                      BEGIN
                      PUTI(SYSOUT, LEFT(I, J) @ PB, 4);
                      PUTA(SYSOUT, RIGHT(I, J) @ PB, 2);
                      END
                    ENDREC(SYSOUT);
                    END
                END
                TERM
                """, profile, "   0bb   0bb  21xy\n  11aa   0bb   0bb\n");
    }

    /** An entry and a table that is a single entry, whose words follow each other. */
    private static final String SINGLE = """
            START !COMPOOL ('J73IO');
            PROGRAM PARALL;
            BEGIN
              TABLE TT (1:3) PARALLEL;
                BEGIN
                ITEM NUM S 15 = 1, 2, 3;
                ITEM CH C 2 = 'AA', 'BB', 'CC';
                END
              TABLE ONE;
                BEGIN
                ITEM ONUM S 15;
                ITEM OCH C 2;
                END
              ITEM KK S 15 = 2;
              ITEM PP P;
              PP = LOC(TT);
              PP = LOC(ONE);
              ONE = TT(KK);
              PUTI(SYSOUT, ONUM, 4); PUTA(SYSOUT, OCH, 2); ENDREC(SYSOUT);
              OCH = 'zz';
              TT(3) = ONE;
              FOR I : 1 BY 1 WHILE I <= 3;
                BEGIN
                PUTI(SYSOUT, NUM(I), 4); PUTA(SYSOUT, CH(I), 2); ENDREC(SYSOUT);
                END
            END
            TERM
            """;

    @ParameterizedTest
    @ValueSource(strings = {"j73-32", "j73-64", "mil1750a", "pm16", "tiny16"})
    void anEntryAndASingleEntry(String profile) throws IOException {
        expect(SINGLE, profile, "   2BB\n   1AA\n   2BB\n   2zz\n");
    }

    private static final String PARAMETERS = """
            START !COMPOOL ('J73IO');
            PROGRAM PARALL;
            BEGIN
              TABLE TT (1:3) PARALLEL;
                BEGIN
                ITEM NUM S 15 = 1, 2, 3;
                ITEM CH C 2 = 'AA', 'BB', 'CC';
                END
              TABLE ONE;
                BEGIN
                ITEM ONUM S 15;
                ITEM OCH C 2;
                END
              ITEM KK S 15 = 2;
              ONE = TT(KK);
              PUTI(SYSOUT, ONUM, 4); PUTA(SYSOUT, OCH, 2); ENDREC(SYSOUT);
              OCH = 'zz';
              TT(3) = ONE;
              BYV(TT(1));
              BYR(: TT(KK));
              FOR I : 1 BY 1 WHILE I <= 3;
                BEGIN
                PUTI(SYSOUT, NUM(I), 4); PUTA(SYSOUT, CH(I), 2); ENDREC(SYSOUT);
                END
              PROC BYV(BYVAL FF);
                BEGIN
                TABLE FF;
                  BEGIN
                  ITEM FNUM S 15;
                  ITEM FCH C 2;
                  END
                PUTI(SYSOUT, FNUM, 4); PUTA(SYSOUT, FCH, 2); ENDREC(SYSOUT);
                FNUM = 99;
                END
              PROC BYR(: BYVAL GG);
                BEGIN
                TABLE GG;
                  BEGIN
                  ITEM GNUM S 15;
                  ITEM GCH C 2;
                  END
                GNUM = GNUM + 40;
                GCH = 'gg';
                END
            END
            TERM
            """;

    /** By value and by value-result; the compiler leaves an entry as an actual parameter to the interpreter. */
    @ParameterizedTest
    @ValueSource(strings = {"j73-32", "j73-64", "mil1750a", "pm16", "tiny16"})
    void actualParameters(String profile) throws IOException {
        assertEquals("   2BB\n   1AA\n   1AA\n  42gg\n   2zz\n", output(run(new InterpEngine(), PARAMETERS, profile)));
        RunResult byReference = run(new InterpEngine(), PARAMETERS.replace("BYVAL FF", "FF"), profile);
        assertTrue(output(byReference).contains("an entry of a parallel table does not occupy consecutive words"),
                output(byReference));
        assertEquals(70, byReference.exitStatus());
        RunResult compiled = run(new JvmEngine(), PARAMETERS, profile);
        assertTrue(compiled.diagnostics().stream().anyMatch(d -> d.message().startsWith(JvmEngine.NOT_SUPPORTED)),
                compiled.diagnostics() + output(compiled));
    }

    /** REP is prohibited for an entry of a parallel table (7.0), also for one that a pointer designates. */
    @ParameterizedTest
    @ValueSource(strings = {"j73-32", "j73-64", "mil1750a", "pm16", "tiny16"})
    void noRepresentationOfAnEntry(String profile) throws IOException {
        String text = """
                START PROGRAM PARALL;
                BEGIN
                  TYPE PAIRS TABLE (1:2) PARALLEL;
                    BEGIN
                    ITEM LEFT S 15;
                    ITEM RIGHT S 15;
                    END
                  TABLE AA PAIRS;
                  ITEM PA P PAIRS;
                  ITEM BB B 16;
                  PA = LOC(AA);
                  BB = REP(%s);
                END
                TERM
                """;
        for (String entry : List.of("AA(1)", "@PA(1)")) {
            RunResult r = run(new InterpEngine(), text.formatted(entry), profile);
            assertTrue(r.diagnostics().stream().anyMatch(d -> d.message().contains("REP cannot be applied to an entry")),
                    entry + r.diagnostics());
        }
    }
}
