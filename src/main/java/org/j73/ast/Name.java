package org.j73.ast;

import org.j73.lex.Names;
import org.j73.source.Span;

/**
 * A {@code <name>} (1589C 8.2.1), or a single {@code <letter>} where the syntax allows one
 * (control letters, formal define parameters).
 *
 * @param text the spelling as written
 * @param span where it was written
 */
public record Name(String text, Span span) implements Node {

    /** Upper case, cut to the 31 significant characters. */
    public String key() {
        return Names.key(text);
    }
}
