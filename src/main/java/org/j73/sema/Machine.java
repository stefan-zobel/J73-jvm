package org.j73.sema;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.List;
import org.j73.spi.Profile;

/**
 * The implementation parameters of the target machine (1589C 1.4) and its number model. All
 * compile-time computations use the range and precision of the target machine (5.0).
 *
 * <p>Integers use two's complement representation: MAXINT(SS) is 2**SS-1 and MININT(SS) is
 * -2**SS (1.4). Fixed values with scale SS and fraction FF range from MINFIXED(SS,FF) = -2**SS to
 * MAXFIXED(SS,FF) = 2**SS - 2**-FF. Floating values are described by the profile's FLOATFORMAT.
 */
public final class Machine {

    /** The representation of floating values with a given implemented precision. */
    public record FloatFormat(int digits, int emin, int emax, boolean twosComplement, int storageBits) {}

    private final Profile profile;
    public final int bitsInByte;
    public final int bitsInWord;
    public final int locsInWord;
    public final int bytesInWord;
    public final int bitsInPointer;
    public final int intPrecision;
    public final int floatPrecision;
    public final int fixedPrecision;
    public final int floatRadix;
    public final int maxFloatPrecision;
    public final int maxFixedPrecision;
    public final int maxIntSize;
    public final long maxBits;
    public final long maxBytes;
    public final long maxTableSize;
    public final long maxStop;
    public final long minStop;
    public final int maxSigDigits;
    public final List<Long> bytePos;
    private final String floatFormat;
    private final long[] implIntSizes;
    private final long[] implFloatSizes;
    private final long[] implFixedSizes;

    public Machine(Profile profile) {
        this.profile = profile;
        bitsInByte = (int) profile.get("BITSINBYTE");
        bitsInWord = (int) profile.get("BITSINWORD");
        locsInWord = (int) profile.get("LOCSINWORD");
        bytesInWord = (int) profile.get("BYTESINWORD");
        bitsInPointer = (int) profile.get("BITSINPOINTER");
        intPrecision = (int) profile.get("INTPRECISION");
        floatPrecision = (int) profile.get("FLOATPRECISION");
        fixedPrecision = (int) profile.get("FIXEDPRECISION");
        floatRadix = (int) profile.get("FLOATRADIX");
        maxFloatPrecision = (int) profile.get("MAXFLOATPRECISION");
        maxFixedPrecision = (int) profile.get("MAXFIXEDPRECISION");
        maxIntSize = (int) profile.get("MAXINTSIZE");
        maxBits = profile.get("MAXBITS");
        maxBytes = profile.get("MAXBYTES");
        maxTableSize = profile.get("MAXTABLESIZE");
        maxStop = profile.get("MAXSTOP");
        minStop = profile.get("MINSTOP");
        maxSigDigits = (int) profile.get("MAXSIGDIGITS");
        bytePos = profile.list("BYTEPOS");
        floatFormat = profile.values().get("FLOATFORMAT");
        implIntSizes = profile.list("IMPLINTSIZE").stream().mapToLong(Long::longValue).toArray();
        implFloatSizes = profile.list("IMPLFLOATPRECISION").stream().mapToLong(Long::longValue).toArray();
        implFixedSizes = profile.list("IMPLFIXEDPRECISION").stream().mapToLong(Long::longValue).toArray();
    }

    /**
     * The number of words of the storage of a running program: as many as a word address of
     * BITSINPOINTER bits, less the bits that select a location within a word, can address, at least
     * 16 and at most 2**26 (the size {@code org.j73.rt.Memory} gives itself).
     */
    public long storageWords() {
        int locBits = 63 - Long.numberOfLeadingZeros(Math.max(1, locsInWord));
        int addressBits = bitsInPointer - locBits;
        return addressBits >= 26 ? 1L << 26 : 1L << Math.max(addressBits, 4);
    }

    public Profile profile() {
        return profile;
    }

    // ------------------------------------------------------------------ integers

    private static final BigInteger[] MAX_INT = new BigInteger[129];
    private static final BigInteger[] MIN_INT = new BigInteger[129];

    static {
        for (int i = 0; i < MAX_INT.length; i++) {
            MAX_INT[i] = BigInteger.ONE.shiftLeft(i).subtract(BigInteger.ONE);
            MIN_INT[i] = BigInteger.ONE.shiftLeft(i).negate();
        }
    }

    public static BigInteger maxInt(int size) {
        int s = Math.max(size, 0);
        return s < MAX_INT.length ? MAX_INT[s] : BigInteger.ONE.shiftLeft(s).subtract(BigInteger.ONE);
    }

    public static BigInteger minInt(int size) {
        int s = Math.max(size, 0);
        return s < MIN_INT.length ? MIN_INT[s] : BigInteger.ONE.shiftLeft(s).negate();
    }

    /** MINSIZE(II): the least SS with MININT(SS) <= II <= MAXINT(SS) (1.4). */
    public static int minSize(BigInteger v) {
        if (v.signum() >= 0) {
            return v.bitLength();
        }
        // -2**SS <= v  <=>  SS >= bitLength(-v - 1)
        return v.negate().subtract(BigInteger.ONE).bitLength();
    }

    /** IMPLINTSIZE(II), or -1 if II exceeds every implemented size. */
    public int implInt(int size) {
        return implSize("IMPLINTSIZE", size);
    }

    /** IMPLFLOATPRECISION(PP), or -1. */
    public int implFloat(int precision) {
        return implSize("IMPLFLOATPRECISION", precision);
    }

    /** IMPLFIXEDPRECISION(SS,FF), which depends on the nominal precision SS+FF; or -1. */
    public int implFixed(int scale, int fraction) {
        return implSize("IMPLFIXEDPRECISION", scale + fraction);
    }

    private int implSize(String key, int argument) {
        long[] sizes = switch (key) {
            case "IMPLINTSIZE" -> implIntSizes;
            case "IMPLFLOATPRECISION" -> implFloatSizes;
            case "IMPLFIXEDPRECISION" -> implFixedSizes;
            default -> profile.list(key).stream().mapToLong(Long::longValue).toArray();
        };
        for (long v : sizes) {
            if (v >= argument) {
                return (int) v;
            }
        }
        return -1;
    }

    /** The type of an integer literal or integer machine parameter with value {@code v} (8.3.1, 1.4). */
    public Type.Int literalType(BigInteger v) {
        int impl = implInt(minSize(v));
        return new Type.Int(true, impl < 0 ? minSize(v) : impl);
    }

    /** Whether {@code v} is in the value set of an integer type (2.1.1.1). */
    public static boolean inRange(Type.Int t, BigInteger v) {
        BigInteger min = t.signed() ? minInt(t.size()) : BigInteger.ZERO;
        return v.compareTo(min) >= 0 && v.compareTo(maxInt(t.size())) <= 0;
    }

    // ------------------------------------------------------------------ fixed

    public static BigDecimal maxFixed(int scale, int fraction) {
        return pow2(scale).subtract(pow2(-fraction));
    }

    public static BigDecimal minFixed(int scale, int fraction) {
        return pow2(scale).negate();
    }

    /**
     * Rounds or truncates {@code v} to a multiple of 2**-fraction: R rounds, T truncates towards
     * minus infinity, Z towards zero; a blank (no attribute) truncates towards minus infinity in
     * this implementation (2.1.1.3).
     */
    public static BigDecimal roundFixed(BigDecimal v, int fraction, char mode) {
        BigDecimal scaled = v.multiply(pow2(fraction));
        BigDecimal i = scaled.setScale(0, roundingMode(mode));
        return i.multiply(pow2(-fraction)).stripTrailingZeros();
    }

    /** Rounds or truncates a number to an integer according to a round-or-truncate attribute. */
    public static BigInteger roundInteger(BigDecimal v, char mode) {
        return v.setScale(0, roundingMode(mode)).toBigIntegerExact();
    }

    private static RoundingMode roundingMode(char mode) {
        return switch (mode) {
            case 'R' -> RoundingMode.HALF_UP;
            case 'Z' -> RoundingMode.DOWN;
            default -> RoundingMode.FLOOR;
        };
    }

    // ------------------------------------------------------------------ floating

    /** The representation of floating values whose implemented precision is {@code digits}. */
    public FloatFormat floatFormat(int digits) {
        if ("mil-std-1750a".equals(floatFormat)) {
            // 24-bit or 40-bit two's complement mantissa (fraction), 8-bit two's complement exponent
            return new FloatFormat(digits, -128, 127, true, digits <= 23 ? 32 : 48);
        }
        // IEEE 754 binary32 and binary64; digits count the significand bits
        if (digits <= 24) {
            return new FloatFormat(digits, -125, 128, false, 32);
        }
        return new FloatFormat(digits, -1021, 1024, false, 64);
    }

    private FloatFormat formatFor(int precision) {
        int impl = implFloat(precision);
        return floatFormat(impl < 0 ? precision : impl);
    }

    /** The number of bits a floating item with this precision occupies (6.3.8). */
    public int floatBits(int precision) {
        return formatFor(precision).storageBits();
    }

    /** MAXFLOAT(PP) (1.4). */
    public BigDecimal maxFloat(int precision) {
        FloatFormat f = formatFor(precision);
        return BigDecimal.ONE.subtract(pow2(-precision)).multiply(pow2(f.emax()));
    }

    /** MINFLOAT(PP) (1.4). */
    public BigDecimal minFloat(int precision) {
        FloatFormat f = formatFor(precision);
        return f.twosComplement() ? pow2(f.emax()).negate() : maxFloat(precision).negate();
    }

    /**
     * FLOATUNDERFLOW(PP) (1.4): the smallest positive normalized value, a mantissa of 0.5 times 2 to
     * the smallest exponent (for MIL-STD-1750A, 0.5 x 2**-128 in table III of that standard).
     */
    public BigDecimal floatUnderflow(int precision) {
        FloatFormat f = formatFor(precision);
        return pow2(f.emin() - 1);
    }

    /** FLOATRELPRECISION(PP) (1.4): the step from 1.0 to the next value with PP mantissa bits. */
    public BigDecimal floatRelPrecision(int precision) {
        return pow2(1 - precision);
    }

    /** Whether {@code v} lies in the value set of floating precision PP (2.1.1.2, 5.1.2). */
    public boolean inFloatRange(BigDecimal v, int precision) {
        if (v.signum() == 0) {
            return true;
        }
        int ii = implFloat(precision);
        int p = ii < 0 ? precision : ii;
        if (v.signum() > 0) {
            return v.compareTo(floatUnderflow(p)) >= 0 && v.compareTo(maxFloat(p)) <= 0;
        }
        // a normalized negative two's complement mantissa lies in [-1, -0.5), so -0.5 times 2 to the
        // smallest exponent is not a value of such a format: it would need the next smaller exponent
        int least = v.negate().compareTo(floatUnderflow(p));
        return v.compareTo(minFloat(p)) >= 0 && (formatFor(p).twosComplement() ? least > 0 : least >= 0);
    }

    /**
     * The bits, as an unsigned number, that represent a floating value whose implemented precision is
     * {@code digits}: IEEE 754 binary32 or binary64, or the 32-bit or 48-bit format of
     * MIL-STD-1750A, a normalized two's complement fraction and an 8-bit two's complement exponent.
     */
    public BigInteger floatToBits(BigDecimal v, int digits) {
        BigDecimal x = roundFloat(v, digits, 'N');
        if (!"mil-std-1750a".equals(floatFormat)) {
            if (digits <= 24) {
                return BigInteger.valueOf(Float.floatToRawIntBits(x.floatValue()) & 0xFFFFFFFFL);
            }
            return BigInteger.valueOf(Double.doubleToRawLongBits(x.doubleValue())).and(mask(64));
        }
        int mbits = digits <= 23 ? 24 : 40;
        BigInteger mant = BigInteger.ZERO;
        int exp = 0;
        if (x.signum() != 0) {
            exp = exponent(x.abs());
            if (x.signum() < 0 && x.abs().compareTo(pow2(exp - 1)) == 0) {
                exp--; // -2^(e-1) = -1 * 2^(e-1)
            }
            mant = x.multiply(pow2(mbits - 1 - exp)).setScale(0, RoundingMode.FLOOR).toBigInteger();
        }
        BigInteger mm = mant.and(mask(mbits));
        BigInteger e = BigInteger.valueOf(exp).and(mask(8));
        if (mbits == 24) {
            return mm.shiftLeft(8).or(e);
        }
        return mm.shiftRight(16).shiftLeft(24).or(e.shiftLeft(16)).or(mm.and(mask(16)));
    }

    /**
     * The value that the bits of a floating object represent, the inverse of {@link #floatToBits};
     * null if they represent no number (an infinity or a NaN of IEEE 754).
     */
    public BigDecimal bitsToFloat(BigInteger bits, int digits) {
        if (!"mil-std-1750a".equals(floatFormat)) {
            double d = digits <= 24 ? Float.intBitsToFloat(bits.intValue()) : Double.longBitsToDouble(bits.longValue());
            return Double.isNaN(d) || Double.isInfinite(d) ? null : new BigDecimal(d).stripTrailingZeros();
        }
        int mbits = digits <= 23 ? 24 : 40;
        BigInteger mant = bits.shiftRight(mbits == 24 ? 8 : 24).and(mask(24));
        BigInteger exp = bits;
        if (mbits == 40) {
            mant = mant.shiftLeft(16).or(bits.and(mask(16)));
            exp = bits.shiftRight(16);
        }
        if (mant.testBit(mbits - 1)) {
            mant = mant.subtract(BigInteger.ONE.shiftLeft(mbits));
        }
        return new BigDecimal(mant).multiply(pow2(exp.byteValue() - (mbits - 1))).stripTrailingZeros();
    }

    private static BigInteger mask(int width) {
        return BigInteger.ONE.shiftLeft(width).subtract(BigInteger.ONE);
    }

    /**
     * The mode in which floating formula results are approximated to the implemented precision
     * (5.1.2 Note: implementation-dependent): on the MIL-STD-1750A formats truncation toward minus
     * infinity, as the machine truncates every floating result (MIL-STD-1750A 4.1.8); otherwise
     * the nearest value, ties to even ({@code 'N'}).
     */
    public char floatResultMode() {
        return "mil-std-1750a".equals(floatFormat) ? 'T' : 'N';
    }

    /**
     * The decimal precision of a quotient that is then rounded to {@code digits} bits in
     * {@code mode}. Rounding to the nearest value needs only some guard digits; truncation needs
     * every value of the format exactly, and a value of the MIL-STD-1750A formats has at most 130
     * significant decimal digits.
     */
    public static MathContext quotientContext(int digits, char mode) {
        return new MathContext(mode == 'N' ? digits + 40 : digits + 200);
    }

    /**
     * Rounds {@code v} to a mantissa of {@code digits} bits. {@code mode} as for
     * {@link #roundFixed}, or {@code 'N'}: to the nearest value, ties to even. Formula results
     * are rounded in {@link #floatResultMode}.
     */
    public static BigDecimal roundFloat(BigDecimal v, int digits, char mode) {
        if (v.signum() == 0) {
            return BigDecimal.ZERO;
        }
        int e = exponent(v.abs());
        BigDecimal scaled = v.multiply(pow2(digits - e));
        BigDecimal m = scaled.setScale(0, mode == 'N' ? RoundingMode.HALF_EVEN : roundingMode(mode));
        return m.multiply(pow2(e - digits)).stripTrailingZeros();
    }

    /** The exponent e with 0.5 <= v/2**e < 1, for v > 0. */
    static int exponent(BigDecimal v) {
        BigInteger u = v.unscaledValue();
        int guess = (int) Math.floor(u.bitLength() - v.scale() * (Math.log(10) / Math.log(2)));
        int e = guess;
        while (v.compareTo(pow2(e)) >= 0) {
            e++;
        }
        while (v.compareTo(pow2(e - 1)) < 0) {
            e--;
        }
        return e;
    }

    /** MINFRACTION(AA): the least FF with 2**(-FF) <= AA. */
    public static int minFraction(BigDecimal a) {
        int f = -exponent(a) - 1;
        while (pow2(-f).compareTo(a) > 0) {
            f++;
        }
        while (pow2(-(f - 1)).compareTo(a) <= 0) {
            f--;
        }
        return f;
    }

    /** MINSCALE(AA): the least SS with 2**SS > AA. */
    public static int minScale(BigDecimal a) {
        int s = exponent(a);
        while (pow2(s - 1).compareTo(a) > 0) {
            s--;
        }
        while (pow2(s).compareTo(a) <= 0) {
            s++;
        }
        return s;
    }

    /** MINRELPRECISION(FF): the least PP with FLOATRELPRECISION(PP) <= FF. */
    public int minRelPrecision(BigDecimal f) {
        for (int p = 1; p <= maxFloatPrecision; p++) {
            if (floatRelPrecision(p).compareTo(f) <= 0) {
                return p;
            }
        }
        return maxFloatPrecision;
    }

    // ------------------------------------------------------------------ helpers

    /** 2**e as an exact decimal. */
    public static BigDecimal pow2(int e) {
        if (e >= 0) {
            return new BigDecimal(BigInteger.ONE.shiftLeft(e));
        }
        return new BigDecimal(BigInteger.valueOf(5).pow(-e), -e);
    }

    /**
     * The value of a real literal (8.3.1): digits beyond MAXSIGDIGITS (not counting the
     * exponent) count as zeros.
     */
    public BigDecimal realLiteral(String text) {
        String t = text.toUpperCase(java.util.Locale.ROOT);
        int e = t.indexOf('E');
        String mantissa = e < 0 ? t : t.substring(0, e);
        int exp = e < 0 ? 0 : Integer.parseInt(t.substring(e + 1).replace("+", ""));
        StringBuilder sb = new StringBuilder();
        int significant = 0;
        boolean leading = true;
        for (char c : mantissa.toCharArray()) {
            if (c == '.') {
                sb.append(c);
                continue;
            }
            if (c != '0') {
                leading = false;
            }
            if (!leading) {
                significant++;
            }
            sb.append(significant > maxSigDigits ? '0' : c);
        }
        String m = sb.toString();
        if (m.startsWith(".")) {
            m = "0" + m;
        }
        if (m.endsWith(".")) {
            m = m + "0";
        }
        return new BigDecimal(m).scaleByPowerOfTen(exp);
    }
}
