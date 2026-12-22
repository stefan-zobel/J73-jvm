package guide;

import org.j73.bus.BusDevice;
import org.j73.bus.BusException;
import org.j73.bus.Window;
import org.j73.bus.mil1553.Mil1553;
import org.j73.bus.mil1553.Terminal;

/**
 * TANK: a water tank on a MIL-STD-1553B bus. Each frame is one second.
 * The terminal at address 1 measures the level and transmits it on
 * subaddress 1 as one word A 3,12 (meters). The terminal at address 2
 * receives the opening of the inlet valve on subaddress 1 as one word
 * A 0,15 (0 closed, 1 open).
 */
public final class Tank implements BusDevice {

    static final double INFLOW = 0.1;    // cubic meters per second, valve open
    static final double OUTFLOW = 0.05;  // cubic meters per second at 1 m
    static final double AREA = 1.0;      // square meters

    @Override
    public String name() {
        return "TANK";
    }

    @Override
    public Connection open(String options, Window window) throws BusException {
        Mil1553 bus = new Mil1553(window);
        if (!bus.options(options).isEmpty()) {
            throw new BusException(BusException.Kind.OPTION, "TANK takes only faults");
        }
        double[] level = {0.5};
        double[] valve = {0.0};
        bus.attach(1, new Terminal() {           // the level sensor
            @Override
            public boolean receive(int sa, int[] words, boolean broadcast) {
                return false;
            }

            @Override
            public boolean transmit(int sa, int[] words) {
                if (sa != 1 || words.length != 1) {
                    return false;
                }
                words[0] = (int) Math.round(level[0] * 4096);
                return true;
            }
        });
        bus.attach(2, new Terminal() {           // the inlet valve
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
        return () -> {
            bus.frame();
            double flow = INFLOW * valve[0] - OUTFLOW * Math.sqrt(level[0]);
            level[0] = Math.max(0.0, level[0] + flow / AREA);
            return true;
        };
    }
}
