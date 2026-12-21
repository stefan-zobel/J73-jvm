package org.j73.rt;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import org.j73.sema.Machine;

/**
 * Floating operations of compiled programs on machines whose floating formats are IEEE 754
 * binary32 ({@code float}, 24 digits) and binary64 ({@code double}, 53 digits). The JVM rounds every
 * operation to the nearest value, ties to even, as the interpreter does (5.1.2). A result that
 * overflows, or that is not zero and below the smallest normalized value, violates 5.1.2/C1; the
 * message shows the exactly rounded value, computed again here on that path only.
 */
public final class Floats {

    private Floats() {}

    // A result is in range if it is zero or a normal finite value. The biased exponent field e is
    // 0 for zero and subnormal values and all ones for infinities; (e + 1) & ~1 (within the field)
    // is zero exactly for those two, so the common case costs one integer test. Zero is then
    // told apart on the rare path. NaN cannot arise: the operands are in range and a zero divisor
    // is reported before the division.

    private static boolean edge(float r) {
        return (((Float.floatToRawIntBits(r) >>> 23) + 1) & 0xFE) == 0;
    }

    private static boolean edge(double r) {
        return (((Double.doubleToRawLongBits(r) >>> 52) + 1) & 0x7FE) == 0;
    }

    private static boolean bad(float r) {
        return edge(r) && r != 0;
    }

    private static boolean bad(double r) {
        return edge(r) && r != 0;
    }

    private static J73Error fail(char op, double a, double b, int digits, Site s) {
        BigDecimal x = new BigDecimal(a);
        BigDecimal y = new BigDecimal(b);
        BigDecimal v = switch (op) {
            case '+' -> x.add(y);
            case '-' -> x.subtract(y);
            case '*' -> x.multiply(y);
            default -> x.divide(y, new MathContext(digits + 40));
        };
        return s.fail(Machine.roundFloat(v, digits, 'N'));
    }

    public static float add(float a, float b, Site s) {
        float r = a + b;
        if (bad(r)) {
            throw fail('+', a, b, 24, s);
        }
        return r;
    }

    public static float sub(float a, float b, Site s) {
        float r = a - b;
        if (bad(r)) {
            throw fail('-', a, b, 24, s);
        }
        return r;
    }

    public static float mul(float a, float b, Site s) {
        float r = a * b;
        if (edge(r) && (r != 0 || a != 0 && b != 0)) {
            throw fail('*', a, b, 24, s);
        }
        return r;
    }

    public static float div(float a, float b, Site s, Site zero) {
        if (b == 0) {
            throw zero.fail();
        }
        float r = a / b;
        if (edge(r) && (r != 0 || a != 0)) {
            throw fail('/', a, b, 24, s);
        }
        return r;
    }

    public static double add(double a, double b, Site s) {
        double r = a + b;
        if (bad(r)) {
            throw fail('+', a, b, 53, s);
        }
        return r;
    }

    public static double sub(double a, double b, Site s) {
        double r = a - b;
        if (bad(r)) {
            throw fail('-', a, b, 53, s);
        }
        return r;
    }

    public static double mul(double a, double b, Site s) {
        double r = a * b;
        if (edge(r) && (r != 0 || a != 0 && b != 0)) {
            throw fail('*', a, b, 53, s);
        }
        return r;
    }

    public static double div(double a, double b, Site s, Site zero) {
        if (b == 0) {
            throw zero.fail();
        }
        double r = a / b;
        if (edge(r) && (r != 0 || a != 0)) {
            throw fail('/', a, b, 53, s);
        }
        return r;
    }

    /** A value rounded to {@code digits} (24 or 53) binary digits in the given mode, as a double. */
    public static double round(BigDecimal v, int digits, char mode) {
        BigDecimal r = Machine.roundFloat(v, digits, mode);
        return digits <= 24 ? r.floatValue() : r.doubleValue();
    }

    /** Checks that a value converted or computed by a library function is in range; {@code s} reports it. */
    public static float checkF(double exact, float r, Site s) {
        if (bad(r)) {
            throw s.fail(Machine.roundFloat(new BigDecimal(exact), 24, 'N'));
        }
        return r;
    }

    public static double checkD(double r, Site s) {
        if (bad(r)) {
            throw s.fail(new BigDecimal(r));
        }
        return r;
    }

    /** The result of a library function: NaN and infinities are not floating values. */
    public static double function(double r, Site notFloat) {
        if (Double.isNaN(r) || Double.isInfinite(r)) {
            throw notFloat.fail();
        }
        return r;
    }

    /** An integer converted to a floating type of {@code digits} digits in the given mode (7.0). */
    public static double fromLong(long v, int digits, char mode) {
        if (mode == 'N') {
            return digits <= 24 ? (double) (float) v : (double) v;
        }
        if (exact(v, digits)) {
            // the mantissa holds the integer: no rounding in any mode
            return (double) v;
        }
        return round(new BigDecimal(v), digits, mode);
    }

    /** Whether the significant bits of an integer fit a mantissa of {@code digits} bits. */
    static boolean exact(long v, int digits) {
        if (v == 0) {
            return true;
        }
        if (v == Long.MIN_VALUE) {
            return true;
        }
        long a = Math.abs(v);
        return 64 - Long.numberOfLeadingZeros(a) - Long.numberOfTrailingZeros(a) <= digits;
    }

    /** A float of another type rounded in the given mode; {@code s} reports a result out of range. */
    public static double narrow(double v, int digits, char mode, Site s) {
        if (digits <= 24) {
            float f = (float) v;
            if (f == v && !bad(f)) {
                // the value is a float already
                return f;
            }
        }
        BigDecimal r = Machine.roundFloat(new BigDecimal(v), digits, mode);
        double d = digits <= 24 ? r.floatValue() : r.doubleValue();
        if (digits <= 24 ? bad((float) d) : bad(d)) {
            throw s.fail(r);
        }
        return d;
    }

    /**
     * A floating value converted to an integer: rounded (R), truncated towards zero (Z) or
     * truncated towards minus infinity; {@code s} reports a result outside the range of a long.
     */
    public static long toLong(double x, char mode, Site s) {
        double t = switch (mode) {
            case 'R' -> {
                double a = Math.abs(x);
                double f = Math.floor(a);
                yield Math.copySign(a - f >= 0.5 ? f + 1 : f, x);
            }
            case 'Z' -> x < 0 ? Math.ceil(x) : Math.floor(x);
            default -> Math.floor(x);
        };
        if (t >= 0x1p63 || t < -0x1p63) {
            throw s.fail(new BigDecimal(t).toBigIntegerExact());
        }
        return (long) t;
    }

    /** Compares an integer and a floating value exactly (5.2.1). */
    public static int compare(long a, double b) {
        if (a >= -(1L << 53) && a <= 1L << 53) {
            // the integer is a double exactly
            double d = a;
            return d < b ? -1 : d > b ? 1 : 0;
        }
        return new BigDecimal(a).compareTo(new BigDecimal(b));
    }

    /** X ** N with an integer power: the exact power, rounded once (5.1.2). */
    public static double powInt(double x, long n, int digits, Site s, Site big, Site zero) {
        if (n == 0) {
            return 1;
        }
        if (Math.abs(n) >= 1 << 16) {
            throw big.fail(Site.real(new BigDecimal(x)) + " ** " + n);
        }
        BigDecimal p = new BigDecimal(x).abs().pow((int) Math.abs(n));
        if (n < 0) {
            if (p.signum() == 0) {
                throw zero.fail();
            }
            p = BigDecimal.ONE.divide(p, new MathContext(digits + 40));
        }
        BigDecimal v = x < 0 && (n & 1) != 0 ? p.negate() : p;
        BigDecimal r = Machine.roundFloat(v, digits, 'N');
        double d = digits <= 24 ? r.floatValue() : r.doubleValue();
        if (digits <= 24 ? bad((float) d) : bad(d)) {
            throw s.fail(r);
        }
        return d;
    }

    /** X ** Y with a floating power (5.1.2). */
    public static double pow(double x, double y, int digits, Site s, Site big, Site negative) {
        if (x < 0) {
            throw negative.fail();
        }
        double d = Math.pow(x, y);
        if (Double.isNaN(d) || Double.isInfinite(d)) {
            throw big.fail(Site.real(new BigDecimal(x)) + " ** " + Site.real(new BigDecimal(y)));
        }
        BigDecimal r = Machine.roundFloat(new BigDecimal(d), digits, 'N');
        double v = digits <= 24 ? r.floatValue() : r.doubleValue();
        if (digits <= 24 ? bad((float) v) : bad(v)) {
            throw s.fail(r);
        }
        return v;
    }

    /** FLOOR and CEILING (machine-specific functions): {@code s} reports a result beyond MAXINTSIZE. */
    public static long floor(double x, boolean ceiling, long min, long max, Site s) {
        double t = ceiling ? Math.ceil(x) : Math.floor(x);
        if (t >= 0x1p63 || t < -0x1p63 || (long) t < min || (long) t > max) {
            throw s.fail(new BigDecimal(t).setScale(0, RoundingMode.UNNECESSARY).toBigInteger());
        }
        return (long) t;
    }
}
