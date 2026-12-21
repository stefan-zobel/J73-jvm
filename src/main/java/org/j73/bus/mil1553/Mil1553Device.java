package org.j73.bus.mil1553;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.j73.bus.BusDevice;
import org.j73.bus.BusException;
import org.j73.bus.Window;

/**
 * The supplied device {@code MIL1553} (docs/bus-mil1553.md): a {@link Mil1553} bus whose terminals
 * return on each subaddress the data words they last received there.
 *
 * <p>Options, separated by blanks: {@code RT=a,b,...} the addresses of the terminals (0 to 30;
 * none by default), {@code FRAMES=n} the number of frames (0 to 2147483647; 10 by default), and the
 * faults of {@link Mil1553#options(String)}.
 */
public final class Mil1553Device implements BusDevice {

    private static final Pattern TERMINALS = Pattern.compile("RT=(\\d{1,2}(?:,\\d{1,2})*)");
    private static final Pattern FRAMES = Pattern.compile("FRAMES=(\\d{1,10})");

    @Override
    public String name() {
        return "MIL1553";
    }

    @Override
    public Connection open(String options, Window window) throws BusException {
        Mil1553 bus = new Mil1553(window);
        long frames = 10;
        boolean[] present = new boolean[31];
        String rest = bus.options(options);
        for (String option : rest.isEmpty() ? new String[0] : rest.split(" ")) {
            String upper = option.toUpperCase(Locale.ROOT);
            Matcher t = TERMINALS.matcher(upper);
            Matcher f = FRAMES.matcher(upper);
            if (t.matches()) {
                for (String a : t.group(1).split(",")) {
                    int address = Integer.parseInt(a);
                    if (address > 30 || present[address]) {
                        throw rejected(option);
                    }
                    present[address] = true;
                }
            } else if (f.matches() && Long.parseLong(f.group(1)) <= Integer.MAX_VALUE) {
                frames = Long.parseLong(f.group(1));
            } else {
                throw rejected(option);
            }
        }
        for (int a = 0; a < present.length; a++) {
            if (present[a]) {
                bus.attach(a, new WrapAround());
            }
        }
        long last = frames;
        return new Connection() {
            private long frame;

            @Override
            public boolean frame() {
                if (frame >= last) {
                    return false;
                }
                frame++;
                bus.frame();
                return frame < last;
            }
        };
    }

    private static BusException rejected(String option) {
        return new BusException(BusException.Kind.OPTION, "MIL1553 takes the options RT=a,b,... with distinct "
                + "addresses 0 to 30, FRAMES=n and FAULT=..., not " + option);
    }

    /** A terminal that returns on each subaddress the words it last received there. */
    private static final class WrapAround implements Terminal {
        private final int[][] words = new int[31][32];

        @Override
        public boolean receive(int subaddress, int[] data, boolean broadcast) {
            System.arraycopy(data, 0, words[subaddress], 0, data.length);
            return true;
        }

        @Override
        public boolean transmit(int subaddress, int[] data) {
            System.arraycopy(words[subaddress], 0, data, 0, data.length);
            return true;
        }
    }
}
