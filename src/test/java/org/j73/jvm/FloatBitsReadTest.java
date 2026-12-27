package org.j73.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import org.j73.engine.InterpEngine;
import org.j73.spi.J73Engine;
import org.j73.spi.RunResult;
import org.j73.spi.SourceSet;
import org.j73.testing.TestData;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Bits that are no value of a floating type, the infinities and NaNs of IEEE 754, put into a
 * floating variable by REP, an overlay or an item that shares the bits: the program stops where it
 * uses them as a value, not before.
 */
class FloatBitsReadTest {

    private static final String START = "START !COMPOOL ('J73IO');\nPROGRAM BITSF;\nBEGIN\n";
    private static final String END = "END\nTERM\n";
    private static final String DOUBLE_NAN = "7FF8000000000000";
    private static final String DOUBLE_INFINITY = "FFF0000000000000";
    private static final String SINGLE_NAN = "7FC00000";
    private static final String SINGLE_INFINITY = "FF800000";

    private static void expect(String body, String profile, String output, int status) throws IOException {
        for (J73Engine engine : List.of(new InterpEngine(), new JvmEngine())) {
            RunResult r = engine.run(SourceSet.of("bits.jov", START + body + END), "", List.of(),
                    TestData.profile(profile), Duration.ofMinutes(1));
            String text = (r.stdout() + r.stderr()).replace("\r\n", "\n").replaceAll("bits\\.jov:\\d+:\\d+", "HERE");
            assertEquals(output, text, engine.name() + " " + profile + " " + r.diagnostics());
            assertEquals(status, r.exitStatus());
        }
    }

    private static String error(String bits) {
        return "KEPT\nrun-time error at HERE: the bits " + bits.toLowerCase() + " do not represent a floating value\n";
    }

    private static final String KEPT = "PUTA(SYSOUT, 'KEPT', 4); ENDREC(SYSOUT);\n";
    private static final String USE = "GG = GG + 1.0; PUTA(SYSOUT, 'USED', 4); ENDREC(SYSOUT);\n";

    @ParameterizedTest
    @CsvSource({"j73-64,53," + DOUBLE_NAN, "j73-64,53," + DOUBLE_INFINITY, "j73-32,53," + DOUBLE_NAN,
            "j73-64,23," + SINGLE_NAN, "j73-32,23," + SINGLE_NAN, "j73-32,23," + SINGLE_INFINITY})
    void usedAsAValue(String profile, int digits, String bits) throws IOException {
        int size = bits.length() * 4;
        String items = "ITEM BB B " + size + ";\nITEM FF F " + digits + ";\nITEM GG F " + digits + " = 1.0;\n";
        String literal = "4B'" + bits + "'";
        expect(items + "REP(FF) = " + literal + ";\n" + KEPT + "GG = FF;\n" + USE, profile, error(bits), 70);
        expect(items + "OVERLAY BB : FF;\nBB = " + literal + ";\n" + KEPT + "GG = 2.0 * FF;\n" + USE, profile,
                error(bits), 70);
        expect(items + "TABLE TT (1:2) W 2;\nBEGIN\nITEM TB B " + size + " POS(0, 0);\nITEM TF F " + digits
                + " POS(0, 0);\nEND\nITEM KK S 15 = 2;\nTB(KK) = " + literal + ";\n" + KEPT + "IF TF(KK) > 0.0;\n" + USE,
                profile, error(bits), 70);
        expect(items + "TYPE FT F " + digits + ";\nITEM HH FT;\nITEM PT P FT;\nPT = LOC(HH);\nREP(HH) = " + literal
                + ";\n" + KEPT + "GG = @PT;\n" + USE, profile, error(bits), 70);
    }

    /** The bits of an item can be read and replaced without using them as a floating value. */
    @ParameterizedTest
    @ValueSource(strings = {"j73-32", "j73-64"})
    void theBitsThemselves(String profile) throws IOException {
        expect("ITEM FF F;\nREP(FF) = 4B'7F800000';\nPUTB(SYSOUT, REP(FF), 4, 0);\nENDREC(SYSOUT);\nFF = 1.5;\n"
                + "PUTF(SYSOUT, FF, 0, 1);\nENDREC(SYSOUT);\n", profile, "7F800000\n1.5\n", 0);
    }

    /** An output parameter may be undefined when the subroutine is invoked (2.1, 3.3). */
    @ParameterizedTest
    @ValueSource(strings = {"", "BYVAL ", "BYRES ", "BYREF "})
    void anUndefinedOutputParameter(String binding) throws IOException {
        for (String profile : List.of("j73-32", "j73-64")) {
            expect("ITEM FF F 53;\nITEM GG F;\nITEM PP P;\nPP = LOC(FF);\nPP = LOC(GG);\n"
                    + "REP(FF) = 4B'" + DOUBLE_NAN + "';\nREP(GG) = 4B'" + SINGLE_INFINITY + "';\n"
                    + "SET(: FF, GG);\nPUTF(SYSOUT, FF, 0, 1);\nPUTF(SYSOUT, (* F 53 *)(GG), 5, 1);\nENDREC(SYSOUT);\n"
                    + "PROC SET(: " + binding + "XX, " + binding + "YY);\nBEGIN\nITEM XX F 53;\nITEM YY F;\n"
                    + "ITEM QQ P;\nQQ = LOC(XX);\nQQ = LOC(YY);\nXX = 1.5;\nYY = 2.5;\nEND\n", profile, "1.5  2.5\n", 0);
        }
    }
}
