package org.j73.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.time.Duration;
import java.util.List;
import org.j73.engine.InterpEngine;
import org.j73.spi.Profile;
import org.j73.spi.RunResult;
import org.j73.spi.SourceSet;
import org.j73.testing.TestData;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Fixed values and the fields that hold them (1.4, 2.1.1.3, 4.1). A store rounds or truncates the
 * exact value of the formula once, with the round-or-truncate attribute of the item, to the
 * fraction bits of the field that holds the item. An item alone has the fraction bits of the
 * implemented precision of its type; an item of a packed or specified table has only the bits of
 * its field, which are fewer. The compiled program gives the interpreter's output whether the data
 * lives in arrays of the JVM or, because LOC is applied to it, in the word memory, and the
 * compiler declines none of these programs.
 */
class RoundedStorageTest {

    /**
     * Rounded (R), truncated and truncated-towards-zero (Z) items: alone, as the unnamed item of
     * table entries, in dense and specified tables, with presets, as output parameters, with values
     * that have more fraction bits than the field (halves of both signs among them), and a value
     * that no longer fits the field once it is rounded up. LOCS is replaced by nothing or by LOC
     * of every table, which moves the tables into the word memory.
     */
    private static final String PROGRAM = """
            START !COMPOOL ('J73IO');
            PROGRAM FIELDS;
            BEGIN
              ITEM SRC A 3,4;
              ITEM BIG A 3,4;
              ITEM KK S 15;
              ITEM WHERE P;
              ITEM OWNR A,R 7,8;
              ITEM OWNZ A,Z 7,8;
              ITEM MEMR A,R 7,8;
              ITEM MEMZ A,Z 7,8;
              TABLE VALS(1:8);
                ITEM VV A 3,4 = 1.3125, 1.001953125, 1.03125, 1.0322265625, -1.03125, -1.0322265625, -1.09375, 7.9375;
              TABLE UR(1:8) D A,R 3,4;
              TABLE UT(1:8) D A 3,4;
              TABLE UN(1:8) A,R 7,8;
              TABLE PZ(1:8) D;
              BEGIN
                ITEM ZZ A,Z 3,4;
                ITEM FLAG B 3;
                ITEM RR A,R 3,2;
              END
              TABLE PRE(1:4) D;
              BEGIN
                ITEM PA A,R 3,4 = 1.03125, -1.03125, 1.0322265625, 0.03125;
                ITEM PB A 3,4 = 1.03125, -1.03125, 1.0322265625, 0.03125;
              END
              TABLE SPEC(1:8) W 1;
              BEGIN
                ITEM SA A,R 3,4 POS(0, 0);
                ITEM SB A,R 3,3 POS(8, 0);
              END
              WHERE = LOC(MEMR);
              LOCS
              WHERE = LOC(MEMZ);
              FOR KK : 1 BY 1 WHILE KK <= 7;
              BEGIN
                SRC = VV(KK);
                BIG = SRC + SRC / 256;
                OWNR = SRC * SRC / 3;
                OWNZ = SRC * SRC / 3;
                MEMR = SRC * SRC / 3;
                MEMZ = SRC * SRC / 3;
                UR(KK) = SRC;
                UT(KK) = SRC;
                UN(KK) = SRC * SRC / 3;
                ZZ(KK) = SRC;
                RR(KK) = (* A 3,2 *)(SRC / 3);
                FLAG(KK) = 3B'5';
                SA(KK) = SRC;
                SB(KK) = (* A 3,3 *)(SRC);
                PUTF(SYSOUT, (* F *)(OWNR), 12, 6);
                PUTF(SYSOUT, (* F *)(OWNZ), 12, 6);
                PUTF(SYSOUT, (* F *)(MEMR), 12, 6);
                PUTF(SYSOUT, (* F *)(MEMZ), 12, 6);
                PUTF(SYSOUT, (* F *)(UR(KK)), 12, 6);
                PUTF(SYSOUT, (* F *)(UT(KK)), 12, 6);
                PUTF(SYSOUT, (* F *)(UN(KK)), 12, 6);
                PUTF(SYSOUT, (* F *)(ZZ(KK)), 12, 6);
                PUTF(SYSOUT, (* F *)(RR(KK)), 12, 6);
                PUTF(SYSOUT, (* F *)(SA(KK)), 12, 6);
                PUTF(SYSOUT, (* F *)(SB(KK)), 12, 6);
                SETIT(SRC : SA(KK));
                PUTF(SYSOUT, (* F *)(SA(KK)), 12, 6);
                SETIT(SRC : ZZ(KK));
                PUTF(SYSOUT, (* F *)(ZZ(KK)), 12, 6);
                ENDREC(SYSOUT);
              END
              FOR KK : 1 BY 1 WHILE KK <= 4;
              BEGIN
                PUTF(SYSOUT, (* F *)(PA(KK)), 12, 6);
                PUTF(SYSOUT, (* F *)(PB(KK)), 12, 6);
                ENDREC(SYSOUT);
              END
              SRC = 7.9375;
              BIG = SRC + SRC / 128;
              UR(1) = BIG;
              SA(1) = BIG;
              PUTF(SYSOUT, (* F *)(UR(1)), 12, 6);
              PUTF(SYSOUT, (* F *)(SA(1)), 12, 6);
              ENDREC(SYSOUT);
              PROC SETIT(INV : OUTV);
              BEGIN
                ITEM INV A 3,4;
                ITEM OUTV A 3,4;
                OUTV = INV + INV / 4;
              END
            END
            TERM
            """;

    private static final String IN_MEMORY = "WHERE = LOC(UR); WHERE = LOC(UT); WHERE = LOC(UN); WHERE = LOC(PZ);"
            + " WHERE = LOC(PRE); WHERE = LOC(SPEC);";

    private static void compiledAsInterpreted(String name, String text, String profileName) throws Exception {
        Profile profile = TestData.profile(profileName);
        SourceSet src = SourceSet.of(name, text);
        JvmEngine.ProgramClass pc = JvmEngine.compileProgram(src, profile);
        assertNotNull(pc.classFile(), name + " " + profileName + ": " + pc.diagnostics());
        RunResult expected = new InterpEngine().run(src, "", List.of(), profile, Duration.ofMinutes(1));
        assertEquals(RunResult.Outcome.COMPLETED, expected.outcome(), expected.stderr() + expected.diagnostics());
        for (JvmEngine engine : List.of(new JvmEngine(), new CutEveryEngine())) {
            RunResult actual = engine.run(src, "", List.of(), profile, Duration.ofMinutes(1));
            String what = engine.name() + " " + name + " " + profileName;
            assertEquals(expected.outcome(), actual.outcome(), what + ": " + actual.stderr() + actual.diagnostics());
            assertEquals(expected.stdout(), actual.stdout(), what);
            assertEquals(expected.stderr(), actual.stderr(), what);
            assertEquals(expected.exitStatus(), actual.exitStatus(), what);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"j73-32", "mil1750a", "pm16", "tiny16"})
    void tablesInArrays(String profileName) throws Exception {
        compiledAsInterpreted("fields.jov", PROGRAM.replace("LOCS", ""), profileName);
    }

    @ParameterizedTest
    @ValueSource(strings = {"j73-32", "mil1750a", "pm16", "tiny16"})
    void tablesInTheWordMemory(String profileName) throws Exception {
        compiledAsInterpreted("fields.jov", PROGRAM.replace("LOCS", IN_MEMORY), profileName);
    }
}
