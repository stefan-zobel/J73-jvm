package org.j73.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Duration;
import java.util.List;
import java.util.Random;
import java.util.function.DoubleSupplier;
import org.j73.engine.InterpEngine;
import org.j73.rt.Floats;
import org.j73.rt.J73Error;
import org.j73.rt.Site;
import org.j73.sema.Machine;
import org.j73.spi.J73Engine;
import org.j73.spi.RunResult;
import org.j73.spi.SourceSet;
import org.j73.testing.TestData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A floating result that is not zero and below the smallest normalized value of its type is an error
 * (5.1.2, 7.0), also where it is so small that the machine makes it zero, and where the machine
 * rounds it up to the smallest normalized value.
 */
class FloatUnderflowTest {

    private static final String PROGRAM = """
            START !COMPOOL ('J73IO');
            PROGRAM TINY;
            BEGIN
              ITEM BIG F 39 = $BIG;
              ITEM SMALL F 23 = $SMALL;
              ITEM POWER F 23 = 2.0;
              ITEM NN S 15 = 2;
              ITEM FX A -120,150 = 1.0E-45;
              ITEM S1 F 23;
              ITEM D1 F 39;
              PUTA(SYSOUT, 'BEFORE', 0);
              ENDREC(SYSOUT);
              $STATEMENT
              PUTA(SYSOUT, 'AFTER', 0);
              ENDREC(SYSOUT);
            END
            TERM
            """;

    private static RunResult[] both(String profile, String big, String small, String statement) throws IOException {
        String text = PROGRAM.replace("$BIG", big).replace("$SMALL", small).replace("$STATEMENT", statement);
        SourceSet set = SourceSet.of("tiny.jov", text);
        RunResult[] r = new RunResult[2];
        int i = 0;
        for (J73Engine engine : List.of(new InterpEngine(), new JvmEngine())) {
            r[i++] = engine.run(set, "", List.of(), TestData.profile(profile), Duration.ofMinutes(1));
        }
        String what = profile + " " + statement + " " + big + " " + small + " " + r[0].diagnostics();
        assertEquals(RunResult.Outcome.COMPLETED, r[0].outcome(), what);
        assertEquals(r[0].stdout(), r[1].stdout(), what);
        assertEquals(r[0].exitStatus(), r[1].exitStatus(), what);
        assertEquals(r[0].diagnostics().toString(), r[1].diagnostics().toString(), what);
        return r;
    }

    @ParameterizedTest
    @ValueSource(strings = {"j73-32", "j73-64"})
    void tooSmall(String profile) throws IOException {
        for (String statement : List.of("S1 = (* F 23 *)(BIG);", "S1 = (* F,Z 23 *)(BIG);", "S1 = (* F,R 23 *)(-BIG);",
                "S1 = SMALL ** 2;", "S1 = SMALL ** NN;", "S1 = SMALL ** POWER;", "S1 = SMALL * SMALL;",
                "S1 = SMALL / 1.0E30;", "S1 = (* F 23 *)(FX);", "S1 = EXP((* F 23 *)(-200.0));",
                "S1 = EXP((* F 23 *)(-100.0));", "D1 = BIG ** 9;", "D1 = BIG ** NN ** 3;")) {
            for (String big : List.of("1.0E-39", "1.0E-46", "1.0E-65")) {
                if (statement.startsWith("D1") && !big.equals("1.0E-65")) {
                    continue;
                }
                for (RunResult r : both(profile, big, "1.0E-30", statement)) {
                    assertEquals("BEFORE", r.stdout().strip(), profile + " " + statement + " " + big);
                    assertTrue(r.exitStatus() != 0, profile + " " + statement + " " + big);
                }
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"mil1750a", "pm16", "tiny16", "j73-32", "j73-64"})
    void enginesAgree(String profile) throws IOException {
        for (String statement : List.of("S1 = (* F 23 *)(BIG);", "S1 = SMALL ** 2;", "S1 = SMALL ** POWER;",
                "S1 = SMALL * SMALL;")) {
            both(profile, "1.0E-37", "1.0E-15", statement);
            both(profile, "0.0", "0.0", statement);
            both(profile, "1.2E-38", "1.0E-19", statement);
            both(profile, "2.0E-38", "1.0E-25", statement);
        }
    }

    /** Results so small that the library function itself returns zero. */
    @ParameterizedTest
    @ValueSource(strings = {"mil1750a", "pm16", "tiny16", "j73-32", "j73-64"})
    void zeroFromTheLibrary(String profile) throws IOException {
        for (String statement : List.of("D1 = EXP((* F 39 *)(-800.0));", "S1 = EXP((* F 23 *)(-800.0));",
                "S1 = EXP(-SMALL ** (-1));", "D1 = BIG ** (* F 39 *)(40.0);", "S1 = SMALL ** (* F 23 *)(40.0);",
                "D1 = (1.0 / BIG) ** (* F 39 *)(-40.0);")) {
            for (RunResult r : both(profile, "1.0E-30", "1.0E-30", statement)) {
                assertEquals("BEFORE", r.stdout().strip(), profile + " " + statement);
                assertTrue(r.exitStatus() != 0, profile + " " + statement);
            }
        }
        for (String statement : List.of("D1 = BIG ** (* F 39 *)(2.0);", "D1 = ARCTAN2(BIG, (* F 39 *)(1.0));",
                "D1 = ARCTAN2(BIG, (* F 39 *)(-1.0));")) {
            for (RunResult r : both(profile, "0.0", "0.0", statement)) {
                assertEquals(0, r.exitStatus(), profile + " " + statement);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"j73-32", "j73-64"})
    void zeroFromArctan2(String profile) throws IOException {
        for (String statement : List.of("D1 = ARCTAN2(BIG, 1.0 / BIG);", "D1 = ARCTAN2(-BIG, 1.0 / BIG);")) {
            for (RunResult r : both(profile, "1.0E-200", "1.0E-30", statement)) {
                assertEquals("BEFORE", r.stdout().strip(), profile + " " + statement);
                assertTrue(r.exitStatus() != 0, profile + " " + statement);
            }
        }
    }

    // ------------------------------------------------------------------ the run-time routines

    private static final Site SITE = new Site("5.1.2/C1", "", "", "here");
    private static final BigDecimal LEAST_F = new BigDecimal(Float.MIN_NORMAL);
    private static final BigDecimal LEAST_D = new BigDecimal(Double.MIN_NORMAL);

    /** The routine returns the exact value rounded once, or reports it if it is too small. */
    private static void check(BigDecimal exact, int digits, char mode, DoubleSupplier routine, String what) {
        BigDecimal r = Machine.roundFloat(exact, digits, mode);
        if (r.signum() != 0 && r.abs().compareTo(digits <= 24 ? LEAST_F : LEAST_D) < 0) {
            assertThrows(J73Error.class, routine::getAsDouble, what);
        } else {
            assertEquals(0, r.compareTo(new BigDecimal(routine.getAsDouble())), what);
        }
    }

    /** A float near the square root of the smallest normalized value, or near a power of two. */
    private static float factor(Random rnd, int exponent) {
        int m = switch (rnd.nextInt(3)) {
            case 0 -> rnd.nextInt(4);
            case 1 -> (1 << 23) - 1 - rnd.nextInt(4);
            default -> rnd.nextInt(1 << 23);
        };
        return Math.scalb(1 + m * 0x1p-23f, exponent) * (rnd.nextBoolean() ? 1 : -1);
    }

    @Test
    void routinesNearTheSmallestValue() {
        Random rnd = new Random(17);
        for (int i = 0; i < 40000; i++) {
            float a = factor(rnd, -63 - rnd.nextInt(3));
            float b = factor(rnd, -62 - rnd.nextInt(3));
            String what = a + " " + b;
            check(new BigDecimal(a).multiply(new BigDecimal(b)), 24, 'N', () -> Floats.mul(a, b, SITE), what);
            float c = 1 / b;
            check(new BigDecimal(a).divide(new BigDecimal(c), new MathContext(80)), 24, 'N',
                    () -> Floats.div(a, c, SITE, SITE), what);
            double x = Math.scalb((double) a, -447);
            double y = Math.scalb((double) b, -447) * (1 + rnd.nextInt(3) * 0x1p-52);
            check(new BigDecimal(x).multiply(new BigDecimal(y)), 53, 'N', () -> Floats.mul(x, y, SITE), x + " " + y);
            // a double around the smallest float, some of them just below it
            double d = switch (rnd.nextInt(3)) {
                case 0 -> (double) a * b;
                case 1 -> Float.MIN_NORMAL * (1 - rnd.nextInt(64) * 0x1p-29);
                default -> Math.scalb((double) a, -rnd.nextInt(200));
            };
            for (char mode : new char[] {'N', 'R', 'Z', 'T'}) {
                check(new BigDecimal(d), 24, mode, () -> Floats.narrow(d, 24, mode, SITE), d + " " + mode);
            }
            check(new BigDecimal(d), 24, 'N', () -> Floats.checkF(d, (float) d, SITE), "checkF " + d);
            check(new BigDecimal(a).pow(2), 24, 'N', () -> Floats.powInt(a, 2, 24, SITE, SITE, SITE), a + " ** 2");
            check(new BigDecimal(x).pow(2), 53, 'N', () -> Floats.powInt(x, 2, 53, SITE, SITE, SITE), x + " ** 2");
        }
    }
}
