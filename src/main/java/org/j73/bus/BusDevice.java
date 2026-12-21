package org.j73.bus;

/**
 * A device that a J73 program reaches through the supplied compool J73BUS (docs/runtime-bus.md):
 * the program opens it with BUSOPEN, advances it one frame with each BUSFRAME, and shuts it with
 * BUSSHUT or by ending.
 *
 * <p>The device exchanges data with the program only through a window of words of the program's
 * storage, and only while one of these procedures runs. To the program the words change as the
 * output parameters of an external procedure change; it needs no other rule of the language.
 *
 * <p>Devices are found with {@link java.util.ServiceLoader}: a class that implements this interface
 * and has a public constructor without parameters is listed in
 * {@code META-INF/services/org.j73.bus.BusDevice}. A device object may be opened more than once in a
 * run, one connection after the other, so it keeps the state of a connection in the
 * {@link Connection}.
 */
public interface BusDevice {

    /**
     * The name by which BUSOPEN finds the device: letters and digits, at most 16 characters. It is
     * compared without regard to case.
     */
    String name();

    /**
     * Opens a connection. The device may check the window and write the first inputs into it.
     *
     * @param options the options that the program gave, without leading and trailing blanks; the
     *     device defines their form
     * @param window the words of storage the device may read and write while the connection is open
     * @throws BusException if the device rejects the options or the window; BUSOPEN then gives
     *     the status that the kind of the exception names
     */
    Connection open(String options, Window window) throws BusException;

    /** An open connection of a device to a program. */
    interface Connection {

        /**
         * One frame: reads the outputs of the program from the window, advances the device by one
         * frame and writes the next inputs into the window.
         *
         * @return whether the run continues; BUSFRAME gives it to the program
         */
        boolean frame();

        /** Ends the connection. It is called once, by BUSSHUT or when the program ends. */
        default void close() {}
    }
}
