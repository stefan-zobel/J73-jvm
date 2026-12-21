package org.j73.rt;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Character strings of compiled programs: a {@code byte[]} of the string's length, one byte per
 * character. A variable owns its array; values are copied into it, never shared with it.
 */
public final class Chars {

    private static final byte BLANK = ' ';

    private Chars() {}

    /** The characters of a literal or of a text of the library. */
    public static byte[] of(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    /** A text of the given length: truncated or padded with blanks on the right. */
    public static byte[] of(String s, int n) {
        return convert(of(s), n);
    }

    public static String str(byte[] b) {
        return new String(b, StandardCharsets.ISO_8859_1);
    }

    /** A new string of {@code n} characters from {@code s}, truncated or padded with blanks (7.0). */
    public static byte[] convert(byte[] s, int n) {
        byte[] r = Arrays.copyOf(s, n);
        if (s.length < n) {
            Arrays.fill(r, s.length, n, BLANK);
        }
        return r;
    }

    /** Assigns {@code s} to the variable {@code dst}: truncated or padded with blanks. */
    public static void assign(byte[] dst, byte[] s) {
        int n = Math.min(dst.length, s.length);
        System.arraycopy(s, 0, dst, 0, n);
        if (n < dst.length) {
            Arrays.fill(dst, n, dst.length, BLANK);
        }
    }

    /** A copy of a string (the value of an input parameter). */
    public static byte[] copy(byte[] s) {
        return s.clone();
    }

    /** Compares two strings, the shorter padded with blanks (5.2.1). */
    public static int compare(byte[] a, byte[] b) {
        int n = Math.max(a.length, b.length);
        for (int i = 0; i < n; i++) {
            int x = i < a.length ? a[i] & 0xFF : BLANK;
            int y = i < b.length ? b[i] & 0xFF : BLANK;
            if (x != y) {
                return x - y;
            }
        }
        return 0;
    }

    /**
     * Checks a substring of a string of {@code size} characters or bits (6.1, 6.3.3, 6.3.4):
     * {@code length} reports a length that is not positive, {@code bounds} one beyond the string.
     */
    public static void check(long first, long count, long size, Site length, Site bounds) {
        if (count <= 0) {
            throw length.fail(Long.toString(count));
        }
        if (first < 0 || first >= size || first + count > size) {
            throw bounds.fail("(" + first + ", " + count + ")");
        }
    }

    /** BYTE(S, FIRST, COUNT): the substring, padded with blanks to the length of S (6.3.4). */
    /**
     * The strings of one character, shared: compiled code never changes a value in place, only
     * the strings of variables, which are arrays of their own.
     */
    private static final byte[][] ONE = new byte[256][];

    static {
        for (int i = 0; i < ONE.length; i++) {
            ONE[i] = new byte[] {(byte) i};
        }
    }

    /** {@code (* C 1 *)(BYTE(S, FIRST, COUNT))}: the first character of the substring (6.3.4, 7.0). */
    public static byte[] first(byte[] s, long first, long count, Site length, Site bounds) {
        check(first, count, s.length, length, bounds);
        return ONE[s[(int) first] & 0xFF];
    }

    /** (* C 1 *)(BYTE(S, FIRST, COUNT)): the code of the first character of the substring. */
    public static int at(byte[] s, long first, long count, Site length, Site bounds) {
        check(first, count, s.length, length, bounds);
        return s[(int) first] & 0xFF;
    }

    public static byte[] sub(byte[] s, long first, long count, Site length, Site bounds) {
        check(first, count, s.length, length, bounds);
        byte[] r = new byte[s.length];
        System.arraycopy(s, (int) first, r, 0, (int) count);
        Arrays.fill(r, (int) count, s.length, BLANK);
        return r;
    }

    /** BYTE(S, FIRST, COUNT) = V: assigns V to the substring of the variable S (6.1). */
    public static void store(byte[] dst, long first, long count, byte[] v, Site length, Site bounds) {
        check(first, count, dst.length, length, bounds);
        int n = (int) count;
        int m = Math.min(n, v.length);
        System.arraycopy(v, 0, dst, (int) first, m);
        if (m < n) {
            Arrays.fill(dst, (int) first + m, (int) first + n, BLANK);
        }
    }

    /** BYTE(S, FIRST, COUNT) = V for a value V of one character, given by its code (6.1). */
    public static void put(byte[] dst, long first, long count, int code, Site length, Site bounds) {
        check(first, count, dst.length, length, bounds);
        dst[(int) first] = (byte) code;
        if (count > 1) {
            Arrays.fill(dst, (int) first + 1, (int) (first + count), BLANK);
        }
    }

    /** The bits of the characters of a string, one byte each, the first character leftmost (7.0). */
    public static long bits(byte[] s, int bitsInByte) {
        long r = 0;
        for (byte b : s) {
            r = (r << bitsInByte) | (b & ((1 << bitsInByte) - 1));
        }
        return r;
    }

    /** The characters a bit string of {@code size} bits represents, one byte per character (7.0). */
    public static byte[] decode(long bits, int size, int bitsInByte) {
        int n = size / bitsInByte;
        if (n == 1 && bitsInByte <= 8) {
            return ONE[(int) bits & ((1 << bitsInByte) - 1)];
        }
        byte[] r = new byte[n];
        for (int i = 0; i < n; i++) {
            int shift = (n - 1 - i) * bitsInByte;
            r[i] = (byte) (shift >= 64 ? 0 : (bits >>> shift) & ((1 << bitsInByte) - 1));
        }
        return r;
    }
}
