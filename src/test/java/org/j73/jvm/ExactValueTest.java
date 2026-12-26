package org.j73.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

/**
 * Values that an independent exact calculation found wrong (5.1, 6.3.6, 7.0): each case runs in both
 * engines, prints its value and is compared with the value of the standard, or must stop.
 */
class ExactValueTest {

    private static final List<J73Engine> ENGINES = List.of(new InterpEngine(), new JvmEngine());
    private static final String TWO_TO_THE_127TH = "170141183460469231731687303715884105728.0";

    private static RunResult run(J73Engine engine, String profile, String declarations, String output)
            throws IOException {
        String program = """
                START !COMPOOL ('J73IO');
                PROGRAM VALUES;
                BEGIN
                  $D
                  $O
                  ENDREC(SYSOUT);
                END
                TERM
                """.replace("$D", declarations).replace("$O", output);
        return engine.run(SourceSet.of("values.jov", program), "", List.of(), TestData.profile(profile),
                Duration.ofMinutes(1));
    }

    private static void prints(String profile, String declarations, String output, String expected) throws IOException {
        for (J73Engine engine : ENGINES) {
            RunResult r = run(engine, profile, declarations, output);
            assertEquals(expected, r.stdout().strip(), engine.name() + " " + profile + " " + output + " "
                    + r.stderr() + r.diagnostics());
        }
    }

    private static void stops(String profile, String declarations, String output, String message) throws IOException {
        for (J73Engine engine : ENGINES) {
            RunResult r = run(engine, profile, declarations, output);
            String all = r.stdout() + r.stderr() + r.diagnostics();
            assertTrue(r.exitStatus() == 70 && all.contains(message), engine.name() + " " + profile + " " + output
                    + " " + all);
        }
    }

    /** An integer converted to a type whose units are larger than 1 follows the attribute (2.1.1.3, 7.0). */
    @ParameterizedTest
    @CsvSource({"Z,-5,0", "R,-5,0", "T,-5,-16", "Z,-24,-16", "R,-24,-32", "R,-23,-16", "R,24,32", "Z,24,16", "T,24,16",
            "R,23,16"})
    void integerToCoarseFixed(String mode, int n, int expected) throws IOException {
        // the implemented precision of A,R 35,-4 is 31 bits in one word of 32 bits: units of 2**4
        prints("j73-32", "ITEM NN S 31 = " + n + "; ITEM AA A,R 35,-4;", "AA = (* A," + mode + " 35,-4 *)(NN); "
                + "PUTF(SYSOUT, (* F 53 *)(AA), 0, 0);", "" + expected);
        // 63 bits: units of 2**18
        prints("j73-64", "ITEM NN S 63 = " + n * 16384L + ";", "PUTF(SYSOUT, (* F 53 *)((* A," + mode
                + " 81,-18 *)(NN)), 0, 0);", "" + expected * 16384L);
    }

    /** A product keeps its fraction bits up to its conversion (5.1.3). */
    @ParameterizedTest
    @CsvSource({"F 53,(XX * YY),737.7119999528", "F 53,ABS(XX * YY),737.7119999528",
            "F 53,-ABS(-(XX * YY)),-737.7119999528"})
    void convertedProduct(String type, String formula, String expected) throws IOException {
        prints("j73-64", "ITEM XX A 3,20 = 5.123; ITEM YY A 10,-4 = 144.0;", "PUTF(SYSOUT, (* " + type + " *)(" + formula
                + "), 0, 10);", expected);
    }

    /** A product is rounded once where it is converted to an integer (7.0). */
    @ParameterizedTest
    @CsvSource({"j73-64", "j73-32", "mil1750a", "pm16"})
    void roundedProduct(String profile) throws IOException {
        // 0.5 - 2**-12 is less than one half
        prints(profile, "ITEM XX A 1,6 = 0.984375; ITEM YY A 1,6 = 0.5;",
                "PUTI(SYSOUT, (* S,R 15 *)(XX * YY), 0); PUTI(SYSOUT, (* S,R 15 *)(ABS(-(XX * YY))), 0);", "00");
    }

    /** The operand of a fixed conversion may exceed its own type (5.1.3). */
    @ParameterizedTest
    @CsvSource({"XX * NN,26.000", "NN * XX,26.000", "XX + XX,-13.000", "-XX - XX,13.000", "MM / N1,8.000",
            "XX * 1,-6.500"})
    void largeOperandOfConversion(String formula, String expected) throws IOException {
        prints("j73-64", "ITEM XX A 3,60 = -6.5; ITEM MM A 3,60 = -8.0; ITEM NN S 7 = -4; ITEM N1 S 7 = -1;",
                "PUTF(SYSOUT, (* F 53 *)((* A 8,20 *)(" + formula + ")), 0, 3);", expected);
        prints("j73-32", "ITEM XX A 3,28 = -6.5; ITEM MM A 3,28 = -8.0; ITEM NN S 7 = -4; ITEM N1 S 7 = -1;",
                "PUTF(SYSOUT, (* F 53 *)((* A 8,20 *)(" + formula + ")), 0, 3);", expected);
    }

    /** Such an operand still has to fit the target (7.0). */
    @ParameterizedTest
    @CsvSource({"XX * NN", "XX - YY"})
    void targetTooSmall(String formula) throws IOException {
        stops("j73-64", "ITEM XX A 3,60 = -6.5; ITEM YY A 3,60 = 6.5; ITEM NN S 7 = 4;",
                "PUTF(SYSOUT, (* F 53 *)((* A 3,20 *)(" + formula + ")), 0, 3);", " is outside the range of A 3,20 (7.0)");
    }

    /** The least integer has no small powers (5.1.1). */
    @ParameterizedTest
    @CsvSource({"2", "3"})
    void powerOfTheLeastInteger(int power) throws IOException {
        stops("j73-64", "ITEM NN S 63 = 9223372036854775807; ITEM EE S 7 = " + power + ";",
                "NN = -NN - 1; PUTI(SYSOUT, NN ** 1, 0); PUTI(SYSOUT, NN ** EE, 0);",
                " is outside the range of S 63 (5.1.1)");
    }

    /** ABS of a negative value is its negation, also where that is outside the type (5.1.3, 6.3.6). */
    @ParameterizedTest
    @CsvSource({"j73-64,'3,28'", "j73-64,'3,60'", "j73-32,'3,28'", "j73-32,'3,20'", "mil1750a,'3,12'", "pm16,'3,12'"})
    void absoluteValueOfTheLeastFixedValue(String profile, String type) throws IOException {
        for (String f : List.of("ABS(XX)", "-XX")) {
            stops(profile, "ITEM XX A " + type + " = -8.0;", "PUTB(SYSOUT, " + f + " > 0.0, 1, 0);",
                    "the value 8.0 is outside the range of A " + type + " (5.1.3)");
        }
        prints(profile, "ITEM XX A " + type + " = -7.5;", "PUTB(SYSOUT, ABS(XX) = 7.5, 1, 0);", "1");
    }

    /** A constant ABS follows the same rule at compile time. */
    @ParameterizedTest
    @CsvSource({"j73-64", "mil1750a"})
    void absoluteValueOfAConstant(String profile) throws IOException {
        for (J73Engine engine : ENGINES) {
            RunResult r = run(engine, profile, "CONSTANT ITEM KK A 3,12 = -8.0;", "PUTB(SYSOUT, ABS(KK) > 0.0, 1, 0);");
            assertTrue(r.diagnostics().toString().contains("the value 8.0 is outside the range of A 3,12 (5.1.3)"),
                    engine.name() + " " + r.stdout() + r.diagnostics());
        }
    }

    /** Zero has no sign (5.1.2): ARCTAN2 tells a negative zero from zero. */
    @ParameterizedTest
    @CsvSource({"j73-64,53", "j73-64,24", "j73-32,24", "j73-32,53", "mil1750a,23", "mil1750a,39"})
    void zeroHasNoSign(String profile, int digits) throws IOException {
        for (String f : List.of("-FF", "FF * GG", "GG * FF", "FF / GG", "-(FF * GG)", "-FF * 2.0", "ABS(-FF)",
                "(-FF) ** 3", "-FF - FF")) {
            prints(profile, "ITEM FF F $P = 0.0; ITEM GG F $P = -5.0;".replace("$P", "" + digits),
                    "PUTF(SYSOUT, ARCTAN2(" + f + ", GG), 0, 3);", "3.142");
        }
    }

    /** The bits of a negative zero in storage stand for zero. */
    @ParameterizedTest
    @CsvSource({"j73-64,53,64", "j73-64,24,32", "j73-32,24,32", "j73-32,53,64"})
    void bitsOfANegativeZero(String profile, int digits, int bits) throws IOException {
        prints(profile, "ITEM FF F $P = 1.0; ITEM GG F $P = -5.0;".replace("$P", "" + digits),
                "REP(FF) = SHIFTL((* B $N *)(1B'1'), $S); ".replace("$N", "" + bits).replace("$S", "" + (bits - 1))
                        + "PUTF(SYSOUT, ARCTAN2(FF, GG), 0, 3);", "3.142");
    }

    /** -2**127 is a MIL-STD-1750A value, its negation is not (5.1.2, 6.3.6). */
    @ParameterizedTest
    @CsvSource({"23", "39"})
    void negationOfTheLeast1750aValue(int digits) throws IOException {
        String items = "ITEM FF F $P = -2.0; ITEM GG F $P;".replace("$P", "" + digits);
        String top = "the value " + TWO_TO_THE_127TH + " is outside the range of F " + digits + " (5.1.2)";
        for (String f : List.of("-GG", "ABS(GG)", "-(GG * 1.0)")) {
            stops("mil1750a", items, "GG = FF ** 63 * FF ** 64; PUTB(SYSOUT, " + f + " > 0.0, 1, 0);", top);
        }
        // the neighbors: the least value itself, and the negation of the greatest
        prints("mil1750a", items, "GG = FF ** 63 * FF ** 64; PUTB(SYSOUT, GG < 0.0 AND +GG = GG, 1, 0); "
                + "GG = GG / 2.0; PUTB(SYSOUT, -GG = FF ** 126 AND ABS(GG) = -GG, 1, 0); "
                + "GG = MAXFLOAT($P); PUTB(SYSOUT, ABS(-GG) = GG, 1, 0);".replace("$P", "" + digits), "111");
    }

    /** A constant negation and a constant ABS follow the same rule at compile time. */
    @ParameterizedTest
    @CsvSource({"-(KK * 2.0)", "ABS(KK * 2.0)"})
    void negationOfTheLeast1750aConstant(String formula) throws IOException {
        for (J73Engine engine : ENGINES) {
            RunResult r = run(engine, "mil1750a", "CONSTANT ITEM KK F 23 = -85070591730234615865843651857942052864.0;",
                    "PUTB(SYSOUT, " + formula + " > 0.0, 1, 0);");
            assertTrue(r.diagnostics().toString().contains("the value " + TWO_TO_THE_127TH
                    + " is outside the range of F 23 (5.1.2)"), engine.name() + " " + r.stdout() + r.diagnostics());
        }
    }

    /** An odd power may be -2**127; 2**127 and anything beyond is outside the value set (5.1.2). */
    @ParameterizedTest
    @CsvSource({"23", "39"})
    void powerWithTheLeast1750aValue(int digits) throws IOException {
        String items = "ITEM FF F $P = -2.0; ITEM NN S 15 = 127;".replace("$P", "" + digits);
        prints("mil1750a", items, "PUTB(SYSOUT, FF ** NN = FF ** 63 * FF ** 64, 1, 0);", "1");
        String outside = " is outside the range of F " + digits + " (5.1.2)";
        stops("mil1750a", items, "PUTB(SYSOUT, (-FF) ** NN > 0.0, 1, 0);", outside);
        stops("mil1750a", items, "PUTB(SYSOUT, FF ** (NN + 1) > 0.0, 1, 0);", outside);
        stops("mil1750a", items, "PUTB(SYSOUT, FF ** (NN + 2) > 0.0, 1, 0);", outside);
    }

    /**
     * -2**-129 has no normalized MIL-STD-1750A representation: its mantissa would be -1 and its
     * exponent -129. The value set ends at the next value below it (5.1.2).
     */
    @ParameterizedTest
    @CsvSource({"23", "39"})
    void smallestNegative1750aValue(int digits) throws IOException {
        String items = "ITEM FF F $P = 2.0; ITEM GG F $P; ITEM HH F $P; ITEM NN S 15 = -129;".replace("$P", "" + digits);
        String least = "GG = FF ** (-100) * FF ** (-29); ";
        String outside = " is outside the range of F " + digits + " (5.1.2)";
        for (String f : List.of("-GG", "0.0 - GG", "GG * (-FF) / FF", "GG / (-FF) * FF", "(-FF) ** NN", "-(GG * 1.0)")) {
            stops("mil1750a", items, least + "HH = " + f + "; PUTB(SYSOUT, HH > -1.0, 1, 0);", outside);
        }
        // the neighbors: the smallest positive value, and the negative value next to -2**-129
        prints("mil1750a", items, (least + "PUTB(SYSOUT, GG > 0.0 AND GG = FLOATUNDERFLOW($P) AND ABS(GG) = GG, 1, 0); "
                + "HH = GG * (-1.0 - FF ** (1 - $P)); PUTB(SYSOUT, HH < 0.0 AND HH > -1.0 AND -HH > GG, 1, 0); "
                + "HH = -(GG * 2.0); PUTB(SYSOUT, HH * 2.0 / 2.0 = HH, 1, 0);")
                .replace("$P", "" + digits), "111");
    }

    /** The same values in storage whose bits the program can see. */
    @ParameterizedTest
    @CsvSource({"23,32", "39,48"})
    void smallestNegative1750aValueInStorage(int digits, int bits) throws IOException {
        String items = "ITEM FF F $P = 2.0; ITEM GG F $P; ITEM HH F $P; ITEM BB B $N;".replace("$P", "" + digits)
                .replace("$N", "" + bits);
        String least = "GG = FF ** (-100) * FF ** (-29); ";
        stops("mil1750a", items, least + "HH = -GG; BB = REP(HH); PUTB(SYSOUT, HH > -1.0, 1, 0);",
                " is outside the range of F " + digits + " (5.1.2)");
        prints("mil1750a", items, (least + "HH = GG * (-1.0 - FF ** (1 - $P)); BB = REP(HH); "
                + "PUTB(SYSOUT, HH < 0.0 AND HH > -1.0 AND -HH > GG, 1, 0);").replace("$P", "" + digits), "1");
    }

    /** Rounding to fewer digits may give -2**-129, truncation gives the value below it (7.0). */
    @ParameterizedTest
    @CsvSource({"R", "Z"})
    void smallestNegative1750aValueByConversion(String mode) throws IOException {
        String items = "ITEM FF F 39 = 2.0; ITEM GG F 39; ITEM HH F 23;";
        String near = "GG = FF ** (-100) * FF ** (-29) * (-1.0 - FF ** (-38)); ";
        stops("mil1750a", items, near + "HH = (* F," + mode + " 23 *)(GG); PUTB(SYSOUT, HH > -1.0, 1, 0);",
                " range of F");
        prints("mil1750a", items, near + "HH = (* F,T 23 *)(GG); PUTB(SYSOUT, HH > -1.0 AND HH < GG, 1, 0);", "1");
    }

    /** A constant formula follows the same rule at compile time. */
    @ParameterizedTest
    @CsvSource({"-(FLOATUNDERFLOW(23))", "FLOATUNDERFLOW(23) * (-1.0)"})
    void smallestNegative1750aConstant(String formula) throws IOException {
        for (J73Engine engine : ENGINES) {
            RunResult r = run(engine, "mil1750a", "ITEM HH F 23;", "HH = " + formula + "; PUTB(SYSOUT, HH > -1.0, 1, 0);");
            assertTrue(r.diagnostics().toString().contains(" is outside the range of F 23 (5.1.2)"),
                    engine.name() + " " + r.stdout() + r.diagnostics());
        }
    }
}
