package org.j73.bus.mil1553;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.j73.bus.BusDevice;
import org.j73.bus.BusException;
import org.j73.bus.Window;
import org.junit.jupiter.api.Test;

/** The bus of docs/bus-mil1553.md on a window of an array, without a J73 program. */
class Mil1553Test {

    /** A window over an array of words. */
    static final class ArrayWindow implements Window {
        final long[] words;
        final int bits;

        ArrayWindow(int words, int bits) {
            this.words = new long[words];
            this.bits = bits;
        }

        @Override
        public int bitsInWord() {
            return bits;
        }

        @Override
        public long words() {
            return words.length;
        }

        @Override
        public long get(long i) {
            return words[(int) i];
        }

        @Override
        public long getSigned(long i) {
            long w = words[(int) i];
            return w >= 1L << (bits - 1) ? w - (1L << bits) : w;
        }

        @Override
        public void set(long i, long value) {
            words[(int) i] = value & ((1L << bits) - 1);
        }
    }

    /** A terminal that records what it receives and transmits words given in advance. */
    static final class Recorder implements Terminal {
        final List<String> log = new ArrayList<>();
        int[] reply = {};
        boolean legal = true;
        int flags;
        int bit;

        @Override
        public boolean receive(int subaddress, int[] words, boolean broadcast) {
            StringBuilder s = new StringBuilder("receive " + subaddress + (broadcast ? " broadcast" : ""));
            for (int w : words) {
                s.append(' ').append(Integer.toHexString(w));
            }
            log.add(s.toString());
            return legal;
        }

        @Override
        public boolean transmit(int subaddress, int[] words) {
            log.add("transmit " + subaddress + " " + words.length);
            System.arraycopy(reply, 0, words, 0, Math.min(reply.length, words.length));
            return legal;
        }

        @Override
        public int flags() {
            return flags;
        }

        @Override
        public void synchronize() {
            log.add("synchronize");
        }

        @Override
        public void synchronize(int data) {
            log.add("synchronize " + Integer.toHexString(data));
        }

        @Override
        public int bitWord() {
            return bit;
        }
    }

    private static final int H = Mil1553.HEADER_WORDS;
    private static final int B = Mil1553.BLOCK_WORDS;

    static int command(int rt, int transmit, int sa, int count) {
        return rt << 11 | transmit << 10 | sa << 5 | (count & 31);
    }

    private final ArrayWindow w = new ArrayWindow(H + 4 * B, 16);

    /** Sets block {@code b} (from 0) with command words, control word and data words. */
    private void block(int b, int command1, int command2, int control, int... data) {
        int base = H + b * B;
        w.set(base, command1);
        w.set(base + 1, command2);
        w.set(base + 2, control);
        for (int i = 0; i < data.length; i++) {
            w.set(base + 6 + i, data[i]);
        }
    }

    private long at(int b, int offset) {
        return w.get(H + b * B + offset);
    }

    private long[] data(int b, int n) {
        long[] d = new long[n];
        for (int i = 0; i < n; i++) {
            d[i] = at(b, 6 + i);
        }
        return d;
    }

    private Mil1553 bus(int blocks) throws BusException {
        Mil1553 bus = new Mil1553(w);
        w.set(1, blocks);
        return bus;
    }

    @Test
    void controllerToTerminal() throws Exception {
        Mil1553 bus = bus(1);
        Recorder rt = new Recorder();
        bus.attach(5, rt);
        block(0, command(5, 0, 3, 2), 0, 0, 0x1234, 0xABCD);
        bus.frame();
        assertEquals(List.of("receive 3 1234 abcd"), rt.log);
        assertEquals(Mil1553.DONE, at(0, 3));
        assertEquals(5 << 11, at(0, 4));
        assertEquals(1, w.get(0));
        assertEquals(3 * 20 + 8 + 20 + 4, w.get(2));
        assertEquals(0, w.get(3));
    }

    @Test
    void terminalToController() throws Exception {
        Mil1553 bus = bus(2);
        Recorder rt = new Recorder();
        rt.reply = new int[32];
        rt.reply[0] = 7;
        rt.reply[1] = 8;
        rt.reply[2] = 0x1FFFF;
        rt.reply[31] = 99;
        bus.attach(30, rt);
        block(0, command(30, 1, 4, 3), 0, 0);
        block(1, command(30, 1, 5, 0), 0, 0);
        bus.frame();
        assertEquals(List.of("transmit 4 3", "transmit 5 32"), rt.log);
        assertArrayEquals(new long[] {7, 8, 0xFFFF}, data(0, 3));
        assertEquals(99, at(1, 6 + 31), "a word count of 0 means 32");
        assertEquals(30 << 11, at(0, 4));
        assertEquals((20 + 28 + 3 * 20 + 4) + (20 + 28 + 32 * 20 + 4), w.get(2));
    }

    @Test
    void missingTerminal() throws Exception {
        Mil1553 bus = bus(2);
        block(0, command(9, 0, 1, 1), 0, 0, 5);
        block(1, command(9, 1, 1, 1), 0, 0);
        bus.frame();
        assertEquals(Mil1553.DONE | Mil1553.NO_RESPONSE, at(0, 3));
        assertEquals(0, at(0, 4));
        assertEquals(Mil1553.DONE | Mil1553.NO_RESPONSE, at(1, 3));
        assertEquals((40 + 14 + 4) + (20 + 14 + 4), w.get(2));
        assertEquals(2, w.get(3));
    }

    @Test
    void broadcastAndTransmitStatusWord() throws Exception {
        Mil1553 bus = bus(3);
        Recorder one = new Recorder();
        Recorder two = new Recorder();
        bus.attach(1, one);
        bus.attach(2, two);
        block(0, command(31, 0, 7, 1), 0, 0, 0x42);
        block(1, command(1, 1, 0, 2), 0, 0);
        block(2, command(2, 0, 7, 1), 0, 0, 0x43);
        bus.frame();
        assertEquals(List.of("receive 7 broadcast 42"), one.log);
        assertEquals(List.of("receive 7 broadcast 42", "receive 7 43"), two.log);
        assertEquals(Mil1553.DONE, at(0, 3));
        assertEquals(0, at(0, 4));
        assertEquals(1 << 11 | 0x0010, at(1, 4), "transmit status word shows the broadcast");
        assertEquals(Mil1553.DONE, at(1, 3));
        assertEquals(2 << 11, at(2, 4), "a new command resets the broadcast bit");
        assertEquals((40 + 4) + (20 + 28 + 4) + (40 + 28 + 4), w.get(2));
    }

    @Test
    void terminalToTerminal() throws Exception {
        Mil1553 bus = bus(2);
        Recorder a = new Recorder();
        Recorder b = new Recorder();
        Recorder c = new Recorder();
        b.reply = new int[] {5, 6};
        bus.attach(1, a);
        bus.attach(2, b);
        bus.attach(3, c);
        block(0, command(1, 0, 2, 2), command(2, 1, 3, 2), Mil1553.RT_TO_RT);
        block(1, command(31, 0, 4, 2), command(2, 1, 3, 2), Mil1553.RT_TO_RT);
        bus.frame();
        assertEquals(List.of("receive 2 5 6", "receive 4 broadcast 5 6"), a.log);
        assertEquals(List.of("transmit 3 2", "transmit 3 2"), b.log);
        assertEquals(List.of("receive 4 broadcast 5 6"), c.log);
        assertArrayEquals(new long[] {5, 6}, data(0, 2));
        assertEquals(1 << 11, at(0, 4));
        assertEquals(2 << 11, at(0, 5));
        assertEquals(0, at(1, 4));
        assertEquals(2 << 11, at(1, 5));
        assertEquals(Mil1553.DONE, at(1, 3));
        assertEquals((40 + 28 + 40 + 28 + 4) + (40 + 28 + 40 + 4), w.get(2));
    }

    @Test
    void terminalToTerminalWithoutSender() throws Exception {
        Mil1553 bus = bus(1);
        Recorder a = new Recorder();
        bus.attach(1, a);
        block(0, command(1, 0, 2, 2), command(2, 1, 3, 2), Mil1553.RT_TO_RT);
        bus.frame();
        assertEquals(List.of(), a.log, "the receiver takes no part");
        assertEquals(Mil1553.DONE | Mil1553.NO_RESPONSE_2, at(0, 3));
        assertEquals(40 + 14 + 4, w.get(2));
    }

    @Test
    void modeCodes() throws Exception {
        Mil1553 bus = bus(4);
        Recorder rt = new Recorder();
        rt.bit = 0xBEEF;
        bus.attach(1, rt);
        block(0, command(1, 1, 0, 1), 0, 0);
        block(1, command(1, 0, 31, 17), 0, 0, 0x55);
        block(2, command(1, 1, 0, 18), 0, 0);
        block(3, command(1, 1, 31, 19), 0, 0);
        bus.frame();
        assertEquals(List.of("synchronize", "synchronize 55"), rt.log);
        assertEquals(command(1, 0, 31, 17), at(2, 6), "transmit last command");
        assertEquals(0xBEEF, at(3, 6));
        for (int b = 0; b < 4; b++) {
            assertEquals(Mil1553.DONE, at(b, 3));
            assertEquals(1 << 11, at(b, 4));
        }
        assertEquals((20 + 28 + 4) + (40 + 28 + 4) + (20 + 28 + 20 + 4) + (20 + 28 + 20 + 4), w.get(2));
    }

    @Test
    void illegalModeCodeKeepsTheMessageErrorForTransmitStatus() throws Exception {
        Mil1553 bus = bus(3);
        Recorder rt = new Recorder();
        bus.attach(1, rt);
        block(0, command(1, 1, 0, 8), 0, 0);
        block(1, command(1, 1, 0, 2), 0, 0);
        block(2, command(1, 1, 0, 18), 0, 0);
        bus.frame();
        assertEquals(Mil1553.DONE | Mil1553.MESSAGE_ERROR, at(0, 3));
        assertEquals(1 << 11 | 0x0400, at(1, 4));
        assertEquals(1 << 11 | 0x0400, at(2, 4));
        assertEquals(command(1, 1, 0, 2), at(2, 6));
        assertEquals(3, w.get(3));
    }

    @Test
    void broadcastModeCommand() throws Exception {
        Mil1553 bus = bus(1);
        Recorder one = new Recorder();
        Recorder two = new Recorder();
        bus.attach(1, one);
        bus.attach(2, two);
        block(0, command(31, 0, 0, 17), 0, 0, 0x99);
        bus.frame();
        assertEquals(List.of("synchronize 99"), one.log);
        assertEquals(List.of("synchronize 99"), two.log);
        assertEquals(Mil1553.DONE, at(0, 3));
        assertEquals(40 + 4, w.get(2));
    }

    @Test
    void illegalCommands() throws Exception {
        Mil1553 bus = bus(2);
        Recorder rt = new Recorder();
        rt.legal = false;
        rt.reply = new int[] {1};
        bus.attach(4, rt);
        block(0, command(4, 0, 1, 1), 0, 0, 7);
        block(1, command(4, 1, 1, 1), 0, 0, 0x777);
        bus.frame();
        assertEquals(Mil1553.DONE | Mil1553.MESSAGE_ERROR, at(0, 3));
        assertEquals(4 << 11 | 0x0400, at(1, 4));
        assertEquals(0x777, at(1, 6), "no data words after a message error");
        assertEquals((40 + 28 + 4) + (20 + 28 + 4), w.get(2));
    }

    @Test
    void busyTerminal() throws Exception {
        Mil1553 bus = bus(2);
        Recorder rt = new Recorder();
        rt.flags = Terminal.BUSY | 0x8000;
        bus.attach(4, rt);
        block(0, command(4, 0, 1, 1), 0, 0, 7);
        block(1, command(4, 1, 1, 1), 0, 0, 0x777);
        bus.frame();
        assertEquals(List.of(), rt.log);
        assertEquals(Mil1553.DONE | Mil1553.FLAG, at(0, 3));
        assertEquals(4 << 11 | Terminal.BUSY, at(1, 4));
        assertEquals(0x777, at(1, 6));
        assertEquals((40 + 28 + 4) + (20 + 28 + 4), w.get(2));
    }

    @Test
    void faultsByFrame() throws Exception {
        Mil1553 bus = bus(1);
        assertEquals("x=1 RT=2", bus.options(" fault = 5 , noresp , 2 , 3 x=1 FAULT=5,MERR,5  RT=2 FAULT=5,SSF,4,4"));
        Recorder rt = new Recorder();
        bus.attach(5, rt);
        block(0, command(5, 0, 1, 1), 0, 0, 3);
        List<Long> seen = new ArrayList<>();
        for (int f = 1; f <= 6; f++) {
            bus.frame();
            seen.add(at(0, 3));
        }
        long d = Mil1553.DONE;
        assertEquals(List.of(d, d | Mil1553.NO_RESPONSE, d | Mil1553.NO_RESPONSE, d | Mil1553.FLAG,
                d | Mil1553.MESSAGE_ERROR, d | Mil1553.MESSAGE_ERROR), seen);
        assertEquals(2, rt.log.size(), "received in frames 1 and 4 only");
    }

    @Test
    void flagFaults() throws Exception {
        String[] kinds = {"BUSY", "SSF", "TF"};
        int[] bits = {Terminal.BUSY, Terminal.SUBSYSTEM_FLAG, Terminal.TERMINAL_FLAG};
        for (int k = 0; k < kinds.length; k++) {
            ArrayWindow v = new ArrayWindow(H + B, 16);
            Mil1553 bus = new Mil1553(v);
            assertEquals("", bus.options("FAULT=3," + kinds[k] + ",1"));
            bus.attach(3, new Recorder());
            v.set(1, 1);
            v.set(H, command(3, 1, 2, 1));
            bus.frame();
            assertEquals(Mil1553.DONE | Mil1553.FLAG, v.get(H + 3), kinds[k]);
            assertEquals(3 << 11 | bits[k], v.get(H + 4), kinds[k]);
        }
    }

    @Test
    void skippedBlockAndSaturatedTime() throws Exception {
        Mil1553 bus = bus(1);
        Recorder rt = new Recorder();
        bus.attach(1, rt);
        block(0, command(1, 0, 1, 1), 0, Mil1553.SKIP);
        w.set(H + 3, 0x1234);
        bus.frame();
        assertEquals(0, at(0, 3));
        assertEquals(0, w.get(2));
        assertEquals(List.of(), rt.log);

        ArrayWindow big = new ArrayWindow(H + 97 * B, 16);
        Mil1553 full = new Mil1553(big);
        big.set(1, 97);
        for (int b = 0; b < 97; b++) {
            big.set(H + b * B, command(1, 0, 1, 0));
        }
        full.frame();
        assertEquals(65535, big.get(2), "97 blocks of 32 words without response take 65766 microseconds");
    }

    @Test
    void errorsOfTheProgram() throws Exception {
        Mil1553 bus = bus(5);
        assertEquals("the window of 156 words has room for 4 blocks, not 5",
                assertThrows(IllegalStateException.class, bus::frame).getMessage());
        String[][] cases = {
            {"0", Integer.toString(command(1, 0, 1, 1)), "0", "16",
                "block 1: bits 2 to 15 of the control word must be zero"},
            {"0", Integer.toString(command(31, 1, 1, 1)), "0", "0",
                "block 1: a transmit command to address 31 is not a message format (4.3.3.6)"},
            {"0", Integer.toString(command(1, 0, 0, 2)), "0", "0",
                "block 1: mode code 2 needs the T/R bit set (4.3.3.5.1.7)"},
            {"0", Integer.toString(command(31, 1, 0, 2)), "0", "0",
                "block 1: mode code 2 is not allowed in a broadcast command (table I)"},
            {"0", Integer.toString(command(1, 0, 1, 2)), Integer.toString(command(2, 1, 1, 3)), "32768",
                "block 1: the word counts of an RT to RT transfer differ"},
            {"0", Integer.toString(command(1, 1, 1, 2)), Integer.toString(command(2, 1, 1, 2)), "32768",
                "block 1: an RT to RT transfer needs a receive command and then a transmit command"},
            {"0", Integer.toString(command(1, 0, 1, 2)), Integer.toString(command(1, 1, 1, 2)), "32768",
                "block 1: the transmit command of an RT to RT transfer needs an address other than 31 and the "
                        + "receiver's"},
            {"0", Integer.toString(command(1, 0, 0, 2)), Integer.toString(command(2, 1, 1, 2)), "32768",
                "block 1: an RT to RT transfer has no mode code"},
        };
        w.set(1, 1);
        for (String[] c : cases) {
            block(0, Integer.parseInt(c[1]), Integer.parseInt(c[2]), Integer.parseInt(c[3]));
            assertEquals(c[4], assertThrows(IllegalStateException.class, bus::frame).getMessage());
        }
    }

    @Test
    void rejectedWindowsOptionsAndAddresses() throws Exception {
        assertEquals(BusException.Kind.WINDOW,
                assertThrows(BusException.class, () -> new Mil1553(new ArrayWindow(H + B, 32))).kind());
        assertEquals(BusException.Kind.WINDOW,
                assertThrows(BusException.class, () -> new Mil1553(new ArrayWindow(H + B - 1, 16))).kind());
        Mil1553 bus = new Mil1553(w);
        for (String bad : new String[] {"FAULT=31,TF,1", "FAULT=1,XX,1", "FAULT=1,TF,0", "FAULT=1,TF,3,2",
            "FAULT=1,TF", "FAULT=1,TF,2147483648"}) {
            assertEquals(BusException.Kind.OPTION,
                    assertThrows(BusException.class, () -> bus.options(bad)).kind(), bad);
        }
        assertThrows(IllegalArgumentException.class, () -> bus.attach(31, new Recorder()));
        bus.attach(0, new Recorder());
        assertThrows(IllegalArgumentException.class, () -> bus.attach(0, new Recorder()));
    }

    @Test
    void theDeviceMil1553() throws Exception {
        BusDevice device = new Mil1553Device();
        assertEquals("MIL1553", device.name());
        ArrayWindow v = new ArrayWindow(H + 2 * B, 16);
        BusDevice.Connection c = device.open("rt = 2,7 frames=2", v);
        v.set(1, 2);
        v.set(H, command(7, 0, 9, 2));
        v.set(H + 6, 0x111);
        v.set(H + 7, 0x222);
        v.set(H + B, command(7, 1, 9, 3));
        assertTrue(c.frame());
        assertEquals(0x111, v.get(H + B + 6));
        assertEquals(0x222, v.get(H + B + 7));
        assertEquals(0, v.get(H + B + 8));
        assertFalse(c.frame());
        assertFalse(c.frame());
        assertEquals(2, v.get(0), "further frames change nothing");
        for (String bad : new String[] {"RT=31", "RT=1,1", "FRAMES=x", "FRAMES=2147483648", "SPEED=2"}) {
            assertEquals(BusException.Kind.OPTION,
                    assertThrows(BusException.class, () -> device.open(bad, v)).kind(), bad);
        }
        assertEquals(BusException.Kind.WINDOW,
                assertThrows(BusException.class, () -> device.open("RT=1", new ArrayWindow(H + B, 32))).kind());
    }
}
