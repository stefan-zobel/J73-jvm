package org.j73.rt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.util.SplittableRandom;
import org.j73.sema.Machine;
import org.junit.jupiter.api.Test;

/**
 * The MIL-STD-1750A operations on doubles agree bit for bit with the interpreter's arithmetic: the
 * exact result truncated toward minus infinity by {@link Machine#roundFloat} (MIL-STD-1750A 4.1.8),
 * then checked against the value set.
 */
class Floats1750Test {

    private static final Site SITE = new Site("5.1.2/C1", "the value ", " is out of range", "t");
    private static final Site ZERO = new Site("5.1.2/C7", "zero", "", "t");
    private static final BigDecimal TOP = new BigDecimal(0x1p127);
    private static final BigDecimal LEAST = new BigDecimal(0x1p-129);

    /** A random value of the format with {@code digits} digits, exponents around {@code center}. */
    private static double value(SplittableRandom r, int digits, int center, int spread) {
        long mant = (1L << (digits - 1)) | r.nextLong(1L << (digits - 1));
        if (r.nextInt(4) == 0) {
            // few significant bits, so that sums and products are often exact or halfway
            mant &= -(1L << r.nextInt(digits));
        }
        int exp = center + r.nextInt(-spread, spread + 1);
        double v = Math.scalb((double) mant, exp - digits);
        return r.nextBoolean() ? -v : v;
    }

    private static boolean inRange(BigDecimal v) {
        if (v.signum() == 0) {
            return true;
        }
        // a negative power of two has the mantissa -1 and the exponent of the next smaller magnitude
        return v.signum() > 0 ? v.compareTo(LEAST) >= 0 && v.compareTo(TOP) < 0
                : v.compareTo(LEAST.negate()) < 0 && v.compareTo(TOP.negate()) >= 0;
    }

    private static void check(char op, double a, double b, int digits) {
        BigDecimal x = new BigDecimal(a);
        BigDecimal y = new BigDecimal(b);
        BigDecimal exact = switch (op) {
            case '+' -> x.add(y);
            case '-' -> x.subtract(y);
            case '*' -> x.multiply(y);
            default -> x.divide(y, Machine.quotientContext(digits, 'T'));
        };
        BigDecimal expected = Machine.roundFloat(exact, digits, 'T');
        String what = a + " " + op + " " + b + " (" + digits + " digits)";
        if (!inRange(expected)) {
            assertThrows(J73Error.class, () -> apply(op, a, b, digits), what);
            return;
        }
        double actual = apply(op, a, b, digits);
        assertEquals(0, expected.compareTo(new BigDecimal(actual)), what + ": " + expected + " <> " + actual);
    }

    private static double apply(char op, double a, double b, int digits) {
        return switch (op) {
            case '+' -> Floats1750.add(a, b, digits, SITE);
            case '-' -> Floats1750.sub(a, b, digits, SITE);
            case '*' -> Floats1750.mul(a, b, digits, SITE);
            default -> Floats1750.div(a, b, digits, SITE, ZERO);
        };
    }

    @Test
    void operationsTruncateAsTheInterpreter() {
        SplittableRandom r = new SplittableRandom(1750);
        for (int digits : new int[] {23, 39}) {
            for (int i = 0; i < 200_000; i++) {
                int center = r.nextInt(8) == 0 ? r.nextInt(-128, 128) : 0;
                double a = value(r, digits, center, 70);
                double b = value(r, digits, center, 70);
                for (char op : new char[] {'+', '-', '*', '/'}) {
                    check(op, a, b, digits);
                }
            }
        }
    }

    @Test
    void resultsAreTruncatedTowardMinusInfinity() {
        // 23 digits: the values next to 1 are 1 - 2**-23 and 1 + 2**-22
        assertEquals(1.0, Floats1750.add(1.0, 0x1p-23 + 0x1p-24, 23, SITE));
        assertEquals(-1.0 - 0x1p-22, Floats1750.sub(-1.0, 0x1p-24, 23, SITE));
        assertEquals(1.0 - 0x1p-23, Floats1750.sub(1.0, 0x1p-60, 23, SITE));
        assertEquals(-1.0, Floats1750.add(-1.0, 0x1p-60, 23, SITE));
        // exact results stay exact, also across a power of two
        assertEquals(2.0, Floats1750.add(1.0, 1.0, 23, SITE));
        assertEquals(-0.5, Floats1750.mul(-1.0, 0.5, 23, SITE));
        // 1/3 and -1/3: the double quotient is not a value of the format
        assertEquals(0x1.555554p-2, Floats1750.div(1, 3, 23, SITE, ZERO));
        assertEquals(-0x1.555558p-2, Floats1750.div(-1, 3, 23, SITE, ZERO));
        // the double sum is a value of the format; the error of the double sum decides
        assertEquals(1.0 + 0x1p-38, Floats1750.add(1.0, 0x1p-38 + 0x1p-100, 39, SITE));
        assertEquals(1.0, Floats1750.add(1.0 + 0x1p-38, -0x1p-100, 39, SITE));
        assertEquals(1.0 - 0x1p-39, Floats1750.add(1.0, -0x1p-100, 39, SITE));
    }

    @Test
    void powersAreTruncated() {
        // 2**-100 is exact; 3**-1 truncates as the quotient does
        assertEquals(0x1p-100, Floats1750.powInt(2.0, -100, 23, SITE, SITE, ZERO));
        assertEquals(0x1.555554p-2, Floats1750.powInt(3.0, -1, 23, SITE, SITE, ZERO));
        assertEquals(-0x1.555558p-2, Floats1750.powInt(-3.0, -1, 23, SITE, SITE, ZERO));
        // -2**127 is a value, 2**127 is not
        assertEquals(-0x1p127, Floats1750.powInt(-2.0, 127, 23, SITE, SITE, ZERO));
        assertThrows(J73Error.class, () -> Floats1750.powInt(2.0, 127, 23, SITE, SITE, ZERO));
        assertThrows(J73Error.class, () -> Floats1750.powInt(-2.0, 129, 23, SITE, SITE, ZERO));
        assertThrows(J73Error.class, () -> Floats1750.powInt(-2.0, -131, 23, SITE, SITE, ZERO));
    }

    @Test
    void valueSetBounds() {
        double max = 0x1p127 - 0x1p104;
        assertEquals(max, Floats1750.add(max, 0, 23, SITE));
        assertEquals(-0x1p127, Floats1750.sub(-max, 0x1p104, 23, SITE));
        assertThrows(J73Error.class, () -> Floats1750.add(max, 0x1p104, 23, SITE));
        assertEquals(0x1p-129, Floats1750.mul(0x1p-65, 0x1p-64, 23, SITE));
        assertThrows(J73Error.class, () -> Floats1750.mul(0x1p-65, 0x1p-65, 23, SITE));
        assertThrows(J73Error.class, () -> Floats1750.div(1, 0, 23, SITE, ZERO));
        // -2**-129 is not a value, the next value below it is
        double low = -0x1p-129 - 0x1p-151;
        assertEquals(low, Floats1750.mul(low, 1, 23, SITE));
        assertEquals(low, Floats1750.neg(-low, SITE));
        assertThrows(J73Error.class, () -> Floats1750.neg(0x1p-129, SITE));
        assertThrows(J73Error.class, () -> Floats1750.mul(-0x1p-65, 0x1p-64, 23, SITE));
        assertThrows(J73Error.class, () -> Floats1750.powInt(-2.0, -129, 23, SITE, SITE, ZERO));
        assertThrows(J73Error.class, () -> Floats1750.check(-0x1p-129, 23, SITE));
        assertThrows(J73Error.class, () -> Floats1750.narrow(-0x1p-129 - 0x1p-167, 23, 'R', SITE));
        assertEquals(low, Floats1750.narrow(-0x1p-129 - 0x1p-167, 23, 'T', SITE));
    }

    @Test
    void representation() {
        // MIL-STD-1750A, table III: 24-bit mantissa, 8-bit exponent
        assertEquals(0x40000000L, Floats1750.encode(0.5, 23));
        assertEquals(0x40000001L, Floats1750.encode(1.0, 23));
        assertEquals(0x80000000L, Floats1750.encode(-1.0, 23));
        assertEquals(0x800000FFL, Floats1750.encode(-0.5, 23));
        assertEquals(0x7FFFFF7FL, Floats1750.encode(0x1p127 - 0x1p104, 23));
        assertEquals(0x40000080L, Floats1750.encode(0x1p-129, 23));
        assertEquals(0x7FFFFF80L, Floats1750.encode(0x1p-128 - 0x1p-151, 23));
        assertEquals(0xBFFFFF80L, Floats1750.encode(-0x1p-129 - 0x1p-151, 23));
        assertEquals(0x80000080L, Floats1750.encode(-0x1p-128, 23));
        assertEquals(0L, Floats1750.encode(0, 23));
        SplittableRandom r = new SplittableRandom(48);
        for (int digits : new int[] {23, 39}) {
            for (int i = 0; i < 10_000; i++) {
                double v = value(r, digits, 0, 120);
                assertEquals(v, Floats1750.decode(Floats1750.encode(v, digits), digits));
            }
        }
    }
}
