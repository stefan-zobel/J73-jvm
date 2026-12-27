package org.j73.rt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * The access to fields at a known place (a word and a bit of the word), which compiled programs
 * use, against the access by bit address, which the interpreter uses: both must read and write
 * the same bits and report the same errors.
 */
class MemoryFieldTest {

    private static final int[] WORD_SIZES = {8, 12, 16, 24, 32, 36, 48, 64};
    /** 256 words: 1 to 127 hold static data, 128 to 255 the stack. */
    private static final int ADDRESS_BITS = 8;
    private static final int WORDS = 1 << ADDRESS_BITS;

    private static Memory filled(int bitsInWord, long seed) {
        Memory m = new Memory(bitsInWord, ADDRESS_BITS);
        Random r = new Random(seed);
        for (int w = 1; w < WORDS; w++) {
            m.set((long) w * bitsInWord, r.nextLong(), bitsInWord);
        }
        return m;
    }

    private static long mask(int n) {
        return n >= 64 ? -1L : (1L << n) - 1;
    }

    private static void assertSameWords(Memory a, Memory b, int bitsInWord, String what) {
        for (int w = 1; w < WORDS; w++) {
            assertEquals(a.get((long) w * bitsInWord, bitsInWord), b.get((long) w * bitsInWord, bitsInWord),
                    what + ": word " + w);
        }
    }

    @Test
    void fieldsAtAKnownPlaceReadTheSameBits() {
        Random r = new Random(1589);
        for (int bw : WORD_SIZES) {
            Memory m = filled(bw, bw);
            for (int i = 0; i < 20000; i++) {
                int n = 1 + r.nextInt(64);
                int b = r.nextInt(bw);
                int span = (b + n + bw - 1) / bw;
                long w = 1 + r.nextInt(WORDS - span);
                long bit = w * bw + b;
                String what = "BITSINWORD " + bw + ", word " + w + ", bit " + b + ", " + n + " bits";
                assertEquals(m.get(bit, n), m.getAt(w, b, n), what);
                assertEquals(m.getSigned(bit, n), m.getSignedAt(w, b, n), what);
                if (b + n <= bw) {
                    // the constants the compiler passes for a field within one word
                    assertEquals(m.get(bit, n), m.get1(w, bw - b - n, mask(n)), what);
                    assertEquals(m.getSigned(bit, n), m.getSigned1(w, 64 - bw + b, 64 - n), what);
                }
            }
        }
    }

    @Test
    void fieldsAtAKnownPlaceWriteTheSameBits() {
        Random r = new Random(1750);
        for (int bw : WORD_SIZES) {
            Memory byBit = filled(bw, bw);
            Memory byWord = filled(bw, bw);
            Memory oneWord = filled(bw, bw);
            for (int i = 0; i < 5000; i++) {
                int n = 1 + r.nextInt(64);
                int b = r.nextInt(bw);
                int span = (b + n + bw - 1) / bw;
                long w = 1 + r.nextInt(WORDS - span);
                long v = r.nextLong();
                byBit.set(w * bw + b, v, n);
                byWord.setAt(w, b, v, n);
                if (b + n <= bw) {
                    oneWord.set1(w, v, bw - b - n, mask(n));
                } else {
                    oneWord.setAt(w, b, v, n);
                }
            }
            assertSameWords(byBit, byWord, bw, "setAt, BITSINWORD " + bw);
            assertSameWords(byBit, oneWord, bw, "set1, BITSINWORD " + bw);
        }
    }

    @Test
    void floatingValuesAtAKnownPlace() {
        Memory a = new Memory(16, ADDRESS_BITS);
        Memory b = new Memory(16, ADDRESS_BITS);
        a.setFloat(10 * 16, 1.5f, 32);
        b.setFloatAt(10, 0, 1.5f, 32);
        a.setDouble(20 * 16, -2.25, 64);
        b.setDoubleAt(20, 0, -2.25, 64);
        a.setFloat1750(30 * 16, 0.375, 32, 23);
        b.setFloat1750At(30, 0, 0.375, 32, 23);
        a.setFloat1750(40 * 16, -1234.5, 48, 39);
        b.setFloat1750At(40, 0, -1234.5, 48, 39);
        assertSameWords(a, b, 16, "floating values");
        assertEquals(1.5f, b.getFloatAt(10, 0, 32, null));
        assertEquals(-2.25, b.getDoubleAt(20, 0, 64, null));
        assertEquals(a.getFloat1750(30 * 16, 32, 23), b.getFloat1750At(30, 0, 32, 23));
        assertEquals(a.getFloat1750(40 * 16, 48, 39), b.getFloat1750At(40, 0, 48, 39));
    }

    @Test
    void fieldsOutsideTheStorageGiveTheSameError() {
        for (int bw : new int[] {16, 32}) {
            Memory m = new Memory(bw, ADDRESS_BITS);
            // word 0, the last word and beyond, and a field that leaves the storage in its second word
            long[][] places = {{0, 0, 8}, {WORDS, 0, 8}, {WORDS + 5, 3, 4}, {WORDS - 1, 4, bw}, {-3, 0, 8}};
            for (long[] p : places) {
                long w = p[0];
                int b = (int) p[1];
                int n = (int) p[2];
                String expected = assertThrows(J73Error.class, () -> m.get(w * bw + b, n)).getMessage();
                assertEquals(expected, assertThrows(J73Error.class, () -> m.getAt(w, b, n)).getMessage());
                assertEquals(expected, assertThrows(J73Error.class, () -> m.getSignedAt(w, b, n)).getMessage());
                assertEquals(expected, assertThrows(J73Error.class, () -> m.setAt(w, b, 1, n)).getMessage());
                assertEquals(expected, assertThrows(J73Error.class, () -> m.set(w * bw + b, 1, n)).getMessage());
                if (b + n <= bw) {
                    assertEquals(expected,
                            assertThrows(J73Error.class, () -> m.get1(w, bw - b - n, mask(n))).getMessage());
                    assertEquals(expected,
                            assertThrows(J73Error.class, () -> m.getSigned1(w, 64 - bw + b, 64 - n)).getMessage());
                    assertEquals(expected,
                            assertThrows(J73Error.class, () -> m.set1(w, 1, bw - b - n, mask(n))).getMessage());
                }
            }
            // the last word itself is storage
            m.set1(WORDS - 1, 5, 0, mask(8));
            assertEquals(5, m.getAt(WORDS - 1, bw - 8, 8));
        }
    }

    @Test
    void pointersAreCheckedAsByDivision() {
        Site nul = new Site("6.1/C18", "a NULL pointer cannot be dereferenced (6.1)", "", "t.jov:1:1");
        Site invalid = new Site("6.1/C17", "the pointer value ", " is not the address of a word of storage (6.1)",
                "t.jov:1:1");
        Memory m = new Memory(32, ADDRESS_BITS);
        for (int shift = 0; shift <= 3; shift++) {
            int locs = 1 << shift;
            for (long p = -3L * locs; p <= (WORDS + 3L) * locs; p++) {
                long pointer = p;
                int s = shift;
                String what = "LOCSINWORD " + locs + ", pointer " + pointer;
                long expected;
                try {
                    expected = m.word(pointer, locs, nul, invalid);
                } catch (J73Error e) {
                    assertEquals(e.getMessage(),
                            assertThrows(J73Error.class, () -> m.wordOf(pointer, s, locs - 1, nul, invalid), what)
                                    .getMessage(), what);
                    continue;
                }
                assertEquals(expected, m.wordOf(pointer, shift, locs - 1, nul, invalid), what);
            }
        }
    }
}
