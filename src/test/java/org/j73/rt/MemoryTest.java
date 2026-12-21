package org.j73.rt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/** The regions of overlay-declarations with an absolute address in the word memory. */
class MemoryTest {

    /** 16-bit words and 16-bit word addresses: 65536 words, the stack from word 65535 down to 32768. */
    private static Memory memory() {
        return new Memory(16, 16);
    }

    @Test
    void withoutRegionsStaticDataAndTheStackAreUnchanged() {
        Memory m = memory();
        assertEquals(1, m.allocateStatic(3));
        assertEquals(4, m.allocateStatic(2));
        assertEquals(65536 - 5, m.push(5));
    }

    @Test
    void staticDataSkipsARegion() {
        Memory m = memory();
        m.reserve(4, 3);
        assertEquals(1, m.allocateStatic(3));
        assertEquals(7, m.allocateStatic(1));
        assertEquals(8, m.allocateStatic(2));
    }

    @Test
    void staticDataSkipsAdjacentRegions() {
        Memory m = memory();
        m.reserve(3, 2);
        m.reserve(5, 2);
        assertEquals(1, m.allocateStatic(2));
        assertEquals(7, m.allocateStatic(2));
    }

    @Test
    void theStackStartsBelowARegionInTheUpperHalf() {
        Memory m = memory();
        m.reserve(61440, 16);
        m.reserve(65000, 16);
        assertEquals(61440 - 4, m.push(4));
        J73Error e = assertThrows(J73Error.class, () -> m.push(61440 - 32768));
        assertEquals("the stack of the program needs more than 28672 words (too deep a recursion?)", e.getMessage());
    }

    @Test
    void placeKeepsTheEndOfTheStaticData() {
        Memory m = memory();
        m.reserve(100, 2);
        m.place(100, Tables.encode(new long[] {7, 9}, 0, 2));
        assertEquals(7, m.get(100L * 16, 16));
        assertEquals(9, m.get(101L * 16, 16));
        assertEquals(1, m.staticTop());
        assertEquals(1, m.allocateStatic(1));
    }

    @Test
    void regionsTheMemoryCannotHoldAreRejected() {
        Memory m = memory();
        assertThrows(IllegalArgumentException.class, () -> m.reserve(0, 1));
        assertThrows(IllegalArgumentException.class, () -> m.reserve(65535, 2));
        assertThrows(IllegalArgumentException.class, () -> m.reserve(32767, 2));
    }

    @Test
    void regionsComeBeforeTheDataTheyWouldMeet() {
        Memory m = memory();
        m.allocateStatic(10);
        assertThrows(IllegalStateException.class, () -> m.reserve(5, 1));
        m.push(1);
        assertThrows(IllegalStateException.class, () -> m.reserve(60000, 1));
    }
}
