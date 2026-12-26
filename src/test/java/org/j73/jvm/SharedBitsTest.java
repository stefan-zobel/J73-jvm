package org.j73.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.j73.engine.InterpEngine;
import org.j73.spi.J73Engine;
import org.j73.spi.Profile;
import org.j73.spi.RunResult;
import org.j73.spi.SourceSet;
import org.j73.testing.TestData;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Items of a specified table that occupy the same bits (2.1.2.4): a value stored in one of them
 * changes the others. The items share bits within an entry, or, in a table with variable-length
 * entries, with the items of later entries.
 */
class SharedBitsTest {

    /** The names of the items, to give them a prefix. */
    private static final String NAMES = "(WHOLE|HIGH|LOW|MIDDLE|LETTER)";

    private static final String ITEMS = """
                BEGIN
                ITEM WHOLE B 16 POS (0, 0);
                ITEM HIGH U 8 POS (0, 0);
                ITEM LOW U 8 POS (8, 0);
                ITEM MIDDLE B 8 POS (4, 0);
                ITEM LETTER C 1 POS (0, 0);
                END
            """;

    /** Bits, integers, characters and items that overlap in part. */
    private static final String FIXED_ENTRIES = """
            START !COMPOOL ('J73IO');
            PROGRAM SHARED;
            BEGIN
              TABLE TT (0:2) W 1;
            """ + ITEMS + """
              WHOLE(0) = 4B'1234';
              PUTI(SYSOUT, HIGH(0), 0); ENDREC(SYSOUT);
              PUTI(SYSOUT, LOW(0), 0); ENDREC(SYSOUT);
              PUTB(SYSOUT, MIDDLE(0), 4, 0); ENDREC(SYSOUT);
              LETTER(1) = 'A';
              LOW(1) = 255;
              PUTI(SYSOUT, HIGH(1), 0); ENDREC(SYSOUT);
              PUTB(SYSOUT, WHOLE(1), 4, 0); ENDREC(SYSOUT);
              MIDDLE(1) = 4B'00';
              PUTB(SYSOUT, WHOLE(1), 4, 0); ENDREC(SYSOUT);
              PUTB(SYSOUT, WHOLE(2), 4, 0); ENDREC(SYSOUT);
            END
            TERM
            """;

    /** Item N1 of an entry is item N0 of the next entry, N2 that of the entry after the next. */
    private static final String VARIABLE_ENTRIES = """
            START !COMPOOL ('J73IO');
            PROGRAM SHARED;
            BEGIN
              TABLE NEAR (0:5) V;
                BEGIN
                ITEM N0 U 8 POS (0, 0);
                ITEM N1 U 8 POS (0, 1);
                END
              TABLE FAR (0:5) V;
                BEGIN
                ITEM F0 U 8 POS (0, 0);
                ITEM F2 U 8 POS (0, 2);
                END
              TABLE ALONE (0:5) V;
                BEGIN
                ITEM TEXT C 8 POS (0, 0);
                END
              N1(0) = 7;
              F2(1) = 9;
              TEXT(0) = 'ABCDEFGH';
              TEXT(1) = 'IJKLMNOP';
              PUTI(SYSOUT, N0(1), 0); ENDREC(SYSOUT);
              PUTI(SYSOUT, F0(3), 0); ENDREC(SYSOUT);
              IF TEXT(0) = 'ABCDEFGH';
                PUTA(SYSOUT, 'KEPT', 0);
              ELSE
                PUTA(SYSOUT, 'CHANGED', 0);
              ENDREC(SYSOUT);
            END
            TERM
            """;

    /** Tight and parallel tables, and a preset of one of the items (2.1.2.4: only one can be preset). */
    private static final String STRUCTURES = """
            START !COMPOOL ('J73IO');
            PROGRAM SHARED;
            BEGIN
              TABLE TIG (0:3) T 8 W;
                BEGIN
                ITEM TA B 8 POS (0, 0);
                ITEM TB U 4 POS (4, 0);
                END
              TABLE PAR (0:3) PARALLEL W 2;
                BEGIN
                ITEM PA B 16 POS (0, 1);
                ITEM PB U 8 POS (8, 1);
                ITEM PC U 8 POS (0, 0);
                END
              TABLE PRE (0:1) W 1;
                BEGIN
                ITEM RA B 16 POS (0, 0) = 4B'0102', 4B'0304';
                ITEM RB U 8 POS (8, 0);
                END
              TA(1) = 4B'AB';
              TA(2) = 4B'CD';
              TB(3) = 5;
              PUTI(SYSOUT, TB(1), 0); ENDREC(SYSOUT);
              PUTI(SYSOUT, TB(2), 0); ENDREC(SYSOUT);
              PUTB(SYSOUT, TA(3), 4, 0); ENDREC(SYSOUT);
              PA(2) = 4B'1122';
              PC(2) = 3;
              PUTI(SYSOUT, PB(2), 0); ENDREC(SYSOUT);
              PUTI(SYSOUT, RB(0) + RB(1), 0); ENDREC(SYSOUT);
            END
            TERM
            """;

    /** Automatic tables: one for each invocation, and one that a nested subroutine uses. */
    private static final String AUTOMATIC = """
            START !COMPOOL ('J73IO');
            PROGRAM SHARED;
            BEGIN
              PUTI(SYSOUT, SUM(3), 0); ENDREC(SYSOUT);
              PROC SUM REC (NN) S 15;
                BEGIN
                ITEM NN S 15;
                ITEM REST S 15;
                TABLE TT (0:2) W 1;
            """ + ITEMS + """
                HIGH(1) = NN;
                FILL;
                REST = 0;
                IF NN > 0;
                  REST = SUM(NN - 1);
                SUM = REST + LOW(1) + HIGH(1);
                PROC FILL;
                  BEGIN
                  WHOLE(1) = WHOLE(1) OR 4B'000A';
                  END
                END
            END
            TERM
            """;

    /** A copy, tables bound by reference and by value, and an item bound by reference. */
    private static final String FORMALS = """
            START !COMPOOL ('J73IO');
            PROGRAM SHARED;
            BEGIN
              TABLE ONE (0:2) W 1;
            """ + ITEMS + """
              TABLE TWO (0:2) W 1;
            """ + ITEMS.replaceAll(NAMES, "S$1") + """
              WHOLE(1) = 4B'0203';
              CHANGE(: ONE);
              PUTB(SYSOUT, WHOLE(1), 4, 0); ENDREC(SYSOUT);
              KEEP(ONE);
              PUTB(SYSOUT, WHOLE(1), 4, 0); ENDREC(SYSOUT);
              TWO = ONE;
              PUTI(SYSOUT, SLOW(1), 0); ENDREC(SYSOUT);
              PLUS(: LOW(1));
              PUTB(SYSOUT, WHOLE(1), 4, 0); ENDREC(SYSOUT);
              PROC PLUS(: BYREF XX);
                BEGIN
                ITEM XX U 8;
                XX = XX + 1;
                END
              PROC CHANGE(: FF);
                BEGIN
                TABLE FF (0:2) W 1;
            """ + ITEMS.replaceAll(NAMES, "F$1") + """
                FHIGH(1) = 17;
                PUTB(SYSOUT, FWHOLE(1), 4, 0); ENDREC(SYSOUT);
                END
              PROC KEEP(BYVAL GG);
                BEGIN
                TABLE GG (0:2) W 1;
            """ + ITEMS.replaceAll(NAMES, "G$1") + """
                GLOW(1) = 255;
                PUTB(SYSOUT, GWHOLE(1), 4, 0); ENDREC(SYSOUT);
                END
            END
            TERM
            """;

    private static final String POOL = """
            START
            COMPOOL VIEWS;
            BEGIN
            DEF TABLE POOLED (0:2) W 1;
            """ + ITEMS + """
            END
            TERM
            """;

    private static final String USES_POOL = """
            START !COMPOOL ('J73IO'); !COMPOOL ('VIEWS');
            PROGRAM SHARED;
            BEGIN
              HIGH(2) = 1;
              LOW(2) = 2;
              PUTB(SYSOUT, WHOLE(2), 4, 0); ENDREC(SYSOUT);
            END
            TERM
            """;

    /**
     * Formal tables with * dimensions whose items share bits, passed on to another subroutine, with
     * the numbers of entries of the actual tables; the last index is outside the bounds.
     */
    private static final String STAR = """
            START !COMPOOL ('J73IO');
            PROGRAM SHARED;
            BEGIN
              TABLE ONE (0:2) W 1;
            """ + ITEMS + """
              TABLE TWO (1:2, 1:3) W 1;
            """ + ITEMS.replaceAll(NAMES, "S$1") + """
              WHOLE(1) = 4B'0203';
              OUTER(: ONE);
              PUTB(SYSOUT, WHOLE(1), 4, 0); ENDREC(SYSOUT);
              SWHOLE(2, 1) = 4B'0A0B';
              PLANE(TWO);
              PROC OUTER(: OO);
                BEGIN
                TABLE OO (*) W 1;
            """ + ITEMS.replaceAll(NAMES, "O$1") + """
                OLOW(1) = OLOW(1) + 1;
                SHOW(: OO);
                END
              PROC SHOW(: FF);
                BEGIN
                TABLE FF (*) W 1;
            """ + ITEMS.replaceAll(NAMES, "F$1") + """
                FHIGH(1) = 17;
                PUTI(SYSOUT, NENT(FF) + UBOUND(FF, 0) + LBOUND(FF, 0), 0); ENDREC(SYSOUT);
                END
              PROC PLANE(PP);
                BEGIN
                TABLE PP (*, *) W 1;
            """ + ITEMS.replaceAll(NAMES, "P$1") + """
                PUTI(SYSOUT, NENT(PP), 0); ENDREC(SYSOUT);
                PUTI(SYSOUT, PLOW(1, 0) + PHIGH(1, 0), 0); ENDREC(SYSOUT);
                PUTI(SYSOUT, PLOW(1, NENT(PP)), 0); ENDREC(SYSOUT);
                END
            END
            TERM
            """;

    /** A table in the word memory because of LOC, passed to a formal table with * dimensions. */
    private static final String STAR_LOC = """
            START !COMPOOL ('J73IO');
            PROGRAM STARLOC;
            BEGIN
              TABLE ONE (0:2);
                BEGIN
                ITEM AA S 15 = 4, 5, 6;
                ITEM BB S 15;
                END
              TABLE TWO (1:3) S 15 = 7, 8, 9;
              ITEM PP P;
              PP = LOC(ONE);
              PP = LOC(TWO);
              SHOW(ONE);
              PUTI(SYSOUT, TOTAL(TWO), 0); ENDREC(SYSOUT);
              PROC TOTAL(TT) S 15;
                BEGIN
                TABLE TT (*) S 15;
                TOTAL = TT(0) + TT(UBOUND(TT, 0));
                END
              PROC SHOW(FF);
                BEGIN
                TABLE FF (*);
                  BEGIN
                  ITEM FA S 15;
                  ITEM FB S 15;
                  END
                PUTI(SYSOUT, FA(1), 0); ENDREC(SYSOUT);
                PUTI(SYSOUT, UBOUND(FF, 0), 0); ENDREC(SYSOUT);
                END
            END
            TERM
            """;

    /** A table with * dimensions bound by value, and one that a nested subroutine uses: declined. */
    private static final String STAR_VALUE = """
            START !COMPOOL ('J73IO');
            PROGRAM SHARED;
            BEGIN
              TABLE ONE (0:2) W 1;
            """ + ITEMS + """
              WHOLE(1) = 4B'0203';
              SHOW(ONE);
              PROC SHOW(BYVAL FF);
                BEGIN
                TABLE FF (*) W 1;
            """ + ITEMS.replaceAll(NAMES, "F$1") + """
                PUTI(SYSOUT, FLOW(1), 0); ENDREC(SYSOUT);
                END
            END
            TERM
            """;

    private static final String STAR_NESTED = STAR_VALUE.replace("BYVAL ", "")
            .replace("PUTI(SYSOUT, FLOW(1), 0); ENDREC(SYSOUT);",
                    "INNER; PROC INNER; BEGIN PUTI(SYSOUT, FLOW(1), 0); ENDREC(SYSOUT); END");

    private static RunResult run(J73Engine engine, SourceSet set, Profile profile) {
        return engine.run(set, "", List.of(), profile, Duration.ofMinutes(1));
    }

    private static String output(RunResult r) {
        return (r.stdout() + r.stderr()).replace("\r\n", "\n");
    }

    private static void expect(SourceSet set, String profileName, String expected) throws IOException {
        Profile profile = TestData.profile(profileName);
        for (J73Engine engine : List.of(new InterpEngine(), new JvmEngine())) {
            RunResult r = run(engine, set, profile);
            assertEquals(expected, output(r), engine.name() + " " + profileName + " " + r.diagnostics());
        }
    }

    private static void expect(String text, String profileName, String expected) throws IOException {
        expect(SourceSet.of("shared.jov", text), profileName, expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"j73-32", "j73-64", "mil1750a", "pm16", "tiny16"})
    void withinAnEntry(String profile) throws IOException {
        expect(FIXED_ENTRIES, profile, "18\n52\n23\n65\n41FF\n400F\n0\n");
    }

    @ParameterizedTest
    @ValueSource(strings = {"j73-32", "j73-64", "mil1750a", "pm16", "tiny16"})
    void betweenVariableLengthEntries(String profile) throws IOException {
        // a string of eight characters fills one word of 64 bits, but two of 32 and four of 16
        expect(VARIABLE_ENTRIES, profile, "7\n9\n" + (profile.equals("j73-64") ? "KEPT" : "CHANGED") + "\n");
    }

    @ParameterizedTest
    @ValueSource(strings = {"j73-32", "j73-64", "mil1750a", "pm16", "tiny16"})
    void tightParallelAndPresetTables(String profile) throws IOException {
        expect(STRUCTURES, profile, "11\n13\n5\n34\n6\n");
    }

    @ParameterizedTest
    @ValueSource(strings = {"j73-32", "j73-64", "mil1750a", "pm16", "tiny16"})
    void automaticTables(String profile) throws IOException {
        expect(AUTOMATIC, profile, "46\n");
    }

    @ParameterizedTest
    @ValueSource(strings = {"j73-32", "j73-64", "mil1750a", "pm16", "tiny16"})
    void parameters(String profile) throws IOException {
        expect(FORMALS, profile, "1103\n1103\n11FF\n1103\n3\n1104\n");
    }

    @ParameterizedTest
    @ValueSource(strings = {"j73-32", "j73-64", "mil1750a", "pm16", "tiny16"})
    void aTableOfACompool(String profile) throws IOException {
        expect(new SourceSet(List.of(new SourceSet.Unit("shared.jov", USES_POOL), new SourceSet.Unit("views.jov", POOL))),
                profile, "102\n");
    }

    @ParameterizedTest
    @ValueSource(strings = {"j73-32", "j73-64", "mil1750a", "pm16", "tiny16"})
    void starDimensions(String profileName) throws IOException {
        Profile profile = TestData.profile(profileName);
        RunResult i = run(new InterpEngine(), SourceSet.of("shared.jov", STAR), profile);
        RunResult j = run(new JvmEngine(), SourceSet.of("shared.jov", STAR), profile);
        assertTrue(output(i).startsWith("5\n1104\n6\n21\n") && output(i).contains("the index 6"), output(i) + i.diagnostics());
        assertEquals(output(i), output(j), profileName + " " + j.diagnostics());
        assertEquals(i.exitStatus(), j.exitStatus());
        expect(STAR_LOC, profileName, "5\n2\n16\n");
        declined(STAR_VALUE, profile, "3\n");
        declined(STAR_NESTED, profile, "3\n");
    }

    private static void declined(String text, Profile profile, String expected) {
        SourceSet set = SourceSet.of("shared.jov", text);
        assertEquals(expected, output(run(new InterpEngine(), set, profile)));
        RunResult r = run(new JvmEngine(), set, profile);
        assertTrue(r.diagnostics().stream().anyMatch(d -> d.message().startsWith(JvmEngine.NOT_SUPPORTED)),
                r.diagnostics() + output(r));
    }

    /** Random positions, stores and reads: the engines agree. */
    @ParameterizedTest
    @ValueSource(strings = {"j73-32", "j73-64", "mil1750a", "pm16", "tiny16"})
    void randomPositions(String profileName) throws IOException {
        Profile profile = TestData.profile(profileName);
        for (int seed = 1; seed <= 60; seed++) {
            String text = random(new Random(seed));
            SourceSet set = SourceSet.of("shared.jov", text);
            RunResult i = run(new InterpEngine(), set, profile);
            RunResult j = run(new JvmEngine(), set, profile);
            assertTrue(output(i).endsWith("END\n"), seed + " " + i.diagnostics() + output(i) + text);
            assertEquals(output(i), output(j), profileName + " " + seed + " " + j.diagnostics() + "\n" + text);
        }
    }

    private static String random(Random r) {
        boolean variable = r.nextBoolean();
        int words = 1 + r.nextInt(3);
        int entries = 4 + r.nextInt(4);
        int items = 2 + r.nextInt(4);
        // the items of the last entries of a variable-length table would lie behind the table
        int used = variable ? entries - words + 1 : entries;
        List<Integer> sizes = new ArrayList<>();
        List<Character> kinds = new ArrayList<>();
        StringBuilder sb = new StringBuilder("START !COMPOOL ('J73IO');\nPROGRAM SHARED;\nBEGIN\n");
        boolean automatic = r.nextInt(3) == 0;
        sb.append(automatic ? "  WORK;\n  PROC WORK;\n  BEGIN\n" : "");
        sb.append("  TABLE TT (0:").append(entries - 1).append(") ").append(variable ? "V" : "W " + words).append(";\n    BEGIN\n");
        for (int i = 0; i < items; i++) {
            char kind = "BUSC".charAt(r.nextInt(4));
            int size = kind == 'C' ? 1 : 2 + r.nextInt(10);
            int bits = kind == 'C' ? 8 : kind == 'S' ? size + 1 : size;
            int bit = kind == 'C' ? 8 * r.nextInt(2) : r.nextInt(16 - bits + 1);
            kinds.add(kind);
            sizes.add(size);
            sb.append("    ITEM I").append(i).append("X ").append(kind).append(' ').append(size)
                    .append(" POS (").append(bit).append(", ").append(r.nextInt(words)).append(");\n");
        }
        sb.append("    END\n");
        for (int n = 0; n < 12; n++) {
            int i = r.nextInt(items);
            int size = sizes.get(i);
            sb.append("  I").append(i).append("X(").append(r.nextInt(used)).append(") = ");
            switch (kinds.get(i)) {
                case 'B' -> {
                    sb.append("1B'");
                    for (int b = 0; b < size; b++) {
                        sb.append(r.nextInt(2));
                    }
                    sb.append("';\n");
                }
                case 'C' -> sb.append('\'').append((char) ('A' + r.nextInt(26))).append("';\n");
                default -> sb.append(r.nextInt(1 << size)).append(";\n");
            }
        }
        for (int k = 0; k < used; k++) {
            for (int i = 0; i < items; i++) {
                String x = "I" + i + "X(" + k + ")";
                // characters are shown as bits, since any bits can be in them
                sb.append(switch (kinds.get(i)) {
                    case 'B' -> "  PUTB(SYSOUT, " + x + ", 1, 0);";
                    case 'C' -> "  PUTB(SYSOUT, (* B 8 *)(" + x + "), 4, 0);";
                    default -> "  PUTI(SYSOUT, " + x + ", 0);";
                }).append(" PUTX(SYSOUT, 1);\n");
            }
            sb.append("  ENDREC(SYSOUT);\n");
        }
        return sb.append("  PUTA(SYSOUT, 'END', 0); ENDREC(SYSOUT);\n").append(automatic ? "  END\n" : "")
                .append("END\nTERM\n").toString();
    }
}
