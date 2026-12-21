package org.j73.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import org.j73.sema.Machine;
import org.j73.sema.Type;
import org.j73.sema.Types;
import org.j73.sema.Value;
import org.j73.sema.ValueOps;
import org.j73.testing.TestData;
import org.junit.jupiter.api.Test;

/** The machine representation of values in storage. */
class RepresentationTest {

    private static Representation rep(String profile) throws IOException {
        Machine m = new Machine(TestData.profile(profile));
        return new Representation(new ValueOps(m, new Types(m)));
    }

    private static BigDecimal two(int e) {
        return Machine.pow2(e);
    }

    private static void float1750a(Representation r, BigDecimal v, String hex, int precision) {
        Type.Float t = new Type.Float(precision);
        int width = precision <= 23 ? 32 : 48;
        BigInteger bits = new BigInteger(hex.replace(" ", ""), 16);
        assertEquals(bits, r.encode(new Value.Real(v), t, width, ' '), "encode " + v);
        Value back = r.decode(bits, t, width);
        assertEquals(0, ((Value.Real) back).value().compareTo(v), "decode " + hex);
    }

    /** MIL-STD-1750A, table III: 32-bit floating point numbers. */
    @Test
    void mil1750aSinglePrecision() throws IOException {
        Representation r = rep("mil1750a");
        BigDecimal m7fffff = new BigDecimal(0x7FFFFF).multiply(two(-23));
        float1750a(r, m7fffff.multiply(two(127)), "7FFF FF 7F", 23);
        float1750a(r, new BigDecimal("0.5").multiply(two(127)), "4000 00 7F", 23);
        float1750a(r, new BigDecimal("10"), "5000 00 04", 23);
        float1750a(r, BigDecimal.ONE, "4000 00 01", 23);
        float1750a(r, new BigDecimal("0.5"), "4000 00 00", 23);
        float1750a(r, new BigDecimal("0.25"), "4000 00 FF", 23);
        float1750a(r, two(-129), "4000 00 80", 23);
        float1750a(r, BigDecimal.ZERO, "0000 00 00", 23);
        float1750a(r, BigDecimal.ONE.negate(), "8000 00 00", 23);
        float1750a(r, new BigDecimal(0x400001).negate().multiply(two(-23)).multiply(two(-128)), "BFFF FF 80", 23);
        float1750a(r, new BigDecimal(0x600001).negate().multiply(two(-23)).multiply(two(4)), "9FFF FF 04", 23);
    }

    /** MIL-STD-1750A, table IV: 48-bit extended floating point numbers. */
    @Test
    void mil1750aExtendedPrecision() throws IOException {
        Representation r = rep("mil1750a");
        float1750a(r, new BigDecimal("0.5").multiply(two(127)), "400000 7F 0000", 39);
        float1750a(r, new BigDecimal("0.5"), "400000 00 0000", 39);
        float1750a(r, new BigDecimal("0.25"), "400000 FF 0000", 39);
        float1750a(r, two(-129), "400000 80 0000", 39);
        float1750a(r, two(127).negate(), "800000 7F 0000", 39);
        float1750a(r, BigDecimal.ONE.negate(), "800000 00 0000", 39);
        float1750a(r, new BigDecimal("-0.5"), "800000 FF 0000", 39);
        float1750a(r, two(-128).negate(), "800000 80 0000", 39);
        float1750a(r, BigDecimal.ZERO, "000000 00 0000", 39);
    }

    @Test
    void ieee754() throws IOException {
        Representation r = rep("j73-32");
        assertEquals(BigInteger.valueOf(Float.floatToRawIntBits(1.5f)),
                r.encode(new Value.Real(new BigDecimal("1.5")), new Type.Float(24), 32, ' '));
        assertEquals(BigInteger.valueOf(Double.doubleToRawLongBits(-0.1)).and(BigInteger.ONE.shiftLeft(64)
                .subtract(BigInteger.ONE)), r.encode(new Value.Real(new BigDecimal(-0.1)), new Type.Float(53), 64, ' '));
        Value v = r.decode(BigInteger.valueOf(Float.floatToRawIntBits(-2.75f)), new Type.Float(24), 32);
        assertEquals(0, ((Value.Real) v).value().compareTo(new BigDecimal("-2.75")));
    }

    @Test
    void integersInTwosComplement() throws IOException {
        Representation r = rep("j73-32");
        Type.Int s15 = new Type.Int(true, 15);
        assertEquals(BigInteger.valueOf(0xFFFF), r.encode(Value.Int.of(-1), s15, 16, ' '));
        assertEquals(Value.Int.of(-1), r.decode(BigInteger.valueOf(0xFFFF), s15, 16));
        assertEquals(Value.Int.of(-32768), r.decode(BigInteger.valueOf(0x8000), s15, 16));
        Type.Int u8 = new Type.Int(false, 8);
        assertEquals(Value.Int.of(255), r.decode(BigInteger.valueOf(0xFF), u8, 8));
        for (long x : List.of(0L, 1L, -2L, 1234567L, -1234567L, (long) Integer.MAX_VALUE, (long) Integer.MIN_VALUE)) {
            Type.Int s31 = new Type.Int(true, 31);
            assertEquals(Value.Int.of(x), r.decode(r.encode(Value.Int.of(x), s31, 32, ' '), s31, 32));
        }
    }

    @Test
    void fixedValuesAreScaledIntegers() throws IOException {
        Representation r = rep("j73-32");
        Type.Fixed a = new Type.Fixed(10, 5);
        // a field of 16 bits holds sign, 10 scale bits and 5 fraction bits
        assertEquals(BigInteger.valueOf(100), r.encode(new Value.Real(new BigDecimal("3.125")), a, 16, ' '));
        assertEquals(BigInteger.valueOf(0xFFF0), r.encode(new Value.Real(new BigDecimal("-0.5")), a, 16, ' '));
        Value v = r.decode(BigInteger.valueOf(0xFFF0), a, 16);
        assertEquals(0, ((Value.Real) v).value().compareTo(new BigDecimal("-0.5")));
        // truncation towards minus infinity unless the field rounds (2.1.1.3)
        assertEquals(BigInteger.valueOf(100), r.encode(new Value.Real(new BigDecimal("3.14")), a, 16, ' '));
        assertEquals(BigInteger.valueOf(100), r.encode(new Value.Real(new BigDecimal("3.14")), a, 16, 'R'));
        assertEquals(BigInteger.valueOf(101), r.encode(new Value.Real(new BigDecimal("3.15")), a, 16, 'R'));
    }

    @Test
    void charactersOneBytePerCharacter() throws IOException {
        Representation r = rep("j73-32");
        assertEquals(BigInteger.valueOf(0x41422020L), r.encode(new Value.Chars("AB"), new Type.Char(4), 32, ' '));
        assertEquals(new Value.Chars("AB  "), r.decode(BigInteger.valueOf(0x41422020L), new Type.Char(4), 32));
    }
}
