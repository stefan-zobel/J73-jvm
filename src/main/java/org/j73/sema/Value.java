package org.j73.sema;

import java.math.BigDecimal;
import java.math.BigInteger;

/** A value known at compile time (1589C 5.0). */
public sealed interface Value {

    /** An integer value. */
    record Int(BigInteger value) implements Value {
        public static Int of(long v) {
            return new Int(BigInteger.valueOf(v));
        }

        @Override
        public String toString() {
            return value.toString();
        }
    }

    /**
     * A fixed or floating value. All such values of the target machine are binary fractions, so a
     * decimal number represents them exactly.
     */
    record Real(BigDecimal value) implements Value {
        @Override
        public String toString() {
            BigDecimal v = value.stripTrailingZeros();
            String s = v.scale() <= 0 ? v.setScale(1).toPlainString() : v.toPlainString();
            return s;
        }
    }

    /**
     * A bit string; bit 0 is the leftmost bit (6.1), which is the most significant bit of
     * {@code bits}.
     */
    record Bits(BigInteger bits, int size) implements Value {
        public Bits {
            if (bits.signum() < 0 || bits.bitLength() > size) {
                bits = bits.and(BigInteger.ONE.shiftLeft(size).subtract(BigInteger.ONE));
            }
        }

        /** Bit {@code i}, counted from the left. */
        public boolean bit(int i) {
            return bits.testBit(size - 1 - i);
        }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder("1B'");
            for (int i = 0; i < size; i++) {
                sb.append(bit(i) ? '1' : '0');
            }
            return sb.append('\'').toString();
        }
    }

    /** A character string. */
    record Chars(String value) implements Value {
        @Override
        public String toString() {
            return "'" + value.replace("'", "''") + "'";
        }
    }

    /** A status value: a status constant with its representation. */
    record Status(String constant, long rep) implements Value {
        @Override
        public String toString() {
            return "V(" + constant + ")";
        }
    }

    /** The pointer literal NULL. */
    record Null() implements Value {
        @Override
        public String toString() {
            return "NULL";
        }
    }

    /**
     * A pointer value computed at run time: an address in units of LOCSINWORD per word (2.1.1.7).
     * Address 0 is the representation of NULL.
     */
    record Pointer(long address) implements Value {
        @Override
        public String toString() {
            return address == 0 ? "NULL" : "LOC(" + address + ")";
        }
    }

    /** The value as an integer, if it is one. */
    default BigInteger asInteger() {
        return this instanceof Int i ? i.value() : null;
    }

    /** The value as a number (integer, fixed or floating), or null. */
    default BigDecimal asNumber() {
        return switch (this) {
            case Int i -> new BigDecimal(i.value());
            case Real r -> r.value();
            default -> null;
        };
    }
}
