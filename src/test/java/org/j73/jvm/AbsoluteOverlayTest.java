package org.j73.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import org.j73.engine.InterpEngine;
import org.j73.spi.CheckLevel;
import org.j73.spi.Diagnostic;
import org.j73.spi.Profile;
import org.j73.spi.RunResult;
import org.j73.spi.SourceSet;
import org.j73.spi.StartSymbol;
import org.j73.testing.Cases;
import org.j73.testing.TestData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Overlay-declarations with an absolute address (2.6). This implementation takes the
 * overlay-address as the value of LOC for the first word of the overlay; static data skips the
 * regions, and the stack starts below a region in the upper half of the storage. Compiled
 * programs give the interpreter's output (the constructs on the profiles whose integer sizes they
 * use, the others on a 16-bit and a 32-bit profile), and the analysis rejects
 * addresses this implementation cannot honor and warns about overlap that no
 * interference-directive states (9.5).
 */
class AbsoluteOverlayTest {

    /** Absolute data, a recursive procedure with data in storage; {@code ADDRESS} is replaced. */
    private static final String STACK = """
            START !COMPOOL ('J73IO');
            PROGRAM DEEP;
            BEGIN
              TABLE BUF (1:4) S 15;
              OVERLAY POS(ADDRESS) : BUF;
              BUF(1) = 1;
              PUTI(SYSOUT, DOWN(200), 0);
              ENDREC(SYSOUT);

              PROC DOWN REC (NN) S 15;
                BEGIN
                ITEM NN S 15;
                ITEM HERE S 15;
                ITEM PH P;
                PH = LOC(HERE);
                HERE = NN;
                DOWN = 0;
                IF NN > 0;
                  DOWN = DOWN(NN - 1) + 1;
                END
            END
            TERM
            """;

    /** An overlay-declaration of one table; {@code ADDRESS} is replaced. */
    private static final String ONE = """
            START PROGRAM ONE;
            BEGIN
              TABLE TT (1:4) S 15;
              OVERLAY POS(ADDRESS) : TT;
              TT(1) = 1;
            END
            TERM
            """;

    private static Profile profile(String name) throws Exception {
        return TestData.profile(name);
    }

    private static SourceSet construct(String name) throws Exception {
        for (Cases.Golden g : Cases.constructs()) {
            if (g.id().endsWith(name)) {
                return g.sources();
            }
        }
        throw new IllegalArgumentException(name);
    }

    private static void compiledAsInterpreted(String what, SourceSet src, String profileName) throws Exception {
        Profile profile = profile(profileName);
        JvmEngine.ProgramClass pc = JvmEngine.compileProgram(src, profile);
        assertNotNull(pc.classFile(), what + " " + profileName + ": " + pc.diagnostics());
        RunResult expected = new InterpEngine().run(src, "", List.of(), profile, Duration.ofMinutes(1));
        assertEquals(RunResult.Outcome.COMPLETED, expected.outcome(), expected.stderr() + expected.diagnostics());
        for (JvmEngine engine : List.of(new JvmEngine(), new CutEveryEngine())) {
            RunResult actual = engine.run(src, "", List.of(), profile, Duration.ofMinutes(1));
            String at = engine.name() + " " + what + " " + profileName;
            assertEquals(expected.outcome(), actual.outcome(), at + ": " + actual.stderr() + actual.diagnostics());
            assertEquals(expected.stdout(), actual.stdout(), at);
            assertEquals(expected.stderr(), actual.stderr(), at);
            assertEquals(expected.exitStatus(), actual.exitStatus(), at);
        }
    }

    private static List<Diagnostic> check(String text, String profileName) throws Exception {
        return new InterpEngine().check(SourceSet.of("t.jov", text), StartSymbol.MODULE, CheckLevel.SEMANTICS,
                profile(profileName)).diagnostics();
    }

    private static void rejected(String address, String profileName, String message) throws Exception {
        List<Diagnostic> ds = check(ONE.replace("ADDRESS", address), profileName);
        assertTrue(ds.stream().anyMatch(d -> d.severity() == Diagnostic.Severity.ERROR && d.message().contains(message)),
                address + " " + profileName + ": " + ds);
    }

    @ParameterizedTest
    @CsvSource({
        "Absolute_overlay, j73-32", "Absolute_stack, mil1750a", "Absolute_stack, pm16", "Compool_overlay, mil1750a",
        "Compool_overlay, pm16"})
    void constructsOnTheirProfiles(String name, String profileName) throws Exception {
        compiledAsInterpreted(name, construct(name), profileName);
    }

    @Test
    void regionsInBothHalvesLeaveRoomForStaticDataAndTheStack() throws Exception {
        compiledAsInterpreted("low", SourceSet.of("low.jov", STACK.replace("ADDRESS", "4")), "mil1750a");
        compiledAsInterpreted("high", SourceSet.of("high.jov", STACK.replace("ADDRESS", "65000")), "mil1750a");
        compiledAsInterpreted("j73-32", SourceSet.of("j.jov", STACK.replace("ADDRESS", "4")), "j73-32");
    }

    @Test
    void theStackEndsBelowARegionInTheUpperHalf() throws Exception {
        SourceSet src = SourceSet.of("deep.jov", STACK.replace("ADDRESS", "32800"));
        Profile profile = profile("mil1750a");
        for (var engine : List.of(new InterpEngine(), new JvmEngine())) {
            RunResult r = engine.run(src, "", List.of(), profile, Duration.ofMinutes(1));
            assertEquals(RunResult.Outcome.COMPLETED, r.outcome(), engine.name() + ": " + r.stdout() + r.stderr());
            assertEquals(70, r.exitStatus(), engine.name() + ": " + r.stderr());
            assertTrue(r.stderr().contains("the stack of the program needs more than 32 words"), engine.name() + ": "
                    + r.stderr());
        }
    }

    @Test
    void addressesThisImplementationCannotHonorAreRejected() throws Exception {
        rejected("0", "j73-32", "must be a positive multiple of LOCSINWORD (4)");
        rejected("6", "j73-32", "must be a positive multiple of LOCSINWORD (4)");
        rejected("268435456", "j73-32", "lies beyond the storage of this implementation, which has 67108864 words");
        rejected("65534", "mil1750a", "lies beyond the storage of this implementation, which has 65536 words");
        rejected("32766", "mil1750a", "must not extend across word 32768");
        assertTrue(check(ONE.replace("ADDRESS", "32764"), "mil1750a").isEmpty());
        assertTrue(check(ONE.replace("ADDRESS", "65532"), "mil1750a").isEmpty());
    }

    @Test
    void absoluteDataMustBeAllocatedByTheModule() throws Exception {
        List<Diagnostic> ds = check("""
                START COMPOOL CP;
                  REF ITEM XX S 15;
                  OVERLAY POS(100) : XX;
                TERM
                """, "mil1750a");
        assertTrue(ds.stream().anyMatch(d -> d.message().startsWith("XX is declared by a REF specification")), ds.toString());
    }

    @Test
    void overlapWithoutAnInterferenceDirectiveIsReported() throws Exception {
        String text = """
                START PROGRAM OVER;
                BEGIN
                  ITEM AA S 15;
                  ITEM BB S 15;
                  TABLE CC (1:4) S 15;
                  ITEM DD S 15;
                  OVERLAY POS(100) : AA;
                  OVERLAY POS(100) : BB;
                  OVERLAY POS(98) : CC;
                  OVERLAY POS(102) : DD;
                  !INTERFERENCE AA : BB, CC;
                  AA = 1;
                END
                TERM
                """;
        List<String> warnings = check(text, "mil1750a").stream()
                .filter(d -> d.severity() == Diagnostic.Severity.WARNING).map(Diagnostic::message).toList();
        assertEquals(List.of(
                "the overlays at the absolute addresses of BB and CC overlap; 9.5 requires an !INTERFERENCE directive to"
                        + " state this"), warnings);
    }
}
