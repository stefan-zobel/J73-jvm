package org.j73.pre;

import org.j73.lex.Token;

/** A source of symbols for the parser. */
public interface TokenSource {

    /**
     * The next symbol. With {@code expand} false, a name is returned as it is, even if it is a
     * define-name: the parser asks for that where a name is being declared (2.4.1).
     */
    Token next(boolean expand);

    /** A state to return to with {@link #rewind(Object)}. */
    Object snapshot();

    /** Returns to a state from {@link #snapshot()}: the symbols after it are read again. */
    void rewind(Object snapshot);
}
