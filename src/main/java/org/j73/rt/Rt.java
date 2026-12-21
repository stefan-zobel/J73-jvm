package org.j73.rt;

import java.math.BigDecimal;
import java.math.BigInteger;

/**
 * Support of compiled programs that is not arithmetic: cancellation, the procedures of J73IO whose
 * arguments or results need converting, and the machine-specific functions with their domain
 * checks.
 */
public final class Rt {

    private Rt() {}

    /** Ends the run if its thread was interrupted (the time limit; generated code polls this). */
    public static void poll() {
        if (Thread.currentThread().isInterrupted()) {
            throw new Signal.Timeout();
        }
    }

    // ================================================================== J73IO

    /** A text argument of a library procedure: the characters, at most {@code n} of them. */
    public static String text(byte[] b, int n) {
        return Chars.str(b.length > n ? java.util.Arrays.copyOf(b, n) : b);
    }

    /** A text argument padded with blanks or truncated to exactly {@code n} characters. */
    public static String padded(byte[] b, int n) {
        return Chars.str(Chars.convert(b, n));
    }

    public static BigDecimal decimal(double d) {
        return new BigDecimal(d);
    }

    public static BigInteger integer(long v) {
        return BigInteger.valueOf(v);
    }

    public static long ranint(Io io, long low, long high, Site s) {
        try {
            return io.ranint(low, high);
        } catch (Io.Failure e) {
            throw s.fail(e.getMessage());
        }
    }

    // ================================================================== machine-specific functions

    public static double sqrt(double x, Site domain) {
        if (x < 0) {
            throw domain.fail();
        }
        return Math.sqrt(x);
    }

    public static double asin(double x, Site domain) {
        if (Math.abs(x) > 1) {
            throw domain.fail();
        }
        return Math.asin(x);
    }

    public static double acos(double x, Site domain) {
        if (Math.abs(x) > 1) {
            throw domain.fail();
        }
        return Math.acos(x);
    }

    public static double ln(double x, Site domain) {
        if (x <= 0) {
            throw domain.fail();
        }
        return Math.log(x);
    }

    public static double log10(double x, Site domain) {
        if (x <= 0) {
            throw domain.fail();
        }
        return Math.log10(x);
    }

    public static double atan2(double y, double x, Site domain) {
        if (y == 0 && x == 0) {
            throw domain.fail();
        }
        return Math.atan2(y, x);
    }
}
