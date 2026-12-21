package org.j73.sema;

import java.math.BigInteger;

/**
 * A dimension of a table (1589C 2.1.2.1).
 *
 * @param lower the lower bound: an integer or status value; for {@code *} zero
 * @param upper the upper bound; for {@code *} unknown (null)
 * @param type the type of the dimension (2.1.2.1)
 * @param star whether the dimension is {@code *}
 */
public record Dim(Value lower, Value upper, Type type, boolean star) {

    /** The number of elements, or -1 for a {@code *} dimension. */
    public long count() {
        if (star || lower == null || upper == null) {
            return -1;
        }
        return ordinal(upper) - ordinal(lower) + 1;
    }

    /** The position of a bound or index value on the dimension's scale. */
    public static long ordinal(Value v) {
        return switch (v) {
            case Value.Int i -> i.value().longValueExact();
            case Value.Status s -> s.rep();
            default -> 0;
        };
    }

    public boolean contains(Value index) {
        if (star || lower == null || upper == null) {
            return true;
        }
        long i = ordinal(index);
        return i >= ordinal(lower) && i <= ordinal(upper);
    }

    @Override
    public String toString() {
        return star ? "*" : lower + ":" + upper;
    }

    static Dim integer(long lower, long upper, Type type) {
        return new Dim(new Value.Int(BigInteger.valueOf(lower)), new Value.Int(BigInteger.valueOf(upper)), type, false);
    }
}
