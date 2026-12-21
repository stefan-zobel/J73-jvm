package org.j73.rt;

/**
 * Tables, bit strings and status values of compiled programs: the arrays of a table's items, the
 * presets of tables encoded in string constants (so that a large preset needs no code), and the
 * functions on bit strings of at most 64 bits.
 */
public final class Tables {

    /** The number of values encoded in one string constant (4 characters each, at most 3 bytes per character). */
    public static final int LONGS = 4096;
    /** The number of characters of a character preset in one string constant. */
    public static final int CHUNK = 16384;

    private Tables() {}

    /** The array of a character item: {@code n} strings of {@code len} characters (zero bits). */
    public static byte[][] chars(int n, int len) {
        return new byte[n][len];
    }

    /** Encodes values {@code from} to {@code to} of an array, 16 bits per character. */
    public static String encode(long[] a, int from, int to) {
        StringBuilder sb = new StringBuilder((to - from) * 4);
        for (int i = from; i < to; i++) {
            long v = a[i];
            sb.append((char) (v >>> 48)).append((char) (v >>> 32)).append((char) (v >>> 16)).append((char) v);
        }
        return sb.toString();
    }

    /** Decodes all values of a string that {@link #encode} made. */
    public static long[] decode(String s) {
        long[] a = new long[s.length() / 4];
        for (int i = 0; i < a.length; i++) {
            a[i] = decode(s, i);
        }
        return a;
    }

    private static long decode(String s, int i) {
        return ((long) s.charAt(4 * i) << 48) | ((long) s.charAt(4 * i + 1) << 32) | ((long) s.charAt(4 * i + 2) << 16)
                | s.charAt(4 * i + 3);
    }

    public static void fill(byte[] a, int offset, String s) {
        for (int i = 0; i < s.length() / 4; i++) {
            a[offset + i] = (byte) decode(s, i);
        }
    }

    public static void fill(int[] a, int offset, String s) {
        for (int i = 0; i < s.length() / 4; i++) {
            a[offset + i] = (int) decode(s, i);
        }
    }

    public static void fill(long[] a, int offset, String s) {
        for (int i = 0; i < s.length() / 4; i++) {
            a[offset + i] = decode(s, i);
        }
    }

    public static void fill(float[] a, int offset, String s) {
        for (int i = 0; i < s.length() / 4; i++) {
            a[offset + i] = Float.intBitsToFloat((int) decode(s, i));
        }
    }

    public static void fill(double[] a, int offset, String s) {
        for (int i = 0; i < s.length() / 4; i++) {
            a[offset + i] = Double.longBitsToDouble(decode(s, i));
        }
    }

    /** Fills character strings from the characters of a preset, {@code offset} counted in characters. */
    public static void fill(byte[][] a, int offset, String s) {
        if (a.length == 0) {
            return;
        }
        int len = a[0].length;
        for (int i = 0; i < s.length(); i++) {
            int at = offset + i;
            a[at / len][at % len] = (byte) s.charAt(i);
        }
    }

    // ================================================================== copies (value binding, table assignment)

    public static byte[] copy(byte[] a) {
        return a.clone();
    }

    public static int[] copy(int[] a) {
        return a.clone();
    }

    public static long[] copy(long[] a) {
        return a.clone();
    }

    public static float[] copy(float[] a) {
        return a.clone();
    }

    public static double[] copy(double[] a) {
        return a.clone();
    }

    public static byte[][] copy(byte[][] a) {
        byte[][] r = new byte[a.length][];
        for (int i = 0; i < a.length; i++) {
            r[i] = a[i].clone();
        }
        return r;
    }

    /** A new array like {@code a} with zero bits (result binding: the value is undefined, 3.3). */
    public static byte[] blank(byte[] a) {
        return new byte[a.length];
    }

    public static int[] blank(int[] a) {
        return new int[a.length];
    }

    public static long[] blank(long[] a) {
        return new long[a.length];
    }

    public static float[] blank(float[] a) {
        return new float[a.length];
    }

    public static double[] blank(double[] a) {
        return new double[a.length];
    }

    public static byte[][] blank(byte[][] a) {
        return new byte[a.length][a.length == 0 ? 0 : a[0].length];
    }

    /** Copies the elements of {@code s} into {@code d} (tables of equivalent types). */
    public static void into(byte[] s, byte[] d) {
        System.arraycopy(s, 0, d, 0, Math.min(s.length, d.length));
    }

    public static void into(int[] s, int[] d) {
        System.arraycopy(s, 0, d, 0, Math.min(s.length, d.length));
    }

    public static void into(long[] s, long[] d) {
        System.arraycopy(s, 0, d, 0, Math.min(s.length, d.length));
    }

    public static void into(float[] s, float[] d) {
        System.arraycopy(s, 0, d, 0, Math.min(s.length, d.length));
    }

    public static void into(double[] s, double[] d) {
        System.arraycopy(s, 0, d, 0, Math.min(s.length, d.length));
    }

    public static void into(byte[][] s, byte[][] d) {
        for (int i = 0; i < Math.min(s.length, d.length); i++) {
            Chars.assign(d[i], s[i]);
        }
    }

    // ================================================================== bit strings

    /** BIT(B, FIRST, COUNT) of a bit string of {@code size} bits, bits counted from the left (6.3.3). */
    public static long bits(long b, long first, long count, int size, Site length, Site bounds) {
        Chars.check(first, count, size, length, bounds);
        return (b >>> (size - first - count)) & Ints.mask((int) count);
    }

    /** The bit string {@code b} of {@code size} bits with bits FIRST to FIRST+COUNT-1 replaced by {@code v}. */
    public static long setBits(long b, long first, long count, long v, int size) {
        int shift = (int) (size - first - count);
        long mask = Ints.mask((int) count) << shift;
        return (b & ~mask) | ((v << shift) & mask);
    }

    /** SHIFTL (6.3.5): {@code s} reports a count that is negative or above MAXBITS. */
    public static long shiftl(long b, long n, long maxBits, Site s, int size) {
        if (n < 0 || n > maxBits) {
            throw s.fail(n);
        }
        return n >= 64 ? 0 : (b << n) & Ints.mask(size);
    }

    public static long shiftr(long b, long n, long maxBits, Site s, int size) {
        if (n < 0 || n > maxBits) {
            throw s.fail(n);
        }
        return n >= 64 ? 0 : b >>> n;
    }

    // ================================================================== status values

    /**
     * NEXT(S, N) of a status value (6.3.2): the constant N places after S in its list, given the
     * representations of the constants in order; {@code s} reports a result outside the list.
     */
    public static long next(long rep, long n, long[] reps, Site s) {
        int idx = -1;
        for (int i = 0; i < reps.length; i++) {
            if (reps[i] == rep) {
                idx = i;
                break;
            }
        }
        long j = idx + n;
        if (idx < 0 || j < 0 || j >= reps.length) {
            throw s.fail("(" + s.statusText(rep) + ", " + n + ")");
        }
        return reps[(int) j];
    }

    // ================================================================== records of J73IO

    /** The record of INPUT or the text of GETARG as a string of {@code n} characters (blanks if none). */
    public static byte[] record(String r, int n) {
        return Chars.of(r == null ? "" : r, n);
    }

    /** The length of the record of INPUT or GETARG: at most {@code n}, or {@code none} if there is none. */
    public static long length(String r, int n, long none) {
        return r == null ? none : Math.min(r.length(), n);
    }
}
