package org.j73.rt;

import java.util.List;
import java.util.Locale;
import java.util.ServiceLoader;
import org.j73.bus.BusDevice;
import org.j73.bus.BusException;
import org.j73.bus.Window;

/**
 * The procedures of the supplied compool J73BUS, as docs/runtime-bus.md describes them, for one
 * run of a program: at most one open connection to a {@link BusDevice}, which reads and writes a
 * window of the program's storage.
 *
 * <p>Both back ends call these methods. Status values are the ordinals of the constants of BUSSTAT
 * ({@link #NORM} to {@link #BUSY}). Errors of the program and failures of a device are thrown as
 * {@link Io.Failure}, which the back ends report as run-time errors.
 */
public final class Bus {

    public static final int MAXDEV = 16;
    public static final int MAXOPT = 80;

    /** The constants of the status type BUSSTAT, in the order of their declaration. */
    public static final int NORM = 0;
    public static final int NODEV = 1;
    public static final int OPTION = 2;
    public static final int WINDOW = 3;
    public static final int BUSY = 4;
    /** The names of the constants of BUSSTAT, by ordinal. */
    public static final List<String> STATUS_NAMES = List.of("NORM", "NODEV", "OPTION", "WINDOW", "BUSY");

    private BusDevice.Connection connection;
    private String device;

    /**
     * BUSOPEN: opens the device of the given name with a window of {@code words} words from the
     * word that {@code base}, a value of LOC, designates.
     *
     * @return the ordinal of the status
     */
    public int open(String name, String options, long base, long words, Memory mem, int locsInWord) {
        if (connection != null) {
            return BUSY;
        }
        BusDevice d = find(name.strip());
        if (d == null) {
            return NODEV;
        }
        if (base <= 0 || base % locsInWord != 0 || words < 1) {
            return WINDOW;
        }
        long first = base / locsInWord;
        if (!mem.addressable(first) || !mem.addressable(first + words - 1)) {
            return WINDOW;
        }
        BusDevice.Connection c;
        try {
            c = d.open(options.strip(), new StorageWindow(mem, first, words));
        } catch (BusException e) {
            return e.kind() == BusException.Kind.OPTION ? OPTION : WINDOW;
        } catch (RuntimeException e) {
            throw failure("BUSOPEN", d.name(), e);
        }
        if (c == null) {
            throw new Io.Failure("BUSOPEN: the device " + d.name() + " gave no connection");
        }
        connection = c;
        device = d.name();
        return NORM;
    }

    /** BUSFRAME: one frame of the open device; whether the run continues. */
    public boolean frame() {
        if (connection == null) {
            throw new Io.Failure("BUSFRAME: no device is open");
        }
        try {
            return connection.frame();
        } catch (RuntimeException e) {
            throw failure("BUSFRAME", device, e);
        }
    }

    /** BUSSHUT: closes the open device; with none open it does nothing. */
    public void shut() {
        if (connection == null) {
            return;
        }
        BusDevice.Connection c = connection;
        connection = null;
        try {
            c.close();
        } catch (RuntimeException e) {
            throw failure("BUSSHUT", device, e);
        }
    }

    /** Closes the open device at the end of the program; a failure of the device is then ignored. */
    public void finish() {
        try {
            shut();
        } catch (Io.Failure e) {
            // the program has ended; its outcome stands
        }
    }

    private static Io.Failure failure(String procedure, String device, RuntimeException e) {
        String detail = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        return new Io.Failure(procedure + ": the device " + device + " failed: " + detail);
    }

    private static BusDevice find(String name) {
        String wanted = name.toUpperCase(Locale.ROOT);
        for (BusDevice d : ServiceLoader.load(BusDevice.class)) {
            if (d.name().toUpperCase(Locale.ROOT).equals(wanted)) {
                return d;
            }
        }
        return null;
    }

    /** The words {@code first} to {@code first + words - 1} of a memory. */
    private record StorageWindow(Memory mem, long first, long words) implements Window {

        @Override
        public int bitsInWord() {
            return mem.bitsInWord();
        }

        private long bit(long i) {
            if (i < 0 || i >= words) {
                throw new IndexOutOfBoundsException("word " + i + " is outside the window of " + words + " words");
            }
            return (first + i) * mem.bitsInWord();
        }

        @Override
        public long get(long i) {
            return mem.get(bit(i), mem.bitsInWord());
        }

        @Override
        public long getSigned(long i) {
            return mem.getSigned(bit(i), mem.bitsInWord());
        }

        @Override
        public void set(long i, long value) {
            mem.set(bit(i), value, mem.bitsInWord());
        }
    }
}
