package org.j73.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
 * Conversions between floating types and bit strings are known at compile time if their operand is
 * (5.0, 7.0): they can be presets of constants, and give the value that a variable gets.
 */
class FloatBitsConstantTest {

    private static final InterpEngine INTERPRETER = new InterpEngine();
    private static final List<J73Engine> ENGINES = List.of(INTERPRETER, new JvmEngine());

    private static RunResult run(J73Engine engine, String profile, String declarations, String statements)
            throws IOException {
        String program = """
                START !COMPOOL ('J73IO');
                PROGRAM FLBITS;
                BEGIN
                  $D
                  $S
                  ENDREC(SYSOUT);
                END
                TERM
                """.replace("$D", declarations).replace("$S", statements);
        return engine.run(SourceSet.of("flbits.jov", program), "", List.of(), TestData.profile(profile),
                Duration.ofMinutes(1));
    }

    private static void prints(J73Engine engine, String profile, String declarations, String statements,
            String expected) throws IOException {
        RunResult r = run(engine, profile, declarations, statements);
        assertEquals(expected, r.stdout().strip(), engine.name() + " " + profile + " " + declarations + " "
                + r.stderr() + r.diagnostics());
    }

    private static void rejected(String profile, String declarations, String message) throws IOException {
        for (J73Engine engine : ENGINES) {
            RunResult r = run(engine, profile, declarations, "PUTI(SYSOUT, 1, 0);");
            String all = r.stdout() + r.stderr() + r.diagnostics();
            assertTrue(all.contains(message), engine.name() + " " + profile + " " + all);
            assertFalse(all.contains("must be known at compile time"), all);
        }
    }

    /** The representation of a value, and the value of that representation. */
    @ParameterizedTest
    @CsvSource({
        "j73-64,53,64,-3.0,C008000000000000", "j73-64,53,64,0.1,3FB999999999999A", "j73-64,53,64,0.0,0",
        "j73-64,23,32,-3.0,C0400000", "j73-64,23,32,0.1,3DCCCCCD",
        "j73-32,53,64,-3.0,C008000000000000", "j73-32,23,32,0.1,3DCCCCCD",
        "pm16,23,32,-3.0,A0000002",
        "mil1750a,23,32,-3.0,A0000002", "mil1750a,23,32,-0.5,800000FF", "mil1750a,23,32,0.5,40000000",
        "mil1750a,23,32,0.0,0", "mil1750a,39,48,-3.0,A00000020000", "mil1750a,39,48,5.0,500000030000"})
    void bothDirections(String profile, int precision, int size, String value, String hex) throws IOException {
        String type = "F " + precision;
        String declarations = """
                CONSTANT ITEM KF F $P = $V;
                CONSTANT ITEM KB B $N = (* B $N *)(KF);
                CONSTANT ITEM KG F $P = (* F $P *)(4B'$H');
                CONSTANT ITEM KH F $P = (* F $P *)((* B $N *)(KF));
                CONSTANT ITEM LOW B 8 = (* B 8 *)(KF);
                CONSTANT TABLE TT (0:1); BEGIN ITEM TB B $N = 2((* B $N *)(KF)); END
                ITEM SB B $N = (* B $N *)(KF);
                """.replace("$P", "" + precision).replace("$N", "" + size).replace("$V", value)
                .replace("$H", "0".repeat(size / 4 - hex.length()) + hex);
        String statements = """
                PUTB(SYSOUT, KB, 4, 0); PUTB(SYSOUT, KG = KF AND KH = KF, 1, 2);
                PUTB(SYSOUT, TB(1) = KB AND SB = KB, 1, 2); PUTB(SYSOUT, LOW = BIT(KB, $L, 8), 1, 2);
                """.replace("$L", "" + (size - 8));
        for (J73Engine engine : ENGINES) {
            prints(engine, profile, declarations, statements, hex + "010101");
        }
        // a variable is converted during execution
        prints(INTERPRETER, profile, declarations + "ITEM VF " + type + " = " + value + "; ITEM VB B " + size
                + " = KB;", "PUTB(SYSOUT, (* B " + size + " *)(VF) = KB AND (* " + type
                + " *)(VB) = KG, 1, 0);", "1");
    }

    /** A bit string that represents no number is no value of the type. */
    @ParameterizedTest
    @CsvSource({"53,7FF8000000000001", "53,7FF0000000000000", "53,FFF0000000000000", "23,7FC00000", "23,FF800000"})
    void noNumber(int precision, String hex) throws IOException {
        rejected("j73-64", "CONSTANT ITEM KF F " + precision + " = (* F " + precision + " *)(4B'" + hex + "');",
                "the bits " + hex.toLowerCase() + " do not represent a floating value");
    }

    /** IEEE 754 represents values below FLOATUNDERFLOW, and minus zero, which is zero. */
    @ParameterizedTest
    @CsvSource({"53,0000000000000001,1", "53,000FFFFFFFFFFFFF,FFFFFFFFFFFFF", "23,00000001,1", "53,8000000000000000,0",
            "23,80000000,0"})
    void smallValues(int precision, String hex, String expected) throws IOException {
        for (J73Engine engine : ENGINES) {
            prints(engine, "j73-64", "CONSTANT ITEM KF F $P = (* F $P *)(4B'$H');"
                    .replace("$P", "" + precision).replace("$H", hex), "PUTB(SYSOUT, (* B " + hex.length() * 4
                    + " *)(KF), 4, 0);", expected);
        }
    }

    /** A MIL-STD-1750A fraction need not be normalized, but its value must have a normalized form. */
    @ParameterizedTest
    @CsvSource({"20000001,40000000", "00000005,0", "C0000001,80000000"})
    void notNormalized(String hex, String expected) throws IOException {
        for (J73Engine engine : ENGINES) {
            prints(engine, "mil1750a", "CONSTANT ITEM KF F 23 = (* F 23 *)(4B'" + hex + "');",
                    "PUTB(SYSOUT, (* B 32 *)(KF), 4, 0);", expected);
        }
    }

    @ParameterizedTest
    @CsvSource({"C0000080", "00000180", "20000080"})
    void noNormalizedForm(String hex) throws IOException {
        rejected("mil1750a", "CONSTANT ITEM KF F 23 = (* F 23 *)(4B'" + hex + "');", "is not in the range of F 23 (7.0)");
        RunResult r = run(INTERPRETER, "mil1750a", "ITEM BB B 32 = 4B'" + hex + "'; ITEM FF F 23;",
                "FF = (* F 23 *)(BB);");
        assertTrue(r.exitStatus() == 70 && r.stderr().contains("is not in the range of F 23 (7.0)"), r.stderr());
    }
}
