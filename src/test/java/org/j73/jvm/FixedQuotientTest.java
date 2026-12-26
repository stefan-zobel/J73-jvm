package org.j73.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.util.List;
import java.util.Random;
import org.j73.engine.InterpEngine;
import org.j73.lex.TokenKind;
import org.j73.sema.Machine;
import org.j73.sema.Type;
import org.j73.sema.Types;
import org.j73.sema.ValueOps;
import org.j73.spi.J73Engine;
import org.j73.spi.RunResult;
import org.j73.spi.SourceSet;
import org.j73.testing.TestData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Quotients of fixed values are exact before they are rounded or truncated once (5.1.3). A value
 * with 61 fraction bits has up to 61 decimal places, so a quotient that is computed with fewer
 * decimal digits can fall below a value that it is equal to.
 */
class FixedQuotientTest {

    /**
     * Counts wrong quotients. QQ * 3 is exact, so dividing it by 3 gives QQ again, with an integer
     * divisor and with a fixed one, at run time and at compile time.
     */
    private static String program(String type, String start, String step) {
        return """
                START !COMPOOL ('J73IO');
                PROGRAM QUOT;
                BEGIN
                  ITEM QQ $T = $START;
                  ITEM XX $T;
                  ITEM THREE A 2,0 = 3.0;
                  ITEM NN S 15;
                  ITEM INTS S 15 = 0;
                  ITEM FIXES S 15 = 0;
                  ITEM ROUNDS S 15 = 0;
                  ITEM NEGS S 15 = 0;
                  ITEM CONSTS S 15 = 0;
                  CONSTANT ITEM C1 $T = $START;
                  CONSTANT ITEM X1 $T = C1 * 3;
                  CONSTANT ITEM C2 $T = C1 + $STEP;
                  CONSTANT ITEM X2 $T = C2 * 3;
                  CONSTANT ITEM C3 $T = C2 + $STEP;
                  CONSTANT ITEM X3 $T = C3 * 3;
                  CONSTANT ITEM C4 $T = C3 + $STEP;
                  CONSTANT ITEM X4 $T = C4 * 3;
                  CONSTANT ITEM CT A 2,0 = 3.0;
                  FOR NN : 1 BY 1 WHILE NN <= 200;
                    BEGIN
                    XX = QQ * 3;
                    IF XX / 3 <> QQ;
                      INTS = INTS + 1;
                    IF (* $T *)(XX / THREE) <> QQ;
                      FIXES = FIXES + 1;
                    IF (* $R *)(XX / THREE) <> QQ;
                      ROUNDS = ROUNDS + 1;
                    XX = -XX;
                    IF XX / 3 <> -QQ;
                      NEGS = NEGS + 1;
                    IF (* $T *)(XX / THREE) <> -QQ;
                      NEGS = NEGS + 1;
                    QQ = QQ + $STEP;
                    END
                  IF X1 / 3 <> C1; CONSTS = CONSTS + 1;
                  IF X2 / 3 <> C2; CONSTS = CONSTS + 1;
                  IF X3 / 3 <> C3; CONSTS = CONSTS + 1;
                  IF X4 / 3 <> C4; CONSTS = CONSTS + 1;
                  IF (* $T *)(X1 / CT) <> C1; CONSTS = CONSTS + 1;
                  IF (* $T *)(X2 / CT) <> C2; CONSTS = CONSTS + 1;
                  IF (* $T *)(X3 / CT) <> C3; CONSTS = CONSTS + 1;
                  IF (* $T *)(X4 / CT) <> C4; CONSTS = CONSTS + 1;
                  PUTI(SYSOUT, INTS, 0); PUTA(SYSOUT, ',', 0);
                  PUTI(SYSOUT, FIXES, 0); PUTA(SYSOUT, ',', 0);
                  PUTI(SYSOUT, ROUNDS, 0); PUTA(SYSOUT, ',', 0);
                  PUTI(SYSOUT, NEGS, 0); PUTA(SYSOUT, ',', 0);
                  PUTI(SYSOUT, CONSTS, 0); ENDREC(SYSOUT);
                END
                TERM
                """.replace("$R", type.replace("A ", "A,R ")).replace("$START", start).replace("$STEP", step)
                .replace("$T", type);
    }

    private static void expectNoWrongQuotient(String text, String profile) throws IOException {
        for (J73Engine engine : List.of(new InterpEngine(), new JvmEngine())) {
            RunResult r = engine.run(SourceSet.of("quot.jov", text), "", List.of(), TestData.profile(profile),
                    Duration.ofMinutes(1));
            assertEquals("0,0,0,0,0", r.stdout().strip(), engine.name() + " " + profile + " " + r.diagnostics());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"mil1750a", "pm16", "tiny16", "j73-32", "j73-64"})
    void smallScale(String profile) throws IOException {
        expectNoWrongQuotient(program("A -20,51", "1.0E-7", "1.0E-9"), profile);
    }

    @Test
    void sixtyThreeBits() throws IOException {
        expectNoWrongQuotient(program("A 1,61", "0.1", "0.001"), "j73-64");
    }

    /** Quotients of random values, against integer arithmetic. */
    @Test
    void randomQuotients() throws IOException {
        Machine m = new Machine(TestData.profile("j73-64"));
        ValueOps ops = new ValueOps(m, new Types(m));
        Random random = new Random(1);
        for (int n = 0; n < 20000; n++) {
            int scale = random.nextInt(255) - 127;
            Type.Fixed t = new Type.Fixed(scale, 63 - scale);
            int fraction = ops.fixedFraction(t);
            BigInteger y = BigInteger.valueOf((random.nextLong() >> (1 + random.nextInt(62))) | 1);
            BigInteger x = BigInteger.valueOf(random.nextLong() >> random.nextInt(63));
            if (random.nextBoolean()) {
                x = x.multiply(y);
            }
            BigDecimal xx = new BigDecimal(x).multiply(Machine.pow2(-fraction));
            BigDecimal yy = new BigDecimal(y);
            BigInteger[] q = x.divideAndRemainder(y);
            BigInteger down = q[1].signum() != 0 && x.signum() != y.signum() ? q[0].subtract(BigInteger.ONE) : q[0];
            // rounded: the floor of the quotient plus one half, a tie away from zero
            BigInteger near = x.abs().shiftLeft(1).add(y.abs()).divide(y.abs().shiftLeft(1));
            near = x.signum() * y.signum() < 0 ? near.negate() : near;
            String what = x + " / " + y + ", fraction " + fraction;
            equal(q[0], ops.fixed(TokenKind.SLASH, xx, yy, t).value(), fraction, what);
            BigDecimal exact = ops.fixedQuotient(xx, yy).value();
            equal(q[0], Machine.roundFixed(exact, fraction, 'Z'), fraction, what);
            equal(down, Machine.roundFixed(exact, fraction, 'T'), fraction, what);
            equal(near, Machine.roundFixed(exact, fraction, 'R'), fraction, what);
        }
    }

    private static void equal(BigInteger units, BigDecimal value, int fraction, String what) {
        assertEquals(0, new BigDecimal(units).multiply(Machine.pow2(-fraction)).compareTo(value), what);
    }
}
