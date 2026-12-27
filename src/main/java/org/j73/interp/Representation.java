package org.j73.interp;

import java.math.BigDecimal;
import java.math.BigInteger;
import org.j73.sema.Machine;
import org.j73.sema.Type;
import org.j73.sema.Types;
import org.j73.sema.Value;
import org.j73.sema.ValueOps;

/**
 * The machine representation of values in storage, as the profile describes it: integers and
 * status values in two's complement, fixed values as scaled two's complement integers, floating
 * values in the profile's FLOATFORMAT ({@code ieee754} or {@code mil-std-1750a}), characters one
 * per byte in their character code, pointers as addresses with NULL as zero.
 */
final class Representation {

    private final Machine m;
    private final Types types;
    private final ValueOps ops;

    Representation(ValueOps ops) {
        this.ops = ops;
        this.m = ops.machine();
        this.types = ops.types();
        String format = m.profile().values().get("FLOATFORMAT");
        if (!"mil-std-1750a".equals(format) && !"ieee754".equals(format)) {
            throw new IllegalArgumentException("FLOATFORMAT " + format + " is not supported by the interpreter");
        }
        if (m.floatRadix != 2) {
            throw new IllegalArgumentException("FLOATRADIX " + m.floatRadix + " is not supported by the interpreter");
        }
        for (int i = 0; i < m.bytePos.size(); i++) {
            if (m.bytePos.get(i) != (long) i * m.bitsInByte) {
                throw new IllegalArgumentException("BYTEPOS " + m.bytePos + " is not supported by the interpreter");
            }
        }
    }

    private static final BigInteger[] MASKS = new BigInteger[129];

    static {
        for (int i = 0; i < MASKS.length; i++) {
            MASKS[i] = BigInteger.ONE.shiftLeft(i).subtract(BigInteger.ONE);
        }
    }

    private static BigInteger mask(int width) {
        return width < MASKS.length ? MASKS[width] : BigInteger.ONE.shiftLeft(width).subtract(BigInteger.ONE);
    }

    private static BigInteger signed(BigInteger bits, int width) {
        return width > 0 && bits.testBit(width - 1) ? bits.subtract(mask(width)).subtract(BigInteger.ONE) : bits;
    }

    /**
     * The bits (an unsigned number of {@code width} bits) that represent a value of type {@code t}
     * in a field of {@code width} bits; {@code rounding} is the round-or-truncate attribute of the
     * field, used for fixed values.
     */
    BigInteger encode(Value v, Type t, int width, char rounding) {
        BigInteger bits = switch (t) {
            case Type.Int i -> v.asInteger();
            case Type.Fixed f -> ValueOps.fieldValue(f, v.asNumber(), width, rounding);
            case Type.Float f -> encodeFloat(v.asNumber(), f);
            case Type.Bit b -> ((Value.Bits) v).bits();
            case Type.Char c -> {
                String s = ((Value.Chars) v).value();
                int n = width / m.bitsInByte;
                BigInteger r = BigInteger.ZERO;
                for (int k = 0; k < n; k++) {
                    char ch = k < s.length() ? s.charAt(k) : ' ';
                    r = r.shiftLeft(m.bitsInByte).or(BigInteger.valueOf(ch & ((1 << m.bitsInByte) - 1)));
                }
                yield r;
            }
            case Type.Status s -> BigInteger.valueOf(((Value.Status) v).rep());
            case Type.Pointer p -> BigInteger.valueOf(v instanceof Value.Pointer q ? q.address() : 0);
            case Type.NullPointer p -> BigInteger.ZERO;
            default -> v instanceof Value.Bits b ? b.bits() : BigInteger.ZERO;
        };
        return bits.and(mask(width));
    }

    /** The value of type {@code t} that the bits of a field of {@code width} bits represent. */
    Value decode(BigInteger bits, Type t, int width) {
        return switch (t) {
            case Type.Int i -> new Value.Int(i.signed() ? signed(bits, width) : bits);
            case Type.Fixed f -> new Value.Real(new BigDecimal(signed(bits, width))
                    .multiply(Machine.pow2(-(width - 1 - f.scale()))).stripTrailingZeros());
            case Type.Float f -> new Value.Real(decodeFloat(bits, f));
            case Type.Bit b -> new Value.Bits(bits, b.size());
            case Type.Char c -> {
                int n = width / m.bitsInByte;
                StringBuilder sb = new StringBuilder(n);
                for (int k = 0; k < n; k++) {
                    int shift = (n - 1 - k) * m.bitsInByte;
                    sb.append((char) (bits.shiftRight(shift).intValue() & ((1 << m.bitsInByte) - 1)));
                }
                yield new Value.Chars(sb.toString());
            }
            case Type.Status s -> {
                long rep = (s.list().signed() ? signed(bits, width) : bits).longValue();
                yield new Value.Status(s.list().constantWithRep(rep), rep);
            }
            case Type.Pointer p -> bits.signum() == 0 ? new Value.Null() : new Value.Pointer(bits.longValue());
            default -> new Value.Bits(bits, width);
        };
    }

    // ================================================================== floating formats

    private BigInteger encodeFloat(BigDecimal v, Type.Float t) {
        return m.floatToBits(v, ops.floatDigits(t));
    }

    private BigDecimal decodeFloat(BigInteger bits, Type.Float t) {
        BigDecimal v = m.bitsToFloat(bits, ops.floatDigits(t));
        if (v == null) {
            throw new RuntimeError(null, ValueOps.noFloatingValue(bits));
        }
        return v;
    }
}
