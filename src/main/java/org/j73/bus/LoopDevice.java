package org.j73.bus;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The supplied device {@code LOOP} (docs/runtime-bus.md): it returns the outputs of the program,
 * each increased by one, as its inputs, and counts the frames.
 *
 * <p>With a window of w words and h = (w - 1) / 2: word 0 is the number of the frame, written by
 * the device; words 1 to h are the outputs of the program; words h + 1 to 2h are its inputs. Frame
 * k (counted from 1) writes k into word 0 and output i plus one into input i, modulo the word size,
 * and continues the run while k is less than the number of frames. Further frames change nothing.
 *
 * <p>Options: empty, or {@code FRAMES=n} with n from 0 to 2147483647; the default is 10.
 */
public final class LoopDevice implements BusDevice {

    private static final Pattern FRAMES = Pattern.compile("FRAMES\\s*=\\s*(\\d{1,10})");

    @Override
    public String name() {
        return "LOOP";
    }

    @Override
    public Connection open(String options, Window window) throws BusException {
        long frames = 10;
        if (!options.isEmpty()) {
            Matcher x = FRAMES.matcher(options.toUpperCase(Locale.ROOT));
            if (!x.matches() || Long.parseLong(x.group(1)) > Integer.MAX_VALUE) {
                throw new BusException(BusException.Kind.OPTION, "LOOP takes the option FRAMES=n, not " + options);
            }
            frames = Long.parseLong(x.group(1));
        }
        long last = frames;
        long half = (window.words() - 1) / 2;
        window.set(0, 0);
        return new Connection() {
            private long frame;

            @Override
            public boolean frame() {
                if (frame >= last) {
                    return false;
                }
                frame++;
                window.set(0, frame);
                for (long i = 1; i <= half; i++) {
                    window.set(half + i, window.get(i) + 1);
                }
                return frame < last;
            }
        };
    }
}
