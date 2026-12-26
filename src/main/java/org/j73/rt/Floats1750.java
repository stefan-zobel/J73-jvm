package org.j73.rt;

import java.math.BigDecimal;
import org.j73.sema.Machine;

/**
 * Floating operations of compiled programs on machines with the MIL-STD-1750A floating formats: a
 * 24-bit (23 digits) or 40-bit (39 digits) two's complement mantissa and an 8-bit exponent. A value
 * of either format is held exactly in a {@code double}. Every operation computes the double result
 * together with the sign of its rounding error (exact sum, fused multiply-add) and truncates that
 * to the format's digits toward minus infinity, as the machine truncates every floating result
 * (MIL-STD-1750A 4.1.8) and as the interpreter truncates the exact value (5.1.2). Values of other
 * formats and results of library functions are rounded to the nearest value. The value set is zero,
 * the magnitudes from 0.5 x 2**-128 up to MAXFLOAT without -0.5 x 2**-128, and -2**127; anything
 * else violates 5.1.2/C1.
 */
public final class Floats1750 {

    private Floats1750() {}

    /** The magnitude 2**127: the bound of the exponent, reached only by -2**127. */
    private static final double TOP = 0x1p127;
    /**
     * FLOATUNDERFLOW: 0.5 x 2**-128. Its negation is not in the value set: a normalized negative
     * mantissa lies in [-1, -0.5), so that value would be -1 x 2**-129, below the least exponent.
     */
    private static final double LEAST = 0x1p-129;

    /** Whether a rounded value lies outside the value set. */
    static boolean bad(double r) {
        double a = Math.abs(r);
        return r != 0 && (a < LEAST || a > TOP || r == TOP || r == -LEAST);
    }

    /**
     * The value {@code s + e} rounded to {@code digits} binary digits, where {@code s} is a normal
     * double and {@code e} has the sign of the error of {@code s} (zero if {@code s} is exact). A
     * double rounding goes wrong only where {@code s} lies exactly halfway between two values of
     * the format; the error then decides.
     */
    static double round(double s, double e, int digits) {
        if (s == 0) {
            return s;
        }
        long bits = Double.doubleToRawLongBits(s);
        long unit = 1L << (53 - digits);
        long half = unit >>> 1;
        long low = bits & (unit - 1);
        long base = bits - low;
        boolean up;
        if (low != half) {
            up = low > half;
        } else if (e == 0) {
            up = (base & unit) != 0;
        } else {
            // the magnitude grows when the error has the sign of the value
            up = (e > 0) == (s > 0);
        }
        return Double.longBitsToDouble(up ? base + unit : base);
    }

    /**
     * The value {@code s + e} truncated toward minus infinity to {@code digits} binary digits, where
     * {@code s} is a normal double and {@code e} has the sign of the error of {@code s} (zero if
     * {@code s} is exact). The format's values are doubles, so no value of the format lies strictly
     * between {@code s} and the exact value; where {@code s} itself is one, the error decides.
     */
    static double truncate(double s, double e, int digits) {
        if (s == 0) {
            // not the negative zero of the double
            return 0;
        }
        long bits = Double.doubleToRawLongBits(s);
        long unit = 1L << (53 - digits);
        long low = bits & (unit - 1);
        // s truncated toward zero
        long base = bits - low;
        boolean below = low != 0 ? s < 0 : e < 0;
        if (!below) {
            return Double.longBitsToDouble(base);
        }
        // the next value of the format below base: a smaller magnitude if positive, a larger one if
        // negative (the bit patterns of doubles are ordered by magnitude)
        return Double.longBitsToDouble(s > 0 ? base - unit : base + unit);
    }

    private static double checked(double r, double a, double b, char op, int digits, Site s) {
        if (bad(r)) {
            BigDecimal x = new BigDecimal(a);
            BigDecimal y = new BigDecimal(b);
            BigDecimal v = switch (op) {
                case '+' -> x.add(y);
                case '-' -> x.subtract(y);
                case '*' -> x.multiply(y);
                default -> x.divide(y, Machine.quotientContext(digits, 'T'));
            };
            throw s.fail(Machine.roundFloat(v, digits, 'T'));
        }
        return r;
    }

    public static double add(double a, double b, int digits, Site s) {
        double r = a + b;
        double bb = r - a;
        double e = (a - (r - bb)) + (b - bb);
        return checked(truncate(r, e, digits), a, b, '+', digits, s);
    }

    public static double sub(double a, double b, int digits, Site s) {
        double r = a - b;
        double bb = r - a;
        double e = (a - (r - bb)) - (b + bb);
        return checked(truncate(r, e, digits), a, b, '-', digits, s);
    }

    public static double mul(double a, double b, int digits, Site s) {
        double r = a * b;
        double e = Math.fma(a, b, -r);
        return checked(truncate(r, e, digits), a, b, '*', digits, s);
    }

    public static double div(double a, double b, int digits, Site s, Site zero) {
        if (b == 0) {
            throw zero.fail();
        }
        double q = a / b;
        // the remainder a - q*b is exact; the true quotient is q + remainder/b
        double rem = Math.fma(-q, b, a);
        double e = rem == 0 ? 0 : (rem > 0) == (b > 0) ? 1 : -1;
        return checked(truncate(q, e, digits), a, b, '/', digits, s);
    }

    /**
     * -X (5.1.2): zero has no sign, and -2**127 and 0.5 x 2**-128 have no counterparts in the value
     * set.
     */
    public static double neg(double x, Site s) {
        double r = 0.0 - x;
        if (r >= TOP || r == -LEAST) {
            throw s.fail(new BigDecimal(r));
        }
        return r;
    }

    /** ABS(X), which is -X or +X (6.3.6). */
    public static double abs(double x, Site s) {
        return x < 0 ? neg(x, s) : x;
    }

    /** A value of another format or computed by a library function, rounded and checked (5.1.2). */
    public static double check(double v, int digits, Site s) {
        double r = round(v, 0, digits);
        if (bad(r)) {
            throw s.fail(new BigDecimal(r));
        }
        return r;
    }

    /** A value rounded to fewer digits in the given mode (7.0); {@code s} reports a result out of range. */
    public static double narrow(double v, int digits, char mode, Site s) {
        double r = mode == 'N' ? round(v, 0, digits) : Machine.roundFloat(new BigDecimal(v), digits, mode).doubleValue();
        if (bad(r)) {
            throw s.fail(new BigDecimal(r));
        }
        return r;
    }

    /** An integer converted to a floating type (7.0); every long lies in the value set. */
    public static double fromLong(long v, int digits, char mode) {
        if (Floats.exact(v, digits)) {
            return (double) v;
        }
        return Machine.roundFloat(new BigDecimal(v), digits, mode).doubleValue();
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
            p = BigDecimal.ONE.divide(p, Machine.quotientContext(digits, 'T'));
        }
        BigDecimal v = x < 0 && (n & 1) != 0 ? p.negate() : p;
        BigDecimal r = Machine.roundFloat(v, digits, 'T');
        // the exact bound: BigDecimal.valueOf gives the shortest decimal number, here a smaller one
        if (r.signum() != 0 && (r.abs().compareTo(new BigDecimal(TOP)) > 0
                || r.abs().compareTo(new BigDecimal(LEAST)) < 0)) {
            throw s.fail(r);
        }
        double d = r.doubleValue();
        if (bad(d)) {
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
        if (Double.isNaN(d) || Double.isInfinite(d) || d == 0 && x != 0) {
            // zero is the power of zero only: any other base gives a value too small for a double
            throw big.fail(Site.real(new BigDecimal(x)) + " ** " + Site.real(new BigDecimal(y)));
        }
        if (d != 0 && (Math.abs(d) < 0x1p-1000 || Math.abs(d) > 0x1p1000)) {
            // far outside the value set; the double may not be normal
            throw s.fail(Machine.roundFloat(new BigDecimal(d), digits, 'T'));
        }
        double r = truncate(d, 0, digits);
        if (bad(r)) {
            throw s.fail(new BigDecimal(r));
        }
        return r;
    }

    // ------------------------------------------------------------------ representation

    /** The bits of a value in the format of {@code digits} digits (MIL-STD-1750A, 4.1.5). */
    public static long encode(double x, int digits) {
        int mbits = digits <= 23 ? 24 : 40;
        long mant = 0;
        int exp = 0;
        if (x != 0) {
            // 2**(exp-1) <= |x| < 2**exp; -2**(exp-1) is -1 x 2**(exp-1)
            exp = Math.getExponent(x) + 1;
            if (x < 0 && Math.abs(x) == Math.scalb(1.0, exp - 1)) {
                exp--;
            }
            mant = (long) Math.scalb(x, mbits - 1 - exp);
        }
        long mm = mant & ((1L << mbits) - 1);
        long e = exp & 0xFF;
        if (mbits == 24) {
            return mm << 8 | e;
        }
        return (mm >>> 16) << 24 | e << 16 | (mm & 0xFFFF);
    }

    /** The value that bits in the format of {@code digits} digits represent. */
    public static double decode(long bits, int digits) {
        long mant;
        int exp;
        if (digits <= 23) {
            mant = (bits >>> 8 & 0xFFFFFF) << 40 >> 40;
            exp = (int) (bits << 56 >> 56);
            return Math.scalb((double) mant, exp - 23);
        }
        long hi = bits >>> 24 & 0xFFFFFF;
        long lo = bits & 0xFFFF;
        mant = (hi << 16 | lo) << 24 >> 24;
        exp = (int) ((bits >>> 16 & 0xFF) << 56 >> 56);
        return Math.scalb((double) mant, exp - 39);
    }
}
