package org.j73.bus.mil1553;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.j73.bus.BusException;
import org.j73.bus.Window;

/**
 * A simulated MIL-STD-1553B data bus whose bus controller is the J73 program
 * (docs/bus-mil1553.md).
 *
 * <p>The window holds a header of {@value #HEADER_WORDS} words and message blocks of
 * {@value #BLOCK_WORDS} words. The program writes the command words of the blocks; each
 * {@link #frame()} sends the messages in the order of the blocks to the attached
 * {@link Terminal}s and writes the status words, the data words that the terminals transmit, the
 * status of each block and the bus time of the frame back into the window.
 *
 * <p>A device builds a bus on its window, attaches its terminals and calls {@link #frame()} from
 * {@link org.j73.bus.BusDevice.Connection#frame()}. Errors of the program in the message list are
 * thrown as {@link IllegalStateException}; BUSFRAME reports them as a failure of the device.
 */
public final class Mil1553 {

    /** Words of the header. */
    public static final int HEADER_WORDS = 4;

    /** Words of a message block. */
    public static final int BLOCK_WORDS = 38;

    /** Bit 0 of the block status: the message was sent. */
    public static final int DONE = 0x8000;

    /** Bit 1: no status word from the terminal of command word 1. */
    public static final int NO_RESPONSE = 0x4000;

    /** Bit 2: the message error bit in status word 1. */
    public static final int MESSAGE_ERROR = 0x2000;

    /** Bit 3: service request, busy, subsystem flag or terminal flag in status word 1. */
    public static final int FLAG = 0x1000;

    /** Bit 4: no status word from the terminal of command word 2 (RT to RT). */
    public static final int NO_RESPONSE_2 = 0x0800;

    /** Bit 5: the message error bit in status word 2. */
    public static final int MESSAGE_ERROR_2 = 0x0400;

    /** Bit 6: a flag of {@link #FLAG} in status word 2. */
    public static final int FLAG_2 = 0x0200;

    /** Bit 0 of the control word: an RT to RT transfer. */
    public static final int RT_TO_RT = 0x8000;

    /** Bit 1 of the control word: the block is skipped. */
    public static final int SKIP = 0x4000;

    /** Microseconds of a word at 1 Mbit/s (MIL-STD-1553B 4.3.3.3, 4.3.3.4). */
    public static final int WORD_TIME = 20;

    /** Microseconds before a status word; the response time is 4 to 12 (4.3.3.8). */
    public static final int RESPONSE_TIME = 8;

    /** Microseconds the bus controller waits for a missing status word (4.3.3.9). */
    public static final int TIMEOUT = 14;

    /** Microseconds of the gap after each message (4.3.3.7). */
    public static final int GAP = 4;

    private static final int FRAME_WORD = 0;
    private static final int COUNT_WORD = 1;
    private static final int TIME_WORD = 2;
    private static final int ERRORS_WORD = 3;

    private static final int COMMAND_1 = 0;
    private static final int COMMAND_2 = 1;
    private static final int CONTROL = 2;
    private static final int BLOCK_STATUS = 3;
    private static final int STATUS_1 = 4;
    private static final int STATUS_2 = 5;
    private static final int DATA = 6;

    private static final int ME = 0x0400;
    private static final int BROADCAST_RECEIVED = 0x0010;
    private static final int FLAGS = Terminal.SERVICE_REQUEST | Terminal.BUSY | Terminal.SUBSYSTEM_FLAG
            | Terminal.TERMINAL_FLAG;
    private static final int ERRORS = NO_RESPONSE | MESSAGE_ERROR | FLAG | NO_RESPONSE_2 | MESSAGE_ERROR_2 | FLAG_2;

    private static final int BROADCAST = 31;
    private static final int SYNCHRONIZE = 1;
    private static final int TRANSMIT_STATUS = 2;
    private static final int SYNCHRONIZE_DATA = 17;
    private static final int TRANSMIT_LAST_COMMAND = 18;
    private static final int TRANSMIT_BIT = 19;
    /** Mode codes that table I of MIL-STD-1553B does not allow in a broadcast command. */
    private static final List<Integer> NOT_BROADCAST = List.of(0, 2, 16, 18, 19);

    private static final Pattern FAULT = Pattern.compile(
            "FAULT=(\\d{1,2}),(NORESP|MERR|BUSY|SSF|TF),(\\d{1,10})(?:,(\\d{1,10}))?");

    private enum Fault {
        NORESP, MERR, BUSY, SSF, TF
    }

    private record Injection(int address, Fault fault, long first, long last) {}

    /** An attached terminal and what it keeps between messages. */
    private static final class Station {
        final Terminal terminal;
        int status;
        int lastCommand;

        Station(Terminal terminal, int address) {
            this.terminal = terminal;
            this.status = address << 11;
        }
    }

    private final Window window;
    private final Station[] stations = new Station[31];
    private final List<Injection> injections = new ArrayList<>();
    private long frame;
    private long time;

    /**
     * A bus on a window, with no terminals attached. Writes 0 into the frame number, the bus time
     * and the number of blocks with errors.
     *
     * @throws BusException of kind WINDOW if the words of the window do not have 16 bits or the
     *     window is smaller than the header and one block
     */
    public Mil1553(Window window) throws BusException {
        if (window.bitsInWord() != 16) {
            throw new BusException(BusException.Kind.WINDOW,
                    "the bus needs words of 16 bits, not " + window.bitsInWord());
        }
        if (window.words() < HEADER_WORDS + BLOCK_WORDS) {
            throw new BusException(BusException.Kind.WINDOW,
                    "the bus needs at least " + (HEADER_WORDS + BLOCK_WORDS) + " words, not " + window.words());
        }
        this.window = window;
        window.set(FRAME_WORD, 0);
        window.set(TIME_WORD, 0);
        window.set(ERRORS_WORD, 0);
    }

    /**
     * Attaches a terminal.
     *
     * @param address the address of the terminal, 0 to 30
     * @throws IllegalArgumentException if the address is outside 0 to 30 or has a terminal
     */
    public void attach(int address, Terminal terminal) {
        if (address < 0 || address > 30) {
            throw new IllegalArgumentException("a terminal address is 0 to 30, not " + address);
        }
        if (stations[address] != null) {
            throw new IllegalArgumentException("the address " + address + " has a terminal");
        }
        stations[address] = new Station(Objects.requireNonNull(terminal), address);
    }

    /**
     * Takes the options of the bus out of the options of a device: each {@code FAULT=rt,kind,first}
     * or {@code FAULT=rt,kind,first,last}. Options are separated by blanks; blanks around
     * {@code =} and {@code ,} are allowed, and the case of the letters does not matter.
     *
     * @return the other options, separated by single blanks
     * @throws BusException of kind OPTION if an option {@code FAULT} is malformed
     */
    public String options(String options) throws BusException {
        String text = options.trim().replaceAll("\\s*([=,])\\s*", "$1");
        StringBuilder rest = new StringBuilder();
        for (String option : text.split("\\s+")) {
            if (option.isEmpty()) {
                continue;
            }
            String upper = option.toUpperCase(Locale.ROOT);
            if (!upper.startsWith("FAULT=")) {
                rest.append(rest.isEmpty() ? "" : " ").append(option);
                continue;
            }
            Matcher x = FAULT.matcher(upper);
            if (!x.matches()) {
                throw badFault(option);
            }
            int address = Integer.parseInt(x.group(1));
            long first = Long.parseLong(x.group(3));
            long last = x.group(4) == null ? Long.MAX_VALUE : Long.parseLong(x.group(4));
            if (address > 30 || first < 1 || first > Integer.MAX_VALUE
                    || (x.group(4) != null && (last < first || last > Integer.MAX_VALUE))) {
                throw badFault(option);
            }
            injections.add(new Injection(address, Fault.valueOf(x.group(2)), first, last));
        }
        return rest.toString();
    }

    private static BusException badFault(String option) {
        return new BusException(BusException.Kind.OPTION, "a fault is FAULT=rt,kind,first[,last] with rt 0 to 30, "
                + "kind NORESP, MERR, BUSY, SSF or TF, and frames from 1 to 2147483647, not " + option);
    }

    /**
     * One frame: sends the messages of the blocks in their order and writes the frame number, the
     * bus time and the number of blocks with errors into the header.
     *
     * @throws IllegalStateException if the number of blocks exceeds the window, or a block is not
     *     a message that MIL-STD-1553B allows
     */
    public void frame() {
        frame++;
        time = 0;
        long blocks = window.get(COUNT_WORD);
        long room = (window.words() - HEADER_WORDS) / BLOCK_WORDS;
        if (blocks > room) {
            throw new IllegalStateException(
                    "the window of " + window.words() + " words has room for " + room
                            + (room == 1 ? " block" : " blocks") + ", not " + blocks);
        }
        int errors = 0;
        for (int b = 0; b < blocks; b++) {
            if ((block(b, HEADER_WORDS + (long) b * BLOCK_WORDS) & ERRORS) != 0) {
                errors++;
            }
        }
        window.set(FRAME_WORD, frame);
        window.set(TIME_WORD, Math.min(time, 65535));
        window.set(ERRORS_WORD, errors);
    }

    /** Sends the message of block {@code b} at index {@code base}; returns its block status. */
    private int block(int b, long base) {
        int control = word(base + CONTROL);
        if ((control & ~(RT_TO_RT | SKIP)) != 0) {
            throw error(b, "bits 2 to 15 of the control word must be zero");
        }
        if ((control & SKIP) != 0) {
            window.set(base + BLOCK_STATUS, 0);
            return 0;
        }
        int command = word(base + COMMAND_1);
        Result r;
        if ((control & RT_TO_RT) != 0) {
            r = rtToRt(b, base, command, word(base + COMMAND_2));
        } else if (isMode(subaddress(command))) {
            r = mode(b, base, command);
        } else {
            r = transfer(b, base, command);
        }
        time += GAP;
        window.set(base + BLOCK_STATUS, r.blockStatus);
        window.set(base + STATUS_1, r.status1);
        window.set(base + STATUS_2, r.status2);
        return r.blockStatus;
    }

    /** What a message gives the block. */
    private static final class Result {
        int blockStatus = DONE;
        int status1;
        int status2;

        /** Records the response of the terminal of command word 1 or 2 ({@code status} -1: none). */
        void response(int which, int status) {
            if (status < 0) {
                blockStatus |= which == 1 ? NO_RESPONSE : NO_RESPONSE_2;
                return;
            }
            if (which == 1) {
                status1 = status;
            } else {
                status2 = status;
            }
            if ((status & ME) != 0) {
                blockStatus |= which == 1 ? MESSAGE_ERROR : MESSAGE_ERROR_2;
            }
            if ((status & FLAGS) != 0) {
                blockStatus |= which == 1 ? FLAG : FLAG_2;
            }
        }
    }

    /** Bus controller to RT, RT to bus controller, and broadcast receive (4.3.3.6.1, .2, .7.1). */
    private Result transfer(int b, long base, int command) {
        Result r = new Result();
        int address = address(command);
        int sa = subaddress(command);
        int n = count(command);
        if (!isTransmit(command)) {
            int[] data = read(base, n);
            time += (long) (1 + n) * WORD_TIME;
            if (address == BROADCAST) {
                broadcast(command, sa, data, -1);
            } else {
                r.response(1, respond(receive(address, command, sa, data, false)));
            }
            return r;
        }
        if (address == BROADCAST) {
            throw error(b, "a transmit command to address 31 is not a message format (4.3.3.6)");
        }
        time += WORD_TIME;
        int[] data = new int[n];
        int status = transmit(address, command, sa, data);
        r.response(1, respond(status));
        if (sends(status)) {
            write(base, data);
            time += (long) n * WORD_TIME;
        }
        return r;
    }

    /** RT to RT, also with a broadcast receive command (4.3.3.6.3, 4.3.3.6.7.2). */
    private Result rtToRt(int b, long base, int receive, int transmit) {
        if (isTransmit(receive) || !isTransmit(transmit)) {
            throw error(b, "an RT to RT transfer needs a receive command and then a transmit command");
        }
        if (isMode(subaddress(receive)) || isMode(subaddress(transmit))) {
            throw error(b, "an RT to RT transfer has no mode code");
        }
        int receiver = address(receive);
        int sender = address(transmit);
        if (sender == BROADCAST || sender == receiver) {
            throw error(b, "the transmit command of an RT to RT transfer needs an address other than 31 "
                    + "and the receiver's");
        }
        if ((receive & 31) != (transmit & 31)) {
            throw error(b, "the word counts of an RT to RT transfer differ");
        }
        Result r = new Result();
        int n = count(receive);
        time += 2L * WORD_TIME;
        int[] data = new int[n];
        int status = transmit(sender, transmit, subaddress(transmit), data);
        r.response(2, respond(status));
        if (!sends(status)) {
            return r;
        }
        write(base, data);
        time += (long) n * WORD_TIME;
        if (receiver == BROADCAST) {
            broadcast(receive, subaddress(receive), data, sender);
        } else {
            r.response(1, respond(receive(receiver, receive, subaddress(receive), data, false)));
        }
        return r;
    }

    /** A mode command (4.3.3.5.1.7, 4.3.3.6.4 to 4.3.3.6.6, 4.3.3.6.7.3, 4.3.3.6.7.4). */
    private Result mode(int b, long base, int command) {
        int address = address(command);
        int code = command & 31;
        boolean transmit = isTransmit(command);
        boolean withData = code >= 16;
        if (!withData && !transmit) {
            throw error(b, "mode code " + code + " needs the T/R bit set (4.3.3.5.1.7)");
        }
        Result r = new Result();
        time += WORD_TIME;
        int in = 0;
        if (withData && !transmit) {
            in = word(base + DATA);
            time += WORD_TIME;
        }
        if (address == BROADCAST) {
            if (NOT_BROADCAST.contains(code) || (withData && transmit)) {
                throw error(b, "mode code " + code + " is not allowed in a broadcast command (table I)");
            }
            for (int a = 0; a < stations.length; a++) {
                modeAt(a, command, code, in, true, null);
            }
            return r;
        }
        int[] out = new int[2];
        int status = modeAt(address, command, code, in, false, out);
        r.response(1, respond(status));
        if (withData && transmit && out[1] != 0) {
            window.set(base + DATA, out[0]);
            time += WORD_TIME;
        }
        return r;
    }

    /**
     * A mode command at one terminal; returns its status word or -1. For a mode code with a data
     * word to transmit, {@code out[0]} receives the data word and {@code out[1]} is 1 if the terminal
     * sends it.
     */
    private int modeAt(int address, int command, int code, int in, boolean broadcast, int[] out) {
        Station st = present(address);
        if (st == null) {
            return -1;
        }
        int flags = flags(st, address);
        if (code == TRANSMIT_STATUS || code == TRANSMIT_LAST_COMMAND) {
            // neither alters the status word (4.3.3.5.1.7.3, 4.3.3.5.1.7.13, 4.3.3.5.4)
            if (faulty(address, Fault.MERR)) {
                return st.status | flags | ME;
            }
            if (code == TRANSMIT_STATUS) {
                st.lastCommand = command;
            } else {
                // the status word keeps a message error of the previous command; the data word is sent
                out[0] = st.lastCommand;
                out[1] = (flags & Terminal.BUSY) == 0 ? 1 : 0;
            }
            return st.status | flags;
        }
        st.lastCommand = command;
        boolean legal = !faulty(address, Fault.MERR);
        if (legal) {
            switch (code) {
                case SYNCHRONIZE -> st.terminal.synchronize();
                case SYNCHRONIZE_DATA -> st.terminal.synchronize(in);
                case TRANSMIT_BIT -> out[0] = st.terminal.bitWord() & 0xFFFF;
                default -> legal = false;
            }
        }
        st.status = status(address, legal, broadcast, flags);
        if (out != null) {
            out[1] = sends(st.status) ? 1 : 0;
        }
        return st.status;
    }

    /** A receive command at one terminal; returns its status word or -1. */
    private int receive(int address, int command, int sa, int[] data, boolean broadcast) {
        Station st = present(address);
        if (st == null) {
            return -1;
        }
        st.lastCommand = command;
        int flags = flags(st, address);
        boolean legal;
        if (faulty(address, Fault.MERR)) {
            legal = false;
        } else if ((flags & Terminal.BUSY) != 0) {
            legal = true;
        } else {
            legal = st.terminal.receive(sa, data.clone(), broadcast);
        }
        st.status = status(address, legal, broadcast, flags);
        return st.status;
    }

    /** A transmit command at one terminal; fills {@code data} and returns its status word or -1. */
    private int transmit(int address, int command, int sa, int[] data) {
        Station st = present(address);
        if (st == null) {
            return -1;
        }
        st.lastCommand = command;
        int flags = flags(st, address);
        boolean legal = !faulty(address, Fault.MERR);
        if (legal && (flags & Terminal.BUSY) == 0) {
            int[] words = new int[data.length];
            legal = st.terminal.transmit(sa, words);
            for (int i = 0; i < data.length; i++) {
                data[i] = words[i] & 0xFFFF;
            }
        }
        st.status = status(address, legal, false, flags);
        return st.status;
    }

    /** A broadcast receive command at every terminal but {@code sender}. */
    private void broadcast(int command, int sa, int[] data, int sender) {
        for (int a = 0; a < stations.length; a++) {
            if (a != sender) {
                receive(a, command, sa, data, true);
            }
        }
    }

    /** Adds the time of a status word, or of its absence, and passes the status on. */
    private int respond(int status) {
        time += status < 0 ? TIMEOUT : RESPONSE_TIME + WORD_TIME;
        return status;
    }

    /** Whether a terminal with this status word sends its data words (4.4.3.4, 4.3.3.5.3.8). */
    private static boolean sends(int status) {
        return status >= 0 && (status & (ME | Terminal.BUSY)) == 0;
    }

    private Station present(int address) {
        Station st = stations[address];
        return st == null || faulty(address, Fault.NORESP) ? null : st;
    }

    private int flags(Station st, int address) {
        int flags = st.terminal.flags() & FLAGS;
        if (faulty(address, Fault.BUSY)) {
            flags |= Terminal.BUSY;
        }
        if (faulty(address, Fault.SSF)) {
            flags |= Terminal.SUBSYSTEM_FLAG;
        }
        if (faulty(address, Fault.TF)) {
            flags |= Terminal.TERMINAL_FLAG;
        }
        return flags;
    }

    private static int status(int address, boolean legal, boolean broadcast, int flags) {
        return address << 11 | (legal ? 0 : ME) | (broadcast ? BROADCAST_RECEIVED : 0) | flags;
    }

    private boolean faulty(int address, Fault fault) {
        for (Injection i : injections) {
            if (i.address == address && i.fault == fault && i.first <= frame && frame <= i.last) {
                return true;
            }
        }
        return false;
    }

    private int[] read(long base, int n) {
        int[] data = new int[n];
        for (int i = 0; i < n; i++) {
            data[i] = word(base + DATA + i);
        }
        return data;
    }

    private void write(long base, int[] data) {
        for (int i = 0; i < data.length; i++) {
            window.set(base + DATA + i, data[i]);
        }
    }

    private int word(long i) {
        return (int) window.get(i);
    }

    private static IllegalStateException error(int b, String message) {
        return new IllegalStateException("block " + (b + 1) + ": " + message);
    }

    static int address(int command) {
        return command >>> 11;
    }

    static boolean isTransmit(int command) {
        return (command >>> 10 & 1) != 0;
    }

    static int subaddress(int command) {
        return command >>> 5 & 31;
    }

    static boolean isMode(int subaddress) {
        return subaddress == 0 || subaddress == 31;
    }

    /** The number of data words; a count of 0 means 32 (4.3.3.5.1.5). */
    static int count(int command) {
        int n = command & 31;
        return n == 0 ? 32 : n;
    }
}
