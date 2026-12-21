package org.j73.sema;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import org.j73.testing.TestData;
import org.junit.jupiter.api.Test;

/** The number model of the target machine (1589C 1.4, 2.1.1, 8.3.1). */
class MachineTest {

    private static Machine machine(String profile) throws IOException {
        return new Machine(TestData.profile(profile));
    }

    private static BigDecimal d(String s) {
        return new BigDecimal(s);
    }

    private static void assertNumber(BigDecimal expected, BigDecimal actual) {
        assertEquals(0, expected.compareTo(actual), () -> "expected " + expected + ", got " + actual);
    }

    @Test
    void integerRanges() {
        assertEquals(BigInteger.valueOf(32767), Machine.maxInt(15));
        assertEquals(BigInteger.valueOf(-32768), Machine.minInt(15));
        assertEquals(0, Machine.minSize(BigInteger.ZERO));
        assertEquals(1, Machine.minSize(BigInteger.ONE));
        assertEquals(8, Machine.minSize(BigInteger.valueOf(255)));
        assertEquals(0, Machine.minSize(BigInteger.valueOf(-1)));
        assertEquals(7, Machine.minSize(BigInteger.valueOf(-128)));
        assertEquals(8, Machine.minSize(BigInteger.valueOf(-129)));
    }

    @Test
    void integerLiteralTypes() throws IOException {
        // S IMPLINTSIZE(MINSIZE(LL)) (8.3.1)
        assertEquals(new Type.Int(true, 15), machine("pm16").literalType(BigInteger.valueOf(69)));
        assertEquals(new Type.Int(true, 31), machine("pm16").literalType(BigInteger.valueOf(40000)));
        assertEquals(new Type.Int(true, 31), machine("j73-32").literalType(BigInteger.valueOf(69)));
        assertEquals(-1, machine("pm16").implInt(32));
    }

    @Test
    void fixedRangesAndRounding() {
        assertNumber(d("1023.96875"), Machine.maxFixed(10, 5));
        assertNumber(d("-1024"), Machine.minFixed(10, 5));
        assertNumber(d("0.875"), Machine.maxFixed(0, 3));
        // R rounds, T truncates towards minus infinity, Z towards zero (2.1.1.3)
        assertNumber(d("0.25"), Machine.roundFixed(d("0.3"), 2, 'R'));
        assertNumber(d("-0.5"), Machine.roundFixed(d("-0.3"), 2, 'T'));
        assertNumber(d("-0.25"), Machine.roundFixed(d("-0.3"), 2, 'Z'));
        assertEquals(BigInteger.valueOf(-3), Machine.roundInteger(d("-2.5"), 'T'));
        assertEquals(BigInteger.valueOf(-2), Machine.roundInteger(d("-2.5"), 'Z'));
        assertEquals(BigInteger.valueOf(3), Machine.roundInteger(d("2.5"), 'R'));
    }

    @Test
    void ieeeFloatingParameters() throws IOException {
        Machine m = machine("j73-32");
        assertNumber(new BigDecimal(Float.MAX_VALUE), m.maxFloat(24));
        assertNumber(new BigDecimal(Float.MAX_VALUE).negate(), m.minFloat(24));
        assertNumber(new BigDecimal(Float.MIN_NORMAL), m.floatUnderflow(24));
        assertNumber(new BigDecimal(Double.MAX_VALUE), m.maxFloat(53));
        assertNumber(new BigDecimal(Math.ulp(1.0f)), m.floatRelPrecision(24));
        assertEquals(32, m.floatBits(24));
        assertEquals(64, m.floatBits(25));
        // a value rounded to 24 bits is the float nearest to it
        assertNumber(new BigDecimal(0.1f), Machine.roundFloat(d("0.1"), 24, 'N'));
        assertNumber(new BigDecimal(1.0 / 3), Machine.roundFloat(d("1").divide(d("3"), java.math.MathContext.DECIMAL128),
                53, 'N'));
    }

    @Test
    void mil1750aFloatingParameters() throws IOException {
        Machine m = machine("mil1750a");
        BigDecimal two127 = Machine.pow2(127);
        assertNumber(BigDecimal.ONE.subtract(Machine.pow2(-23)).multiply(two127), m.maxFloat(23));
        assertNumber(two127.negate(), m.minFloat(23));
        // MIL-STD-1750A table III: the smallest positive number is 0.5 x 2**-128
        assertNumber(Machine.pow2(-129), m.floatUnderflow(23));
        assertEquals(32, m.floatBits(23));
        assertEquals(48, m.floatBits(39));
    }

    @Test
    void realLiteralsAndInverseParameters() throws IOException {
        Machine m = machine("j73-32");
        // digits beyond MAXSIGDIGITS (17) count as zeros (8.3.1)
        assertNumber(d("1.2345678901234567"), m.realLiteral("1.23456789012345678999"));
        assertNumber(d("250"), m.realLiteral("2.5E2"));
        assertNumber(d("0.5"), m.realLiteral(".5"));
        assertEquals(2, Machine.minFraction(d("0.25")));
        assertEquals(3, Machine.minFraction(d("0.2")));
        assertEquals(10, Machine.minScale(d("1000")));
        assertEquals(11, Machine.minScale(d("1024")));
        assertEquals(24, m.minRelPrecision(new BigDecimal(Math.ulp(1.0f))));
    }
}
