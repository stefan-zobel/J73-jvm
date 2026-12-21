package org.j73.rt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.j73.bus.TestDevices;
import org.junit.jupiter.api.Test;

/** The procedures of J73BUS on a word memory, without a program (docs/runtime-bus.md). */
class BusTest {

    /** 16-bit words and 16-bit word addresses, as on mil1750a. */
    private static Memory memory() {
        return new Memory(16, 16);
    }

    private static long word(Memory m, long w) {
        return m.get(w * 16, 16);
    }

    @Test
    void loopCountsFramesAndReturnsTheOutputsIncreased() {
        Memory m = memory();
        Bus bus = new Bus();
        m.set(101 * 16, 7, 16);
        m.set(102 * 16, 0xFFFF, 16);
        assertEquals(Bus.NORM, bus.open("loop  ", " FRAMES = 2 ", 100, 5, m, 1));
        assertEquals(0, word(m, 100));
        assertTrue(bus.frame());
        assertEquals(1, word(m, 100));
        assertEquals(8, word(m, 103));
        assertEquals(0, word(m, 104), "modulo the word size");
        assertFalse(bus.frame());
        assertEquals(2, word(m, 100));
        assertFalse(bus.frame(), "further frames change nothing");
        assertEquals(2, word(m, 100));
    }

    @Test
    void statusOfOpen() {
        Memory m = memory();
        Bus bus = new Bus();
        assertEquals(Bus.NODEV, bus.open("NONE", "", 100, 5, m, 1));
        assertEquals(Bus.OPTION, bus.open("LOOP", "FRAMES=X", 100, 5, m, 1));
        assertEquals(Bus.WINDOW, bus.open("LOOP", "", 0, 5, m, 1), "NULL");
        assertEquals(Bus.WINDOW, bus.open("LOOP", "", 100, 0, m, 1), "no words");
        assertEquals(Bus.WINDOW, bus.open("LOOP", "", 65530, 10, m, 1), "beyond the storage");
        assertEquals(Bus.WINDOW, bus.open("LOOP", "", 402, 5, m, 4), "not the first location of a word");
        assertEquals(Bus.WINDOW, bus.open("SENSOR", "", 100, 3, m, 1), "the device rejects it");
        assertEquals(Bus.NORM, bus.open("LOOP", "", 400, 5, m, 4));
        assertEquals(Bus.BUSY, bus.open("LOOP", "", 100, 5, m, 1));
        bus.shut();
        bus.shut();
        assertEquals(Bus.NORM, bus.open("LOOP", "", 100, 5, m, 1));
    }

    @Test
    void frameWithoutADevice() {
        Io.Failure f = assertThrows(Io.Failure.class, () -> new Bus().frame());
        assertEquals("BUSFRAME: no device is open", f.getMessage());
    }

    @Test
    void failuresOfADevice() {
        Memory m = memory();
        Bus bus = new Bus();
        Io.Failure f = assertThrows(Io.Failure.class, () -> bus.open("BROKEN", "OPEN", 100, 5, m, 1));
        assertEquals("BUSOPEN: the device BROKEN failed: no hardware", f.getMessage());
        assertEquals(Bus.NORM, bus.open("BROKEN", "", 100, 5, m, 1));
        f = assertThrows(Io.Failure.class, bus::frame);
        assertEquals("BUSFRAME: the device BROKEN failed: sensor lost", f.getMessage());
        bus.shut();
        assertEquals(Bus.NORM, bus.open("BROKEN", "OUTSIDE", 100, 5, m, 1));
        f = assertThrows(Io.Failure.class, bus::frame);
        assertEquals("BUSFRAME: the device BROKEN failed: word 5 is outside the window of 5 words", f.getMessage());
    }

    @Test
    void theEndOfTheProgramClosesTheDevice() {
        Memory m = memory();
        Bus bus = new Bus();
        int before = TestDevices.Sensor.CLOSED.get();
        assertEquals(Bus.NORM, bus.open("SENSOR", "", 100, 4, m, 1));
        assertEquals(0xFFFD, word(m, 100));
        m.set(103 * 16, -5, 16);
        assertTrue(bus.frame());
        assertEquals(0xFFF6, word(m, 100));
        bus.finish();
        bus.finish();
        assertEquals(before + 1, TestDevices.Sensor.CLOSED.get());
    }
}
