package org.j73.bus.mil1553;

/**
 * A simulated remote terminal on the bus of {@link Mil1553}, with the subsystem behind it
 * (docs/bus-mil1553.md).
 *
 * <p>Words are 16-bit values from 0 to 65535. The bus calls a terminal only while it runs a frame,
 * and never for a subaddress of 0 or 31 (they denote mode codes, MIL-STD-1553B 4.3.3.5.1.4).
 */
public interface Terminal {

    /** The service request bit of the status word (MIL-STD-1553B 4.3.3.5.3.5). */
    int SERVICE_REQUEST = 0x0100;

    /** The busy bit of the status word (4.3.3.5.3.8). */
    int BUSY = 0x0008;

    /** The subsystem flag bit of the status word (4.3.3.5.3.9). */
    int SUBSYSTEM_FLAG = 0x0004;

    /** The terminal flag bit of the status word (4.3.3.5.3.11). */
    int TERMINAL_FLAG = 0x0001;

    /**
     * Receives the data words of a receive command.
     *
     * @param subaddress the subaddress, 1 to 30
     * @param words the data words, 1 to 32 of them; the array belongs to the caller
     * @param broadcast whether the command was a broadcast command (address 31)
     * @return false if the terminal does not implement this subaddress or word count: the command
     *     is then illegal (4.4.3.4), and the terminal sets the message error bit
     */
    boolean receive(int subaddress, int[] words, boolean broadcast);

    /**
     * Supplies the data words of a transmit command.
     *
     * @param subaddress the subaddress, 1 to 30
     * @param words the array to fill, 1 to 32 words; values outside 16 bits are masked
     * @return false if the command is illegal (4.4.3.4): the terminal then sends its status word
     *     with the message error bit and no data words
     */
    boolean transmit(int subaddress, int[] words);

    /**
     * The present conditions of the terminal: any of {@link #SERVICE_REQUEST}, {@link #BUSY},
     * {@link #SUBSYSTEM_FLAG} and {@link #TERMINAL_FLAG}. Other bits are ignored. A busy terminal
     * moves no data to or from the subsystem.
     */
    default int flags() {
        return 0;
    }

    /** The mode command synchronize without a data word (4.3.3.5.1.7.2). */
    default void synchronize() {}

    /**
     * The mode command synchronize with a data word (4.3.3.5.1.7.12).
     *
     * @param data the data word
     */
    default void synchronize(int data) {}

    /** The data word of the mode command transmit built-in-test word (4.3.3.5.1.7.14). */
    default int bitWord() {
        return 0;
    }
}
