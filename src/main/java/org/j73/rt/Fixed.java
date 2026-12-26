package org.j73.rt;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import org.j73.sema.Machine;

/**
 * Fixed operations of compiled programs (5.1.3, 7.0). A fixed value is a {@code long} V together
 * with a fraction e that the compiler knows for every formula: the value is V x 2**-e. Sums,
 * differences and products are exact, as in the interpreter; values are rounded only where the
 * interpreter rounds them (a conversion, a quotient, a store). Rounding follows the round-or-truncate
 * attribute: R rounds half away from zero, Z truncates towards zero, T and no attribute truncate
 * towards minus infinity. A range is given in units of the fraction of the value checked; a result
 * that does not fit a long lies outside every range, and its message shows the exact value.
 */
public final class Fixed {

    private Fixed() {}

    /** The value V x 2**-e. */
    static BigDecimal value(BigInteger v, int e) {
        return new BigDecimal(v).multiply(Machine.pow2(-e));
    }

    static BigDecimal value(long v, int e) {
        return value(BigInteger.valueOf(v), e);
    }

    /** The value V x 2**-e as a decimal (the result of a query). */
    public static BigDecimal decimal(long v, int e) {
        return value(v, e);
    }

    private static RoundingMode mode(char mode) {
        return switch (mode) {
            case 'R' -> RoundingMode.HALF_UP;
            case 'Z' -> RoundingMode.DOWN;
            default -> RoundingMode.FLOOR;
        };
    }

    /** The integer q / d rounded in the given mode. */
    static BigInteger divide(BigInteger q, BigInteger d, char mode) {
        return new BigDecimal(q).divide(new BigDecimal(d), 0, mode(mode)).toBigIntegerExact();
    }

    /** V x 2**-k rounded to an integer (k > 0), or V x 2**-k exactly (k <= 0). */
    static BigInteger rescale(BigInteger v, int k, char mode) {
        if (k <= 0) {
            return v.shiftLeft(-k);
        }
        return divide(v, BigInteger.ONE.shiftLeft(k), mode);
    }

    private static final long SMALL = 1L << 61;

    private static boolean fits(BigInteger r) {
        return r.bitLength() <= 63;
    }

    /**
     * V at fraction {@code e} at fraction {@code f}, rounded in the given mode. Throws the error of
     * {@code s} with the exact rescaled value when the result does not fit a long.
     */
    public static long rescale(long v, int e, int f, char mode, Site s) {
        int k = e - f;
        if (k == 0) {
            return v;
        }
        if (k < 0) {
            if (k > -63 && v >= -SMALL && v <= SMALL && (Math.abs(v) >>> (62 + k)) == 0) {
                return v << -k;
            }
        } else if (k <= 61 && v >= -SMALL && v <= SMALL) {
            switch (mode) {
                case 'R' -> {
                    long a = Math.abs(v);
                    long r = (a + (1L << (k - 1))) >> k;
                    return v < 0 ? -r : r;
                }
                case 'Z' -> {
                    return v >= 0 ? v >> k : -((-v) >> k);
                }
                default -> {
                    return v >> k;
                }
            }
        }
        BigInteger r = rescale(BigInteger.valueOf(v), k, mode);
        if (!fits(r)) {
            throw s.fail(value(r, f));
        }
        return r.longValue();
    }

    /**
     * V at fraction {@code e} rounded in the given mode to the fraction {@code f} of a field of
     * {@code width} bits, which must be able to hold the result (2.1.1.3, 7.0).
     */
    public static long toField(long v, int e, int f, char mode, int width, Site s) {
        long r = rescale(v, e, f, mode, s);
        if (r << (64 - width) >> (64 - width) != r) {
            throw s.fail(value(r, f));
        }
        return r;
    }

    /** Checks that V at fraction {@code e} lies from {@code lo} to {@code hi}; returns it. */
    public static long check(long v, long lo, long hi, int e, Site s) {
        if (v < lo || v > hi) {
            throw s.fail(value(v, e));
        }
        return v;
    }

    /** A value converted to fraction {@code f} in the given mode and checked against a range at {@code f} (7.0). */
    public static long convert(long v, int e, int f, char mode, long lo, long hi, Site s) {
        long r = rescale(v, e, f, mode, s);
        if (r < lo || r > hi) {
            throw s.fail(value(r, f));
        }
        return r;
    }

    public static long add(long a, long b, long lo, long hi, int e, Site s) {
        long r = a + b;
        if (((a ^ r) & (b ^ r)) < 0) {
            throw s.fail(value(BigInteger.valueOf(a).add(BigInteger.valueOf(b)), e));
        }
        if (r < lo || r > hi) {
            throw s.fail(value(r, e));
        }
        return r;
    }

    public static long sub(long a, long b, long lo, long hi, int e, Site s) {
        long r = a - b;
        if (((a ^ b) & (a ^ r)) < 0) {
            throw s.fail(value(BigInteger.valueOf(a).subtract(BigInteger.valueOf(b)), e));
        }
        if (r < lo || r > hi) {
            throw s.fail(value(r, e));
        }
        return r;
    }

    public static long neg(long a, long lo, long hi, int e, Site s) {
        if (a == Long.MIN_VALUE) {
            throw s.fail(value(BigInteger.valueOf(a).negate(), e));
        }
        long r = -a;
        if (r < lo || r > hi) {
            throw s.fail(value(r, e));
        }
        return r;
    }

    /** A product (of two fixed values, or of a fixed value and an integer) at fraction {@code e}. */
    public static long mul(long a, long b, long lo, long hi, int e, Site s) {
        long high = Math.multiplyHigh(a, b);
        long r = a * b;
        if (high != (r >> 63)) {
            throw s.fail(value(BigInteger.valueOf(a).multiply(BigInteger.valueOf(b)), e));
        }
        if (r < lo || r > hi) {
            throw s.fail(value(r, e));
        }
        return r;
    }

    public static long abs(long a, long lo, long hi, int e, Site s) {
        return a < 0 ? neg(a, lo, hi, e, s) : check(a, lo, hi, e, s);
    }

    // The operand of a conversion may exceed its own type (5.1.3): it is exact, of any size.

    /** An exact value at fraction {@code e} converted to fraction {@code f} (7.0). */
    private static long convert(BigInteger v, int e, int f, char mode, long lo, long hi, Site s) {
        BigInteger q = rescale(v, e - f, mode);
        if (!fits(q) || q.longValue() < lo || q.longValue() > hi) {
            throw s.fail(value(q, f));
        }
        return q.longValue();
    }

    /** The exact sum at fraction {@code e} converted to fraction {@code f} (7.0). */
    public static long addConvert(long a, long b, int e, int f, char mode, long lo, long hi, Site s) {
        long r = a + b;
        if (((a ^ r) & (b ^ r)) < 0) {
            return convert(BigInteger.valueOf(a).add(BigInteger.valueOf(b)), e, f, mode, lo, hi, s);
        }
        return convert(r, e, f, mode, lo, hi, s);
    }

    /** The exact difference at fraction {@code e} converted to fraction {@code f} (7.0). */
    public static long subConvert(long a, long b, int e, int f, char mode, long lo, long hi, Site s) {
        long r = a - b;
        if (((a ^ b) & (a ^ r)) < 0) {
            return convert(BigInteger.valueOf(a).subtract(BigInteger.valueOf(b)), e, f, mode, lo, hi, s);
        }
        return convert(r, e, f, mode, lo, hi, s);
    }

    /**
     * A fixed value at fraction {@code ea} divided by an integer, truncated towards zero at fraction
     * {@code e} (5.1.3) and converted to fraction {@code f} (7.0).
     */
    public static long divIntConvert(long a, int ea, long n, int e, int f, char mode, long lo, long hi, Site s,
            Site zero) {
        if (n == 0) {
            throw zero.fail();
        }
        if (ea == e && (a != Long.MIN_VALUE || n != -1)) {
            return convert(a / n, e, f, mode, lo, hi, s);
        }
        BigInteger q = divide(BigInteger.valueOf(a).shiftLeft(Math.max(0, e - ea)),
                BigInteger.valueOf(n).shiftLeft(Math.max(0, ea - e)), 'Z');
        return convert(q, e, f, mode, lo, hi, s);
    }

    /** The exact product at fraction {@code e} converted to fraction {@code f} (7.0): the operand of a conversion. */
    public static long mulConvert(long a, long b, int e, int f, char mode, long lo, long hi, Site s) {
        long high = Math.multiplyHigh(a, b);
        long p = a * b;
        if (high == (p >> 63)) {
            return convert(p, e, f, mode, lo, hi, s);
        }
        return convert(BigInteger.valueOf(a).multiply(BigInteger.valueOf(b)), e, f, mode, lo, hi, s);
    }

    /**
     * A fixed value at fraction {@code e} divided by an integer, truncated towards zero at fraction
     * {@code f} (5.1.3); checked against a range at {@code f}.
     */
    public static long divInt(long a, int e, long n, int f, long lo, long hi, Site s, Site zero) {
        if (n == 0) {
            throw zero.fail();
        }
        BigInteger q = divide(BigInteger.valueOf(a).shiftLeft(Math.max(0, f - e)),
                BigInteger.valueOf(n).shiftLeft(Math.max(0, e - f)), 'Z');
        if (!fits(q) || q.longValue() < lo || q.longValue() > hi) {
            throw s.fail(value(q, f));
        }
        return q.longValue();
    }

    /** The fast path of {@link #divInt} when the fractions agree. */
    public static long divInt(long a, long n, long lo, long hi, int f, Site s, Site zero) {
        if (n == 0) {
            throw zero.fail();
        }
        if (a == Long.MIN_VALUE && n == -1) {
            throw s.fail(value(BigInteger.valueOf(a).negate(), f));
        }
        long q = a / n;
        if (q < lo || q > hi) {
            throw s.fail(value(q, f));
        }
        return q;
    }

    /**
     * The quotient of two values (fractions {@code ea} and {@code eb}) converted to fraction
     * {@code f} in the given mode (5.1.3, 7.0); checked against a range at {@code f}.
     */
    public static long quotient(long a, int ea, long b, int eb, int f, char mode, long lo, long hi, Site s,
            Site zero) {
        if (b == 0) {
            throw zero.fail();
        }
        int sh = f + eb - ea;
        BigInteger q = divide(BigInteger.valueOf(a).shiftLeft(Math.max(0, sh)),
                BigInteger.valueOf(b).shiftLeft(Math.max(0, -sh)), mode);
        if (!fits(q) || q.longValue() < lo || q.longValue() > hi) {
            throw s.fail(value(q, f));
        }
        return q.longValue();
    }

    /**
     * An integer converted to fraction {@code f} and checked (7.0). It is rounded in the given mode
     * where {@code f} is negative; otherwise the result is exact.
     */
    public static long fromLong(long n, int f, char mode, long lo, long hi, Site s) {
        long r = rescale(n, 0, f, mode, s);
        if (r < lo || r > hi) {
            throw s.fail(value(r, f));
        }
        return r;
    }

    /** A floating value converted to fraction {@code f} in the given mode, and checked (7.0). */
    public static long fromDouble(double x, int f, char mode, long lo, long hi, Site s) {
        double y = Math.scalb(x, f);
        long r;
        if (Math.abs(y) < 0x1p62) {
            double t = switch (mode) {
                case 'R' -> {
                    double a = Math.abs(y);
                    double fl = Math.floor(a);
                    yield Math.copySign(a - fl >= 0.5 ? fl + 1 : fl, y);
                }
                case 'Z' -> y < 0 ? Math.ceil(y) : Math.floor(y);
                default -> Math.floor(y);
            };
            r = (long) t;
        } else {
            BigInteger q = new BigDecimal(x).multiply(Machine.pow2(f)).setScale(0, mode(mode)).toBigInteger();
            if (!fits(q)) {
                throw s.fail(value(q, f));
            }
            r = q.longValue();
        }
        if (r < lo || r > hi) {
            throw s.fail(value(r, f));
        }
        return r;
    }

    /** A value converted to an integer in the given mode (7.0); {@code s} reports a result beyond a long. */
    public static long toLong(long v, int e, char mode, Site s) {
        if (e <= 0) {
            BigInteger r = BigInteger.valueOf(v).shiftLeft(-e);
            if (!fits(r)) {
                throw s.fail(r);
            }
            return r.longValue();
        }
        return rescale(BigInteger.valueOf(v), e, mode).longValue();
    }

    /** A value converted to a floating value of {@code digits} digits in the given mode (7.0). */
    public static double toDouble(long v, int e, int digits, char mode) {
        if (Floats.exact(v, digits)) {
            return Math.scalb((double) v, -e);
        }
        return Machine.roundFloat(value(v, e), digits, mode).doubleValue();
    }

    /** The bits of the representation with {@code f} fraction bits (7.0), before masking. */
    public static long bits(long v, int e, int f) {
        int k = e - f;
        if (k >= 64) {
            return v < 0 ? -1 : 0;
        }
        if (k >= 0) {
            return v >> k;
        }
        return -k >= 64 ? 0 : v << -k;
    }

    /** Compares two values with fractions {@code ea} and {@code eb} exactly (5.2.1). */
    public static int compare(long a, int ea, long b, int eb) {
        if (ea == eb) {
            return Long.compare(a, b);
        }
        int k = Math.abs(ea - eb);
        long x = ea < eb ? a : b;
        if (k < 62 && Math.abs(x) < 1L << (62 - k)) {
            return ea < eb ? Long.compare(a << k, b) : Long.compare(a, b << k);
        }
        return value(a, ea).compareTo(value(b, eb));
    }
}
