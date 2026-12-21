package org.j73.bus;

/**
 * The words of a program's storage that a {@link BusDevice} may read and write: {@link #words()}
 * words from the word that the program gave to BUSOPEN. Index 0 is that word. A word has
 * {@link #bitsInWord()} bits, BITSINWORD of the profile; its bit 0 is the most significant bit, as
 * in the positions of specified tables (MIL-STD-1589C 2.1.2.4).
 *
 * <p>An index outside the window throws {@link IndexOutOfBoundsException}; the run then ends with a
 * run-time error.
 */
public interface Window {

    /** BITSINWORD: the number of bits of a word. */
    int bitsInWord();

    /** The number of words of the window. */
    long words();

    /** The word at index {@code i} as an unsigned number. */
    long get(long i);

    /** The word at index {@code i} as a two's complement number. */
    long getSigned(long i);

    /** Writes the low {@link #bitsInWord()} bits of {@code value} into the word at index {@code i}. */
    void set(long i, long value);
}
