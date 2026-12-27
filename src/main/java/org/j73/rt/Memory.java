package org.j73.rt;

import java.math.BigInteger;
import java.util.Arrays;

/**
 * The storage of a running program: words of BITSINWORD bits, addressed by bit. Bit 0 of a word
 * is its leftmost (most significant) bit, as in the positions of specified tables (1589C 2.1.2.4).
 *
 * <p>The address space has as many words as a pointer of BITSINPOINTER bits can address (at most
 * {@link #LIMIT}). Word 0 is never allocated, so that address 0 can represent NULL. Static data is
 * allocated in the lower half from word 1 upwards; the stack of automatic data grows downwards
 * from the top of the upper half. Overlay-declarations with an absolute address occupy regions
 * reserved before the program runs ({@link #reserve}).
 */
public final class Memory {

    /** The largest number of words a program may address. */
    public static final long LIMIT = 1L << 26;

    private final int bitsInWord;
    private final long wordMask;
    private final long size;
    private final long half;
    private long[] low = new long[256];
    private long[] high = new long[256];
    /** The next free word of the static area. */
    private long staticTop = 1;
    /** The lowest word of the stack. */
    private long stackBottom;
    /** The word above the stack: the end of the address space, or the first absolute region above the middle. */
    private long stackTop;
    /** The regions of absolute overlays: pairs of first word and the word after the last. */
    private long[] regions = new long[0];
    /** The source of the contents of newly allocated words, or null: they are zero. */
    private java.util.SplittableRandom fill;
    /** Whether newly allocated words have all bits set. */
    private boolean ones;

    /**
     * @param bitsInWord BITSINWORD
     * @param addressBits the number of bits of a word address (BITSINPOINTER less the bits that
     *     select a location within a word)
     */
    public Memory(int bitsInWord, int addressBits) {
        if (bitsInWord < 1 || bitsInWord > 64) {
            throw new IllegalArgumentException("BITSINWORD " + bitsInWord + " is not supported");
        }
        this.bitsInWord = bitsInWord;
        this.wordMask = bitsInWord == 64 ? -1L : (1L << bitsInWord) - 1;
        this.size = addressBits >= 26 ? LIMIT : 1L << Math.max(addressBits, 4);
        this.half = size / 2;
        this.stackBottom = size;
        this.stackTop = size;
    }

    public int bitsInWord() {
        return bitsInWord;
    }

    /** Whether a word address lies in the address space (word 0, the representation of NULL, does not). */
    public boolean addressable(long word) {
        return word >= 1 && word < size;
    }

    /**
     * Fills every word allocated from now on with pseudo-random contents derived from {@code seed},
     * instead of zeros. The value of an uninitialized data object is undefined (1589C 2.1); this
     * shows whether a program depends on it.
     */
    public void fillUndefined(long seed) {
        fill = new java.util.SplittableRandom(seed);
    }

    /** Fills every word allocated from now on with one bits instead of zeros (see {@link #fillUndefined}). */
    public void fillUndefinedWithOnes() {
        ones = true;
    }

    private void fill(long first, long n) {
        if (fill != null || ones) {
            for (long w = first; w < first + n; w++) {
                setWord(w, (ones ? -1L : fill.nextLong()) & wordMask);
            }
        }
    }

    /** Sets {@code n} words from word {@code first} to zero. */
    public void clear(long first, long n) {
        for (long w = first; w < first + n; w++) {
            setWord(w, 0);
        }
    }

    /** The first word after the static data allocated so far. */
    public long staticTop() {
        return staticTop;
    }

    /**
     * Reserves {@code n} words from word {@code first} for an overlay-declaration with an absolute
     * address (1589C 2.6). Static data allocated afterwards skips the region; a region in the upper
     * half lowers the top of the stack to its first word, so the stack stays below it. Regions must
     * be reserved before the first push and before static data reaches them.
     */
    public void reserve(long first, long n) {
        if (first < 1 || n < 0 || first + n > size || first < half && first + n > half) {
            throw new IllegalArgumentException("words " + first + " to " + (first + n - 1)
                    + " cannot hold an absolute overlay");
        }
        if (first < staticTop && n > 0) {
            throw new IllegalStateException("static data was allocated before the absolute overlay at word " + first);
        }
        if (first >= half) {
            if (stackBottom != stackTop) {
                throw new IllegalStateException("the stack is in use");
            }
            stackTop = Math.min(stackTop, first);
            stackBottom = stackTop;
        }
        long[] r = Arrays.copyOf(regions, regions.length + 2);
        r[regions.length] = first;
        r[regions.length + 1] = first + n;
        regions = r;
        fill(first, n);
    }

    /** Allocates {@code n} words of static storage and returns the first. */
    public long allocateStatic(long n) {
        long first = staticTop;
        for (int i = 0; i < regions.length; i += 2) {
            if (first < regions[i + 1] && first + Math.max(n, 1) > regions[i]) {
                first = regions[i + 1];
                i = -2;
            }
        }
        if (first + n > half) {
            throw new J73Error(null, "the static data of the program needs more than " + (half - 1) + " words", null);
        }
        staticTop = first + Math.max(n, 0);
        fill(first, n);
        return first;
    }

    /** Pushes a stack frame of {@code n} words and returns its first word. */
    public long push(long n) {
        long first = stackBottom - Math.max(n, 0);
        if (first < half) {
            throw new J73Error(null, "the stack of the program needs more than " + (stackTop - half) + " words"
                    + " (too deep a recursion?)", null);
        }
        stackBottom = first;
        fill(first, n);
        return first;
    }

    /** The current lowest word of the stack. */
    public long stackMark() {
        return stackBottom;
    }

    /** Pops the stack back to {@code mark}, clearing the released words. */
    public void pop(long mark) {
        for (long w = stackBottom; w < mark; w++) {
            int i = (int) (size - 1 - w);
            if (i < high.length) {
                high[i] = 0;
            }
        }
        stackBottom = mark;
    }

    private long word(long w) {
        if (w < half) {
            return w < low.length ? low[(int) w] : 0;
        }
        int i = (int) (size - 1 - w);
        return i < high.length ? high[i] : 0;
    }

    private void setWord(long w, long v) {
        if (w < half) {
            if (w >= low.length) {
                low = Arrays.copyOf(low, (int) Math.min(half, Math.max(w + 1, (long) low.length * 2)));
            }
            low[(int) w] = v;
        } else {
            int i = (int) (size - 1 - w);
            if (i >= high.length) {
                high = Arrays.copyOf(high, (int) Math.min(size - half, Math.max(i + 1L, (long) high.length * 2)));
            }
            high[i] = v;
        }
    }

    private void check(long bit, long n) {
        if (bit < bitsInWord || n < 0 || bit + n > size * bitsInWord) {
            throw new J73Error(null, "the address " + Math.floorDiv(bit, bitsInWord) + " lies outside the storage"
                    + " of the program", null);
        }
    }

    /** Reads {@code n} bits (at most 63) starting at bit address {@code bit}, as an unsigned number. */
    public long readLong(long bit, int n) {
        check(bit, n);
        long r = 0;
        while (n > 0) {
            long w = bit / bitsInWord;
            int b = (int) (bit % bitsInWord);
            int take = Math.min(n, bitsInWord - b);
            long chunk = (word(w) >>> (bitsInWord - b - take)) & mask(take);
            r = (r << take) | chunk;
            n -= take;
            bit += take;
        }
        return r;
    }

    /** Writes the low {@code n} bits (at most 63) of {@code v} at bit address {@code bit}. */
    public void writeLong(long bit, int n, long v) {
        check(bit, n);
        while (n > 0) {
            long w = bit / bitsInWord;
            int b = (int) (bit % bitsInWord);
            int take = Math.min(n, bitsInWord - b);
            long chunk = (v >>> (n - take)) & mask(take);
            int shift = bitsInWord - b - take;
            long m = mask(take) << shift;
            setWord(w, ((word(w) & ~m) | (chunk << shift)) & wordMask);
            n -= take;
            bit += take;
        }
    }

    /** Reads {@code n} bits starting at bit address {@code bit}, as an unsigned number. */
    public BigInteger read(long bit, long n) {
        if (n <= 63) {
            return BigInteger.valueOf(readLong(bit, (int) n));
        }
        BigInteger r = BigInteger.ZERO;
        long left = n;
        long at = bit;
        while (left > 0) {
            int take = (int) Math.min(left, 62);
            r = r.shiftLeft(take).or(BigInteger.valueOf(readLong(at, take)));
            left -= take;
            at += take;
        }
        return r;
    }

    /** Writes the low {@code n} bits of {@code v} at bit address {@code bit}. */
    public void write(long bit, long n, BigInteger v) {
        if (n <= 63) {
            writeLong(bit, (int) n, v.longValue());
            return;
        }
        long left = n;
        long at = bit;
        while (left > 0) {
            int take = (int) Math.min(left, 62);
            long chunk = v.shiftRight((int) (left - take)).longValue() & mask(take);
            writeLong(at, take, chunk);
            left -= take;
            at += take;
        }
    }

    /** Copies {@code n} bits from one bit address to another. */
    public void copy(long from, long to, long n) {
        if (from == to || n <= 0) {
            return;
        }
        write(to, n, read(from, n));
    }

    /**
     * Copies a table entry of {@code words} words. The words of an entry of a parallel table do not
     * follow each other: {@code fromStep} and {@code toStep} are the distances between them, in
     * words. All words are read before the first is stored.
     */
    public void copyEntry(long from, long fromStep, long to, long toStep, int words) {
        long[] entry = new long[words];
        for (int i = 0; i < words; i++) {
            entry[i] = get(from + i * fromStep * bitsInWord, bitsInWord);
        }
        for (int i = 0; i < words; i++) {
            set(to + i * toStep * bitsInWord, entry[i], bitsInWord);
        }
    }

    // ================================================================== typed access (compiled code)

    /** Reads an n-bit field (n at most 64) as an unsigned number. */
    public long get(long bit, int n) {
        if (n <= 32) {
            return readLong(bit, n);
        }
        return (readLong(bit, n - 32) << 32) | readLong(bit + n - 32, 32);
    }

    /** Reads an n-bit field (n at most 64) as a two's complement number. */
    public long getSigned(long bit, int n) {
        long v = get(bit, n);
        return n >= 64 ? v : (v << (64 - n)) >> (64 - n);
    }

    /** Writes the low n bits (n at most 64) of a value into a field. */
    public void set(long bit, long v, int n) {
        if (n <= 32) {
            writeLong(bit, n, v);
            return;
        }
        writeLong(bit, n - 32, v >>> 32);
        writeLong(bit + n - 32, 32, v);
    }

    // Adding zero turns a negative zero into zero, which has no sign (Floats). The bits of an
    // infinity or a NaN are no value of a floating type: REP, an overlay or items that share bits
    // can put them into a floating variable, and the program stops where it uses them as a value.
    // The Raw methods take any bits: for an output parameter, which may be undefined when the
    // subroutine is invoked (2.1, 3.3).

    private static float floatOf(long bits, Site site) {
        if ((bits & 0x7F800000L) == 0x7F800000L) {
            throw site.fail(Long.toHexString(bits));
        }
        return Float.intBitsToFloat((int) bits) + 0.0f;
    }

    private static double doubleOf(long bits, Site site) {
        if ((bits & 0x7FF0000000000000L) == 0x7FF0000000000000L) {
            throw site.fail(Long.toHexString(bits));
        }
        return Double.longBitsToDouble(bits) + 0.0;
    }

    /** A 32-bit IEEE 754 value in the low bits of an n-bit field. */
    public float getFloat(long bit, int n, Site site) {
        return floatOf(get(bit, n), site);
    }

    public float getFloatRaw(long bit, int n) {
        return Float.intBitsToFloat((int) get(bit, n)) + 0.0f;
    }

    public void setFloat(long bit, float v, int n) {
        set(bit, Float.floatToRawIntBits(v) & 0xFFFFFFFFL, n);
    }

    /** A 64-bit IEEE 754 value in an n-bit field. */
    /** A MIL-STD-1750A floating value of {@code digits} digits in a field of {@code n} bits. */
    public double getFloat1750(long bit, int n, int digits) {
        return Floats1750.decode(get(bit, n), digits);
    }

    public void setFloat1750(long bit, double v, int n, int digits) {
        set(bit, Floats1750.encode(v, digits), n);
    }

    public double getDouble(long bit, int n, Site site) {
        return doubleOf(get(bit, n), site);
    }

    public double getDoubleRaw(long bit, int n) {
        return Double.longBitsToDouble(get(bit, n)) + 0.0;
    }

    public void setDouble(long bit, double v, int n) {
        set(bit, Double.doubleToRawLongBits(v), n);
    }

    // ================================================================== fields at a known place (compiled code)
    //
    // The compiler knows the word size and the layout of the data, so it passes the word and the
    // place within the word separately. These methods then need no division.

    private J73Error outside(long w) {
        return new J73Error(null, "the address " + w + " lies outside the storage of the program", null);
    }

    /**
     * Reads a field that lies in word {@code w}, as an unsigned number: the bits {@code mask}
     * selects after a right shift by {@code shift}.
     */
    public long get1(long w, int shift, long mask) {
        if (w < 1 || w >= size) {
            throw outside(w);
        }
        return (word(w) >>> shift) & mask;
    }

    /**
     * Reads a field that lies in word {@code w}, as a two's complement number: a left shift by
     * {@code left} moves its first bit to the top of a long, an arithmetic right shift by
     * {@code right} its last bit to the bottom.
     */
    public long getSigned1(long w, int left, int right) {
        if (w < 1 || w >= size) {
            throw outside(w);
        }
        return (word(w) << left) >> right;
    }

    /** Writes the bits of {@code v} that {@code mask} selects into word {@code w}, {@code shift} bits from its right end. */
    public void set1(long w, long v, int shift, long mask) {
        if (w < 1 || w >= size) {
            throw outside(w);
        }
        setWord(w, (word(w) & ~(mask << shift)) | ((v & mask) << shift));
    }

    /** The word after the last one a field of {@code n} bits from bit {@code b} of word {@code w} touches. */
    private long end(long w, int b, int n) {
        long e = w + 1;
        for (int left = b + n - bitsInWord; left > 0; left -= bitsInWord) {
            e++;
        }
        return e;
    }

    /**
     * Reads an n-bit field (n at most 64) that starts at bit {@code b} of word {@code w}
     * (0 &lt;= b &lt; BITSINWORD), as an unsigned number.
     */
    public long getAt(long w, int b, int n) {
        if (w < 1 || end(w, b, n) > size) {
            throw outside(w);
        }
        long r = 0;
        while (n > 0) {
            int take = Math.min(n, bitsInWord - b);
            r = (r << take) | ((word(w) >>> (bitsInWord - b - take)) & mask(take));
            n -= take;
            b = 0;
            w++;
        }
        return r;
    }

    /** As {@link #getAt}, as a two's complement number. */
    public long getSignedAt(long w, int b, int n) {
        long v = getAt(w, b, n);
        return n >= 64 ? v : (v << (64 - n)) >> (64 - n);
    }

    /** Writes the low n bits (n at most 64) of {@code v} into the field that starts at bit {@code b} of word {@code w}. */
    public void setAt(long w, int b, long v, int n) {
        if (w < 1 || end(w, b, n) > size) {
            throw outside(w);
        }
        while (n > 0) {
            int take = Math.min(n, bitsInWord - b);
            int shift = bitsInWord - b - take;
            long m = mask(take) << shift;
            setWord(w, (word(w) & ~m) | (((v >>> (n - take)) << shift) & m));
            n -= take;
            b = 0;
            w++;
        }
    }

    public float getFloatAt(long w, int b, int n, Site site) {
        return floatOf(getAt(w, b, n), site);
    }

    public void setFloatAt(long w, int b, float v, int n) {
        setAt(w, b, Float.floatToRawIntBits(v) & 0xFFFFFFFFL, n);
    }

    public double getFloat1750At(long w, int b, int n, int digits) {
        return Floats1750.decode(getAt(w, b, n), digits);
    }

    public void setFloat1750At(long w, int b, double v, int n, int digits) {
        setAt(w, b, Floats1750.encode(v, digits), n);
    }

    public double getDoubleAt(long w, int b, int n, Site site) {
        return doubleOf(getAt(w, b, n), site);
    }

    public void setDoubleAt(long w, int b, double v, int n) {
        setAt(w, b, Double.doubleToRawLongBits(v), n);
    }

    /**
     * The word a pointer value designates, as {@link #word}, for a LOCSINWORD of 2**shift
     * ({@code low} is LOCSINWORD - 1).
     */
    public long wordOf(long pointer, int shift, long low, Site nul, Site invalid) {
        if (pointer == 0) {
            throw nul.fail();
        }
        long w = pointer >> shift;
        if (pointer < 0 || (pointer & low) != 0 || w >= size) {
            throw invalid.fail(pointer);
        }
        return w;
    }

    /** The characters of a field of {@code width} bits, right-aligned in it, one byte of {@code bb} bits each. */
    public byte[] getChars(long bit, long width, int bb) {
        int n = (int) (width / bb);
        long at = bit + width - (long) n * bb;
        byte[] r = new byte[n];
        for (int k = 0; k < n; k++) {
            r[k] = (byte) readLong(at + (long) k * bb, bb);
        }
        return r;
    }

    /** Stores characters into a field of {@code width} bits, right-aligned, padding with blanks. */
    public void setChars(long bit, byte[] s, long width, int bb) {
        int n = (int) (width / bb);
        long at = bit + width - (long) n * bb;
        if (at > bit) {
            writeLong(bit, (int) (at - bit), 0);
        }
        for (int k = 0; k < n; k++) {
            writeLong(at + (long) k * bb, bb, k < s.length ? s[k] & 0xFF : ' ');
        }
    }

    /**
     * The word a pointer value designates (6.1): NULL ({@code nul}) and values that are not the
     * address of a word of storage ({@code invalid}) cannot be dereferenced.
     */
    public long word(long pointer, int locsInWord, Site nul, Site invalid) {
        if (pointer == 0) {
            throw nul.fail();
        }
        if (!validPointer(pointer, locsInWord)) {
            throw invalid.fail(pointer);
        }
        return pointer / locsInWord;
    }

    private boolean validPointer(long a, int locsInWord) {
        return a > 0 && a % locsInWord == 0 && addressable(a / locsInWord);
    }

    /** NEXT of a pointer (6.3.2): {@code n} words further; {@code site} reports a result that is not a word. */
    public long next(long pointer, long n, int locsInWord, Site site) {
        long r = pointer + n * locsInWord;
        if (!validPointer(pointer, locsInWord) || (r != 0 && !validPointer(r, locsInWord))) {
            throw site.fail("(" + pointer + ", " + n + ")");
        }
        return r;
    }

    /**
     * Stores words from {@code from} on, each a group of characters as {@code Tables.encode} makes
     * them, without changing the end of the static data: the contents of an absolute region.
     */
    public void place(long from, String words) {
        long[] ws = Tables.decode(words);
        for (int i = 0; i < ws.length; i++) {
            setWord(from + i, ws[i] & wordMask);
        }
    }

    /** Stores words from {@code from} on, each a group of characters as {@code Tables.encode} makes them. */
    public void load(long from, String words) {
        long[] ws = Tables.decode(words);
        for (int i = 0; i < ws.length; i++) {
            setWord(from + i, ws[i] & wordMask);
        }
        staticTop = Math.max(staticTop, from + ws.length);
    }

    private static long mask(int n) {
        return n >= 64 ? -1L : (1L << n) - 1;
    }
}
