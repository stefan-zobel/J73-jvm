package org.j73.sema;

import static org.j73.lex.TokenKind.*;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import org.j73.lex.TokenKind;

/**
 * The value rules of formulas and conversions (1589C 5.1, 5.2, 7.0), shared by the compile-time
 * evaluation of the semantic analysis and by the interpreter, so that both compute the same
 * values.
 *
 * <p>Values are exact: integers are {@link BigInteger}s, fixed and floating values
 * {@link BigDecimal}s. A floating result is rounded to the implemented precision of its type
 * (5.1.2 leaves the approximation to the implementation; this implementation rounds to nearest,
 * ties to even, and truncates toward minus infinity on the MIL-STD-1750A formats, see
 * {@link Machine#floatResultMode}); a fixed result is exact until it is converted or stored.
 *
 * <p>A violated rule is reported by a {@link Violation} whose message cites the section. A method
 * returns null when a value cannot be determined without the machine's representation of the
 * operand (for example an address converted to an integer).
 */
public final class ValueOps {

    /** A violated value rule; the message cites the section of the standard. */
    public static final class Violation extends RuntimeException {
        private static final long serialVersionUID = 1L;

        /** The constraint, as {@code section/Cn}, or null if the rule is no numbered constraint. */
        public final String constraint;

        public Violation(String constraint, String message) {
            super(message, null, false, false);
            this.constraint = constraint;
        }
    }

    private final Machine m;
    private final Types types;

    public ValueOps(Machine machine, Types types) {
        this.m = machine;
        this.types = types;
    }

    public Machine machine() {
        return m;
    }

    public Types types() {
        return types;
    }

    // ================================================================== integer (5.1.1)

    /**
     * The exact value of an integer operation (5.1.1); null for an exponentiation whose result is
     * too large to compute.
     */
    public Value.Int integer(TokenKind op, BigInteger x, BigInteger y) {
        switch (op) {
            case PLUS -> {
                return new Value.Int(x.add(y));
            }
            case MINUS -> {
                return new Value.Int(x.subtract(y));
            }
            case STAR -> {
                return new Value.Int(x.multiply(y));
            }
            case SLASH, MOD -> {
                if (y.signum() == 0) {
                    // @constraint 5.1.1/C4
                    throw new Violation("5.1.1/C4", "the right operand of " + (op == SLASH ? "/" : "MOD")
                            + " must be non-zero (5.1.1)");
                }
                // quotient truncated towards zero; AA MOD BB = AA - (AA/BB)*BB (5.1.1)
                BigInteger q = x.divide(y);
                return new Value.Int(op == SLASH ? q : x.subtract(q.multiply(y)));
            }
            case POWER -> {
                if (y.signum() == 0) {
                    return Value.Int.of(1);
                }
                if (y.signum() > 0) {
                    if (x.abs().compareTo(BigInteger.ONE) <= 0) {
                        return new Value.Int(x.signum() < 0 && !y.testBit(0) ? BigInteger.ONE : x);
                    }
                    if (y.bitLength() > 16) {
                        return null;
                    }
                    return new Value.Int(x.pow(y.intValueExact()));
                }
                // 1 / (base ** abs(power)), truncated: zero unless the base is 1 or -1 (5.1.1)
                if (x.signum() == 0) {
                    throw new Violation("5.1.1/C4", "zero raised to a negative power divides by zero (5.1.1)");
                }
                if (x.abs().equals(BigInteger.ONE)) {
                    return new Value.Int(x.signum() < 0 && y.testBit(0) ? BigInteger.ONE.negate() : BigInteger.ONE);
                }
                return Value.Int.of(0);
            }
            default -> throw new IllegalArgumentException("integer operator " + op);
        }
    }

    /** Requires an integer value to lie in the range of its type (5.1.1). */
    public void checkInteger(Type.Int t, BigInteger v) {
        if (!Machine.inRange(t, v)) {
            // @constraint 5.1.1/C1
            throw new Violation("5.1.1/C1", "the value " + v + " is outside the range of " + t + " (5.1.1)");
        }
    }

    // ================================================================== floating (5.1.2)

    /** The number of digits to which a floating result of type {@code t} is rounded. */
    public int floatDigits(Type.Float t) {
        return Math.max(m.implFloat(t.precision()), t.precision());
    }

    /**
     * The value of a floating operation (5.1.2), rounded to the implemented precision of {@code t};
     * {@code integerPower} tells that the right operand of ** is an integer. Null if the result
     * cannot be computed.
     */
    public Value.Real floating(TokenKind op, BigDecimal x, BigDecimal y, boolean integerPower, Type.Float t) {
        int digits = floatDigits(t);
        char mode = m.floatResultMode();
        BigDecimal v;
        switch (op) {
            case PLUS -> v = x.add(y);
            case MINUS -> v = x.subtract(y);
            case STAR -> v = x.multiply(y);
            case SLASH -> {
                if (y.signum() == 0) {
                    // @constraint 5.1.2/C7
                    throw new Violation("5.1.2/C7", "the divisor must be non-zero (5.1.2)");
                }
                v = x.divide(y, Machine.quotientContext(digits, mode));
            }
            case POWER -> {
                if (integerPower) {
                    BigInteger n = y.toBigIntegerExact();
                    if (n.abs().bitLength() > 16) {
                        return null;
                    }
                    BigDecimal p = x.abs().pow(n.abs().intValue());
                    if (n.signum() < 0) {
                        if (p.signum() == 0) {
                            throw new Violation("5.1.2/C7", "zero raised to a negative power divides by zero (5.1.2)");
                        }
                        p = BigDecimal.ONE.divide(p, Machine.quotientContext(digits, mode));
                    }
                    v = x.signum() < 0 && n.testBit(0) ? p.negate() : p;
                } else {
                    if (x.signum() < 0) {
                        // @constraint 5.1.2/C4
                        throw new Violation("5.1.2/C4", "the base of a floating exponentiation with a floating power"
                                + " must not be negative (5.1.2)");
                    }
                    double d = Math.pow(x.doubleValue(), y.doubleValue());
                    if (Double.isNaN(d) || Double.isInfinite(d) || d == 0 && x.signum() != 0) {
                        // zero is the power of zero only: any other base gives a value too small for a double
                        return null;
                    }
                    v = new BigDecimal(d);
                }
            }
            default -> throw new IllegalArgumentException("floating operator " + op);
        }
        return new Value.Real(Machine.roundFloat(v, digits, mode));
    }

    /** Requires a floating value to lie in the value set of its type (5.1.2). */
    public void checkFloat(Type.Float t, BigDecimal v) {
        if (!m.inFloatRange(v, t.precision())) {
            // @constraint 5.1.2/C1
            throw new Violation("5.1.2/C1", "the value " + new Value.Real(v) + " is outside the range of " + t
                    + " (5.1.2)");
        }
    }

    /**
     * Requires the negation or the absolute value of a floating value to lie in the value set of its
     * type (5.1.2, 6.3.6). Only the two ends can lie outside: MINFLOAT of the MIL-STD-1750A formats
     * is -2**127, and 2**127 exceeds MAXFLOAT; FLOATUNDERFLOW is 2**-129, and -2**-129 is no value.
     */
    public void checkNegated(Type.Float t, BigDecimal v) {
        int digits = floatDigits(t);
        if (v.compareTo(m.maxFloat(digits)) > 0 || v.negate().compareTo(m.floatUnderflow(digits)) == 0) {
            checkFloat(t, v);
        }
    }

    // ================================================================== fixed (5.1.3)

    /** The number of fraction bits of the implemented precision of a fixed type (2.1.1.3). */
    public int fixedFraction(Type.Fixed t) {
        int impl = m.implFixed(t.scale(), t.fraction());
        return impl < 0 ? t.fraction() : impl - t.scale();
    }

    /**
     * The value of a fixed operation of result type {@code t} (5.1.3): sums, differences and
     * products are exact; a fixed value divided by an integer has the numerator's type and is
     * truncated towards zero.
     */
    public Value.Real fixed(TokenKind op, BigDecimal x, BigDecimal y, Type.Fixed t) {
        return switch (op) {
            case PLUS -> new Value.Real(x.add(y));
            case MINUS -> new Value.Real(x.subtract(y));
            case STAR -> new Value.Real(x.multiply(y));
            case SLASH -> {
                if (y.signum() == 0) {
                    // @constraint 5.1.3/C5
                    throw new Violation("5.1.3/C5", "the divisor must be non-zero (5.1.3)");
                }
                yield new Value.Real(Machine.roundFixed(quotient(x, y), fixedFraction(t), 'Z'));
            }
            default -> throw new IllegalArgumentException("fixed operator " + op);
        };
    }

    /**
     * The decimal places of a quotient. The implemented precision of a fixed type has at most 63
     * bits and the scale is at least -127, so its values and the midpoints between them have at most
     * 191 fraction bits, and as many decimal places.
     */
    private static final int QUOTIENT_PLACES = 200;

    /**
     * The quotient of two numbers, to be rounded or truncated to a fixed type. An exact quotient that
     * needs more than {@link #QUOTIENT_PLACES} decimal places is replaced by a number between the same
     * two neighboring multiples of 10**-200, so that every rounding gives the result of the exact one.
     */
    private static BigDecimal quotient(BigDecimal x, BigDecimal y) {
        BigDecimal q = x.divide(y, QUOTIENT_PLACES, RoundingMode.DOWN);
        if (q.multiply(y).compareTo(x) == 0) {
            return q.stripTrailingZeros();
        }
        BigDecimal rest = BigDecimal.ONE.movePointLeft(QUOTIENT_PLACES + 1);
        return x.signum() == y.signum() ? q.add(rest) : q.subtract(rest);
    }

    /** The quotient with a fixed divisor, the operand of a fixed conversion (5.1.3). */
    public Value.Real fixedQuotient(BigDecimal x, BigDecimal y) {
        if (y.signum() == 0) {
            // @constraint 5.1.3/C5
            throw new Violation("5.1.3/C5", "the divisor must be non-zero (5.1.3)");
        }
        return new Value.Real(quotient(x, y));
    }

    /**
     * Requires a fixed value to lie in the range of the implemented precision of its type, unless it
     * is the operand of a fixed conversion (5.1.3).
     */
    public void checkFixed(Type.Fixed t, BigDecimal v) {
        int pp = Math.max(m.implFixed(t.scale(), t.fraction()), t.precision());
        int ff = pp - t.scale();
        if (v.compareTo(Machine.maxFixed(t.scale(), ff)) > 0 || v.compareTo(Machine.minFixed(t.scale(), ff)) < 0) {
            // @constraint 5.1.3/C1
            throw new Violation("5.1.3/C1", "the value " + new Value.Real(v) + " is outside the range of " + t
                    + " (5.1.3)");
        }
    }

    // ================================================================== relations and bits (5.2)

    /** Compares two values of the same class (5.2.1), or returns null. */
    public static Integer compare(Value x, Value y) {
        return switch (x) {
            case Value.Int i when y instanceof Value.Int j -> i.value().compareTo(j.value());
            case Value.Int i when y.asNumber() != null -> new BigDecimal(i.value()).compareTo(y.asNumber());
            case Value.Real i when y.asNumber() != null -> i.value().compareTo(y.asNumber());
            case Value.Chars c when y instanceof Value.Chars d -> {
                int n = Math.max(c.value().length(), d.value().length());
                yield pad(c.value(), n).compareTo(pad(d.value(), n));
            }
            case Value.Bits b when y instanceof Value.Bits d -> b.bits().equals(d.bits()) ? 0 : 1;
            case Value.Status st when y instanceof Value.Status d -> Long.compare(st.rep(), d.rep());
            case Value.Null n when y instanceof Value.Null -> 0;
            case Value.Null n when y instanceof Value.Pointer p -> p.address() == 0 ? 0 : 1;
            case Value.Pointer p when y instanceof Value.Null -> p.address() == 0 ? 0 : 1;
            case Value.Pointer p when y instanceof Value.Pointer q -> Long.compare(p.address(), q.address());
            default -> null;
        };
    }

    /** The result of a relational operator, given the comparison (5.2.1). */
    public static boolean relation(TokenKind op, int c) {
        return switch (op) {
            case EQ -> c == 0;
            case NE -> c != 0;
            case LT -> c < 0;
            case GT -> c > 0;
            case LE -> c <= 0;
            case GE -> c >= 0;
            default -> throw new IllegalArgumentException("relational operator " + op);
        };
    }

    private static String pad(String s, int n) {
        return s.length() >= n ? s : s + " ".repeat(n - s.length());
    }

    /** AND, OR, XOR or EQV of two bit strings; the shorter is padded on the left with zeros (5.2). */
    public static Value.Bits logical(TokenKind op, Value.Bits x, Value.Bits y, int size) {
        BigInteger bx = x.bits();
        BigInteger by = y.bits();
        BigInteger res = switch (op) {
            case AND -> bx.and(by);
            case OR -> bx.or(by);
            case XOR -> bx.xor(by);
            default -> bx.xor(by).not();
        };
        return new Value.Bits(res, size);
    }

    // ================================================================== conversions (7.0)

    /**
     * The value of a value converted to another type (7.0); null if the value depends on the
     * machine's representation of the operand.
     *
     * @param implicit whether the conversion is implicit
     */
    public Value convert(Value v, Type from, Type to, char rounding, boolean implicit) {
        switch (to) {
            case Type.Int t -> {
                BigInteger r = switch (v) {
                    case Value.Int i -> i.value();
                    case Value.Real x -> Machine.roundInteger(x.value(), rounding);
                    case Value.Bits b -> {
                        long size = types.bitSize(t);
                        BigInteger raw = b.bits();
                        yield t.signed() && raw.testBit((int) size - 1) ? raw.subtract(BigInteger.ONE.shiftLeft((int) size))
                                : raw;
                    }
                    default -> null;
                };
                if (r == null) {
                    return null;
                }
                if (!Machine.inRange(t, r)) {
                    throw new Violation("7.0", "the value " + r + " is not in the range of " + t + ", so the conversion"
                            + " is illegal (7.0)");
                }
                return new Value.Int(r);
            }
            case Type.Float t -> {
                if (v instanceof Value.Bits b) {
                    return floatOfBits(b, t);
                }
                BigDecimal n = v.asNumber();
                if (n == null) {
                    return null;
                }
                BigDecimal r = Machine.roundFloat(n, floatDigits(t), implicit ? 'N' : rounding);
                if (!m.inFloatRange(r, t.precision())) {
                    throw new Violation("7.0", "the value " + new Value.Real(r) + " is not in the range of " + t
                            + " (7.0)");
                }
                return new Value.Real(r);
            }
            case Type.Fixed t -> {
                BigDecimal n = switch (v) {
                    case Value.Bits b -> {
                        long size = types.bitSize(t);
                        BigInteger raw = b.bits();
                        BigInteger signed = raw.testBit((int) size - 1) ? raw.subtract(BigInteger.ONE.shiftLeft((int) size))
                                : raw;
                        yield new BigDecimal(signed).multiply(Machine.pow2(-t.fraction()));
                    }
                    default -> v.asNumber();
                };
                if (n == null) {
                    return null;
                }
                BigDecimal r = implicit ? n : Machine.roundFixed(n, fixedFraction(t), rounding);
                if (!inFixedRange(t, r)) {
                    throw new Violation("7.0", "the value " + new Value.Real(r) + " is not in the range of " + t
                            + " (7.0)");
                }
                return new Value.Real(r);
            }
            case Type.Bit t -> {
                Value.Bits rep = representation(v, from);
                if (rep == null) {
                    return null;
                }
                return new Value.Bits(rep.bits(), t.size());
            }
            case Type.Char t -> {
                String s = switch (v) {
                    case Value.Chars c -> c.value();
                    case Value.Bits b -> decodeChars(b);
                    default -> null;
                };
                if (s == null) {
                    return null;
                }
                return new Value.Chars(s.length() >= t.size() ? s.substring(0, t.size())
                        : s + " ".repeat(t.size() - s.length()));
            }
            case Type.Status t -> {
                if (v instanceof Value.Status st) {
                    return st.constant() != null && t.list().contains(st.constant())
                            ? new Value.Status(st.constant(), t.list().rep(st.constant())) : null;
                }
                if (v instanceof Value.Bits b) {
                    long rep = b.bits().longValue();
                    if (t.list().signed() && b.bits().testBit(b.size() - 1)) {
                        rep -= 1L << b.size();
                    }
                    String c = t.list().constantWithRep(rep);
                    if (c == null) {
                        throw new Violation("7.0", "the bit string " + b + " is not the representation of a status"
                                + " constant of " + t + " (7.0)");
                    }
                    return new Value.Status(c, rep);
                }
                return null;
            }
            case Type.Pointer t -> {
                return v instanceof Value.Null || v instanceof Value.Pointer ? v : null;
            }
            default -> {
                return null;
            }
        }
    }

    /**
     * The floating value that a bit string represents (7.0). A value too small to be normalized is
     * accepted where the machine can represent it: IEEE 754 can, the MIL-STD-1750A formats cannot.
     */
    private Value floatOfBits(Value.Bits b, Type.Float t) {
        int digits = floatDigits(t);
        BigDecimal r = m.bitsToFloat(b.bits(), digits);
        if (r == null) {
            throw new Violation(null, noFloatingValue(b.bits()));
        }
        if (m.floatFormat(digits).twosComplement() && !m.inFloatRange(r, t.precision())) {
            throw new Violation("7.0", "the value " + new Value.Real(r) + " is not in the range of " + t + " (7.0)");
        }
        return new Value.Real(r);
    }

    /** The message for a bit string that represents no number. */
    public static String noFloatingValue(BigInteger bits) {
        return "the bits " + bits.toString(16) + " do not represent a floating value";
    }

    /**
     * The two's complement integer that a field of {@code width} bits holds after a store of the
     * fixed value {@code v}: v rounded or truncated once to the fraction bits of the field, with the
     * attribute of the variable (2.1.1.3, 4.1). A value that rounding takes beyond the largest value
     * of the field is no value of the type, so the store is illegal.
     */
    public static BigInteger fieldValue(Type.Fixed t, BigDecimal v, int width, char rounding) {
        int fraction = width - 1 - t.scale();
        BigDecimal r = Machine.roundFixed(v, fraction, rounding);
        BigInteger units = r.multiply(Machine.pow2(fraction)).toBigInteger();
        if (units.bitLength() > width - 1) {
            throw new Violation("7.0", "the value " + new Value.Real(r) + " is not in the range of " + t + " (7.0)");
        }
        return units;
    }

    /** Whether a fixed value lies in the range of a fixed type (2.1.1.3). */
    public static boolean inFixedRange(Type.Fixed t, BigDecimal v) {
        return v.compareTo(Machine.maxFixed(t.scale(), t.fraction())) <= 0
                && v.compareTo(Machine.minFixed(t.scale(), t.fraction())) >= 0;
    }

    /** The bit representation of a value (7.0), or null if it depends on the machine's formats. */
    public Value.Bits representation(Value v, Type t) {
        return switch (v) {
            case Value.Bits b -> b;
            case Value.Int i -> {
                long size = types.bitSize(t instanceof Type.Int ? t : m.literalType(i.value()));
                yield new Value.Bits(i.value().and(BigInteger.ONE.shiftLeft((int) size).subtract(BigInteger.ONE)),
                        (int) size);
            }
            case Value.Real r when t instanceof Type.Fixed f -> {
                long size = types.bitSize(f);
                BigInteger scaled = r.value().multiply(Machine.pow2(f.fraction())).setScale(0,
                        RoundingMode.FLOOR).toBigInteger();
                yield new Value.Bits(scaled, (int) size);
            }
            case Value.Real r when t instanceof Type.Float f ->
                new Value.Bits(m.floatToBits(r.value(), floatDigits(f)), (int) types.bitSize(f));
            case Value.Chars c -> {
                BigInteger bits = BigInteger.ZERO;
                for (char ch : c.value().toCharArray()) {
                    bits = bits.shiftLeft(m.bitsInByte).or(BigInteger.valueOf(ch & ((1 << m.bitsInByte) - 1)));
                }
                yield new Value.Bits(bits, c.value().length() * m.bitsInByte);
            }
            case Value.Status st when t instanceof Type.Status s -> {
                long size = types.bitSize(s);
                yield new Value.Bits(BigInteger.valueOf(st.rep()), (int) size);
            }
            default -> null;
        };
    }

    /** The characters a bit string represents, one byte per character (7.0). */
    public String decodeChars(Value.Bits b) {
        int n = b.size() / m.bitsInByte;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            int shift = (n - 1 - i) * m.bitsInByte;
            sb.append((char) (b.bits().shiftRight(shift).intValue() & ((1 << m.bitsInByte) - 1)));
        }
        return sb.toString();
    }
}
