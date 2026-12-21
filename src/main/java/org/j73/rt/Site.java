package org.j73.rt;

import java.math.BigDecimal;
import java.math.BigInteger;

/**
 * A place in a compiled program where a run-time rule is checked: the statement (as
 * {@code file:line:column}), the constraint, and the text around the offending value in the
 * message. A compiled class holds one constant of this class per check, and generated code passes
 * it only on the path where the check fails.
 */
public final class Site {

    public final String constraint;
    public final String prefix;
    public final String suffix;
    public final String where;
    /** The status constants and their representations, to show a status value; or null. */
    private final String[] names;
    private final long[] reps;

    public Site(String constraint, String prefix, String suffix, String where) {
        this(constraint, prefix, suffix, where, null, null);
    }

    public Site(String constraint, String prefix, String suffix, String where, String[] names, long[] reps) {
        this.constraint = constraint;
        this.prefix = prefix;
        this.suffix = suffix;
        this.where = where;
        this.names = names;
        this.reps = reps;
    }

    /** The error with the given value shown between prefix and suffix. */
    public J73Error fail(String value) {
        return new J73Error(constraint, prefix + value + suffix, where);
    }

    /** The error with no value in the message (prefix and suffix are the whole message). */
    public J73Error fail() {
        return new J73Error(constraint, prefix + suffix, where);
    }

    public J73Error fail(long value) {
        return fail(names == null ? Long.toString(value) : statusText(value));
    }

    public J73Error fail(BigInteger value) {
        return fail(value.toString());
    }

    /** The error showing a fixed or floating value as the interpreter shows it. */
    public J73Error fail(BigDecimal value) {
        return fail(real(value));
    }

    /** A fixed or floating value as {@code Value.Real} shows it. */
    public static String real(BigDecimal value) {
        BigDecimal v = value.stripTrailingZeros();
        return v.scale() <= 0 ? v.setScale(1).toPlainString() : v.toPlainString();
    }

    public String statusText(long rep) {
        for (int i = 0; i < reps.length; i++) {
            if (reps[i] == rep) {
                return "V(" + names[i] + ")";
            }
        }
        return "V(null)";
    }

    /** Checks that an integer lies from {@code min} to {@code max}; returns it. */
    /**
     * The entry number of index {@code i} of a dimension with lower bound {@code lo} and {@code n}
     * entries, checking the bounds (6.1/C7) with {@link java.util.Objects#checkIndex}, which the JIT
     * compiler can remove from counted loops. The compiler uses it only when |lo| and n are at most
     * 2**30, so that i - lo cannot wrap around into the range of entries.
     */
    public static int index(int i, int lo, int n, Site s) {
        // one unsigned compare covers both bounds; i - lo wraps for every index outside them
        int k = i - lo;
        if (Integer.compareUnsigned(k, n) >= 0) {
            throw s.fail(i);
        }
        return k;
    }

    public static int check(int v, int min, int max, Site s) {
        if (v < min || v > max) {
            throw s.fail(v);
        }
        return v;
    }

    public static long check(long v, long min, long max, Site s) {
        if (v < min || v > max) {
            throw s.fail(v);
        }
        return v;
    }

    /** Checks an index of a * dimension of {@code count} entries, whose bounds are 0 and count-1 (6.1). */
    public static long checkStar(long v, long count, Site s) {
        if (v < 0 || v >= count) {
            throw s.fail(v + " is outside the bounds 0:" + (count - 1));
        }
        return v;
    }

    /** Throws the error with the given value (for generated code, which needs a throw it can see). */
    public static J73Error range(long value, Site s) {
        throw s.fail(value);
    }

    /** Fails with a character string shown as a character literal (2.0). */
    public static J73Error chars(byte[] value, Site s) {
        throw s.fail("'" + Chars.str(value).replace("'", "''") + "'");
    }

    public static J73Error plain(Site s) {
        throw s.fail();
    }
}
