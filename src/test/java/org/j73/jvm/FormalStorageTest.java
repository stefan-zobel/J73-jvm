package org.j73.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import org.j73.engine.InterpEngine;
import org.j73.spi.Diagnostic;
import org.j73.spi.Profile;
import org.j73.spi.RunResult;
import org.j73.spi.SourceSet;
import org.j73.testing.TestData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Formal parameters and storage (3.3, 6.3.1). A formal parameter that LOC or REP is applied to
 * lives in the word memory: with value, value-result or result binding in the frame of storage
 * of the invocation, with reference binding as the first word of its actual parameter, which must
 * then live in the memory too. A formal parameter bound by reference, and a formal table, also
 * live there when all their actual parameters do. Compiled programs give the interpreter's output
 * on every profile; a program the compiler cannot translate this way is declined, so that it runs
 * with the interpreter, and an actual parameter that cannot be passed by reference still goes
 * through a temporary, as 3.3 requires.
 */
class FormalStorageTest {

    /** An item in storage (LOC is applied to it) as an actual parameter bound by reference. */
    private static final String GLOBAL_ITEM = """
            START !COMPOOL ('J73IO');
            PROGRAM ALIAS;
            BEGIN
              ITEM GG S 15 = 5;
              ITEM PP P;
              PP = LOC(GG);
              BUMP(: GG);
              PUTI(SYSOUT, GG, 0);
              ENDREC(SYSOUT);

              PROC BUMP(: BYREF YY);
                BEGIN
                ITEM YY S 15;
                YY = YY + 1;
                PUTI(SYSOUT, GG, 0);
                ENDREC(SYSOUT);
                END
            END
            TERM
            """;

    /**
     * An item of a specified table in storage that is narrower than its type: it cannot be passed by
     * reference, so a temporary holds it during the call (3.3, BYREF); once to a formal parameter
     * that is not in storage (a temporary in an array) and once to one that is (a temporary on the
     * stack of the memory).
     */
    private static final String NARROW_ITEM = """
            START !COMPOOL ('J73IO');
            PROGRAM NARROW;
            BEGIN
              TABLE ST (1:2) W 1;
                BEGIN
                ITEM SA S 7 POS(0, 0);
                ITEM SB S 7 POS(8, 0);
                END
              ITEM PP P;
              PP = LOC(ST);
              SA(1) = 3;
              SB(1) = 4;
              BUMP(: SB(1));
              PUTI(SYSOUT, SA(1), 0);
              PUTI(SYSOUT, SB(1), 3);
              ENDREC(SYSOUT);
              TWICE(: SB(1));
              PUTI(SYSOUT, SA(1), 0);
              PUTI(SYSOUT, SB(1), 3);
              ENDREC(SYSOUT);

              PROC BUMP(: BYREF YY);
                BEGIN
                ITEM YY S 7;
                YY = YY * 10;
                PUTI(SYSOUT, SB(1), 0);
                ENDREC(SYSOUT);
                END

              PROC TWICE(: BYREF ZZ);
                BEGIN
                ITEM ZZ S 7;
                ITEM PZ P;
                PZ = LOC(ZZ);
                ZZ = ZZ + 2;
                PUTI(SYSOUT, SB(1), 0);
                ENDREC(SYSOUT);
                END
            END
            TERM
            """;

    /** A program with a formal parameter in storage; {@code CALLS} is replaced by its calls. */
    private static final String DECLINED = """
            START !COMPOOL ('J73IO');
            PROGRAM DECLINE;
            BEGIN
              ITEM LL S 15 = 1;
              TABLE LT (1:2) S 15 = 1, 2;
              TABLE TT (1:4) T;
                BEGIN
                ITEM TV S 31;
                END
              ITEM PP P;
              PP = LOC(TT);
              CALLS

              PROC ADDR(: BYREF RF);
                BEGIN
                ITEM RF S 15;
                ITEM PR P;
                PR = LOC(RF);
                RF = RF + 1;
                END

              PROC ADDR31(: BYREF RW);
                BEGIN
                ITEM RW S 31;
                ITEM PW P;
                PW = LOC(RW);
                END

              PROC OUTER(: BYREF RO);
                BEGIN
                ITEM RO S 15;
                ITEM PO P;
                PO = LOC(RO);
                INNER;
                PROC INNER;
                  BEGIN
                  RO = RO + 1;
                  END
                END

              PROC TVALUE(BYVAL TB);
                BEGIN
                TABLE TB (1:2) S 15;
                ITEM PB P;
                PB = LOC(TB);
                END

              PROC FAIL(BYREF RA);
                BEGIN
                ITEM RA S 15;
                ITEM PA P;
                PA = LOC(RA);
                ABORT;
                END
            END
            TERM
            """;

    private static Profile profile(String name) throws Exception {
        return TestData.profile(name);
    }

    private static void declined(String calls, String reason) throws Exception {
        String text = DECLINED.replace("CALLS", calls);
        JvmEngine.ProgramClass pc = JvmEngine.compileProgram(SourceSet.of("decline.jov", text), profile("j73-32"));
        assertNull(pc.classFile(), calls);
        assertTrue(pc.diagnostics().stream().map(Diagnostic::message)
                .anyMatch(m -> m.equals(JvmEngine.NOT_SUPPORTED + reason)), calls + ": " + pc.diagnostics());
    }

    private static void compiledAsInterpreted(String name, String text, String profileName) throws Exception {
        Profile profile = profile(profileName);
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

    private static String construct(String name) throws Exception {
        return Files.readString(TestData.root().resolve("constructs").resolve(name).resolve("src.jov"),
                StandardCharsets.UTF_8);
    }

    @ParameterizedTest
    @CsvSource({
        "Byref_storage, j73-32", "Byref_storage, mil1750a", "Byref_storage, pm16", "Byref_storage, tiny16",
        "Byref_storage, j73-64", "Formal_storage, j73-64",
        "Formal_storage, j73-32", "Formal_storage, mil1750a", "Formal_storage, pm16", "Formal_storage, tiny16"})
    void constructsOnEveryProfile(String name, String profileName) throws Exception {
        compiledAsInterpreted(name + ".jov", construct(name), profileName);
    }

    @Test
    void actualInStorageMakesTheFormalResident() throws Exception {
        compiledAsInterpreted("alias.jov", GLOBAL_ITEM, "j73-32");
    }

    @Test
    void actualThatCannotBePassedByReferenceGoesThroughATemporary() throws Exception {
        compiledAsInterpreted("narrow.jov", NARROW_ITEM, "j73-32");
        compiledAsInterpreted("narrow.jov", NARROW_ITEM, "tiny16");
    }

    @Test
    void variableOutsideStorageForAFormalInStorageIsDeclined() throws Exception {
        declined("ADDR(: LL);", "the item LL, which is not in storage, as the actual parameter of the formal"
                + " parameter RF in storage");
    }

    @Test
    void tableOutsideStorageForAFormalTableInStorageIsDeclined() throws Exception {
        declined("TVALUE(LT);", "the table LT, which is not in storage, as the actual parameter of the formal"
                + " table TB in storage");
    }

    @Test
    void formalInStorageOfAnEnclosingSubroutineIsDeclined() throws Exception {
        declined("PP = LOC(LL);\n  OUTER(: LL);", "the formal parameter RO in storage of an enclosing subroutine");
    }

    @Test
    void entryOfATightTableForAFormalInStorageIsDeclined() throws Exception {
        declined("ADDR31(: TV(2));", "an entry of a tight table as the actual parameter of the formal parameter RW"
                + " in storage");
    }

    @Test
    void temporaryInStorageWithAnAbortPhraseIsDeclined() throws Exception {
        declined("FAIL(LL + 1) ABORT DONE;\n  DONE:\n  PP = LOC(TT);", "a temporary in storage for a call with an abort-phrase");
    }
}
