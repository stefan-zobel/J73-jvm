package org.j73.rt;

import java.math.BigInteger;

/**
 * Integer operations of compiled programs (5.1.1) on {@code long} values. A result that does not
 * fit in a {@code long} is outside the range of every integer type (MAXINTSIZE is at most 63), so
 * these methods report it through the site of the operation with its exact value, as the
 * interpreter does. Range checks against narrower types are generated inline.
 */
public final class Ints {

    private Ints() {}

    // ================================================================== int (types of at most 31 bits)

    /** S 31 + S 31 (or narrower): the overflow of an int is the range check of S 31. */
    public static int add(int a, int b, Site s) {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException e) {
            throw s.fail((long) a + b);
        }
    }

    public static int sub(int a, int b, Site s) {
        try {
            return Math.subtractExact(a, b);
        } catch (ArithmeticException e) {
            throw s.fail((long) a - b);
        }
    }

    public static int mul(int a, int b, Site s) {
        try {
            return Math.multiplyExact(a, b);
        } catch (ArithmeticException e) {
            throw s.fail((long) a * b);
        }
    }

    public static int neg(int a, Site s) {
        if (a == Integer.MIN_VALUE) {
            throw s.fail(-(long) a);
        }
        return -a;
    }

    public static int abs(int a, Site s) {
        if (a == Integer.MIN_VALUE) {
            throw s.fail(-(long) a);
        }
        return Math.abs(a);
    }

    public static int div(int a, int b, Site s, Site zero) {
        if (b == 0) {
            throw zero.fail();
        }
        if (b == -1 && a == Integer.MIN_VALUE) {
            throw s.fail(-(long) a);
        }
        return a / b;
    }

    public static int mod(int a, int b, Site zero) {
        if (b == 0) {
            throw zero.fail();
        }
        return b == -1 ? 0 : a % b;
    }

    // ================================================================== long

    public static long add(long a, long b, Site s) {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException e) {
            throw s.fail(BigInteger.valueOf(a).add(BigInteger.valueOf(b)));
        }
    }

    public static long sub(long a, long b, Site s) {
        try {
            return Math.subtractExact(a, b);
        } catch (ArithmeticException e) {
            throw s.fail(BigInteger.valueOf(a).subtract(BigInteger.valueOf(b)));
        }
    }

    public static long mul(long a, long b, Site s) {
        try {
            return Math.multiplyExact(a, b);
        } catch (ArithmeticException e) {
            throw s.fail(BigInteger.valueOf(a).multiply(BigInteger.valueOf(b)));
        }
    }

    public static long neg(long a, Site s) {
        if (a == Long.MIN_VALUE) {
            throw s.fail(BigInteger.valueOf(a).negate());
        }
        return -a;
    }

    public static long abs(long a, Site s) {
        if (a == Long.MIN_VALUE) {
            throw s.fail(BigInteger.valueOf(a).negate());
        }
        return Math.abs(a);
    }

    /** The quotient truncated towards zero; {@code zero} reports a zero divisor (5.1.1/C4). */
    public static long div(long a, long b, Site s, Site zero) {
        if (b == 0) {
            throw zero.fail();
        }
        if (b == -1 && a == Long.MIN_VALUE) {
            throw s.fail(BigInteger.valueOf(a).negate());
        }
        return a / b;
    }

    /** AA MOD BB = AA - (AA/BB)*BB (5.1.1). */
    public static long mod(long a, long b, Site zero) {
        if (b == 0) {
            throw zero.fail();
        }
        return b == -1 ? 0 : a % b;
    }

    /**
     * AA ** BB as ValueOps computes it; {@code s} reports a result outside the range of the
     * result type, {@code big} one too large to compute, {@code zero} zero to a negative power.
     */
    public static long pow(long a, long b, long min, long max, Site s, Site big, Site zero) {
        BigInteger x = BigInteger.valueOf(a);
        BigInteger r;
        if (b == 0) {
            r = BigInteger.ONE;
        } else if (b > 0) {
            if (a >= -1 && a <= 1) {
                r = a < 0 && (b & 1) == 0 ? BigInteger.ONE : x;
            } else if (b >= 1 << 16) {
                throw big.fail(a + " ** " + b);
            } else {
                r = x.pow((int) b);
            }
        } else {
            if (a == 0) {
                throw zero.fail();
            }
            r = Math.abs(a) == 1 ? BigInteger.valueOf(a < 0 && (b & 1) != 0 ? -1 : 1) : BigInteger.ZERO;
        }
        if (r.bitLength() > 63 || r.longValue() < min || r.longValue() > max) {
            throw s.fail(r);
        }
        return r.longValue();
    }

    /** A bit mask of the rightmost {@code n} bits (0 to 64). */
    public static long mask(int n) {
        return n >= 64 ? -1L : (1L << n) - 1;
    }
}
