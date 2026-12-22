package org.j73.bus;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.j73.bus.mil1553.Mil1553;
import org.j73.bus.mil1553.Terminal;

/** Devices for the tests of J73BUS, registered in the service file of the test resources. */
public final class TestDevices {

    private TestDevices() {}

    /**
     * {@code SENSOR}: a window of at least 4 words. Opening writes word 0 = -3, word 1 = 384 (1.5 as
     * {@code A 7,8}) and word 2 = 0xA5C3; each frame writes twice the signed word 3 into word 0.
     * Closing counts in {@link #CLOSED}.
     */
    public static final class Sensor implements BusDevice {

        public static final AtomicInteger CLOSED = new AtomicInteger();

        @Override
        public String name() {
            return "SENSOR";
        }

        @Override
        public Connection open(String options, Window window) throws BusException {
            if (window.words() < 4) {
                throw new BusException(BusException.Kind.WINDOW, "SENSOR needs 4 words");
            }
            window.set(0, -3);
            window.set(1, 384);
            window.set(2, 0xA5C3);
            return new Connection() {
                @Override
                public boolean frame() {
                    window.set(0, 2 * window.getSigned(3));
                    return true;
                }

                @Override
                public void close() {
                    CLOSED.incrementAndGet();
                }
            };
        }
    }

    /**
     * {@code BROKEN}: with the option {@code OPEN} it fails while opening; otherwise each frame
     * fails, and with the option {@code OUTSIDE} by writing beyond the window.
     */
    public static final class Broken implements BusDevice {

        @Override
        public String name() {
            return "BROKEN";
        }

        @Override
        public Connection open(String options, Window window) {
            if (options.equals("OPEN")) {
                throw new IllegalStateException("no hardware");
            }
            boolean outside = options.equals("OUTSIDE");
            return () -> {
                if (outside) {
                    window.set(window.words(), 0);
                }
                throw new IllegalStateException("sensor lost");
            };
        }
    }

    /**
     * {@code TANK}: a tank on a {@link Mil1553} bus, for the construct case Tank_controller. The
     * terminal at address 1 transmits the level on subaddress 1 as one word {@code A 3,12} (meters,
     * {@code floor(h * 4096 + 0.5)}); the terminal at address 2 receives the valve opening on
     * subaddress 1 as one word {@code A 0,15} ({@code u = w / 32768}, 0 to 32767). Other commands
     * are illegal. After each frame the level advances by one explicit Euler step of one second,
     * {@code h = h + DT * (QMAX * u - K * Math.sqrt(h)) / AREA}, and is then limited to 0 to
     * {@code HMAX}; scripts/tank_model.py computes the same operations in the same order. Options:
     * {@code FRAMES=n} (300 by default) and the faults of {@link Mil1553#options(String)}.
     */
    public static final class Tank implements BusDevice {

        public static final double AREA = 1.0;
        public static final double QMAX = 0.05;
        public static final double K = 0.02;
        public static final double HMAX = 4.0;
        public static final double DT = 1.0;
        public static final double H0 = 0.5;

        private static final Pattern FRAMES = Pattern.compile("FRAMES=(\\d{1,10})");

        @Override
        public String name() {
            return "TANK";
        }

        @Override
        public Connection open(String options, Window window) throws BusException {
            Mil1553 bus = new Mil1553(window);
            long frames = 300;
            String rest = bus.options(options);
            for (String option : rest.isEmpty() ? new String[0] : rest.split(" ")) {
                Matcher f = FRAMES.matcher(option.toUpperCase(Locale.ROOT));
                if (!f.matches() || Long.parseLong(f.group(1)) > Integer.MAX_VALUE) {
                    throw new BusException(BusException.Kind.OPTION,
                            "TANK takes the options FRAMES=n and FAULT=..., not " + option);
                }
                frames = Long.parseLong(f.group(1));
            }
            double[] level = {H0};
            double[] valve = {0.0};
            bus.attach(1, new Terminal() {
                @Override
                public boolean receive(int sa, int[] words, boolean broadcast) {
                    return false;
                }

                @Override
                public boolean transmit(int sa, int[] words) {
                    if (sa != 1 || words.length != 1) {
                        return false;
                    }
                    words[0] = (int) Math.floor(level[0] * 4096 + 0.5);
                    return true;
                }
            });
            bus.attach(2, new Terminal() {
                @Override
                public boolean receive(int sa, int[] words, boolean broadcast) {
                    if (sa != 1 || words.length != 1 || words[0] > 32767) {
                        return false;
                    }
                    valve[0] = words[0] / 32768.0;
                    return true;
                }

                @Override
                public boolean transmit(int sa, int[] words) {
                    return false;
                }
            });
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
                    double h = level[0];
                    h = h + DT * (QMAX * valve[0] - K * Math.sqrt(h)) / AREA;
                    if (h < 0.0) {
                        h = 0.0;
                    }
                    if (h > HMAX) {
                        h = HMAX;
                    }
                    level[0] = h;
                    return frame < last;
                }
            };
        }
    }
}
