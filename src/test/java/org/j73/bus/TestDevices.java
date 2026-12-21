package org.j73.bus;

import java.util.concurrent.atomic.AtomicInteger;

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
}
