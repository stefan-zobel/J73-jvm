package org.j73.sema;

import org.j73.ast.Stmt;

/**
 * A control letter of a loop statement (1589C 4.2): implicitly declared by the for-clause, with
 * the type of the initial value, and known only within the loop statement.
 */
public final class ControlLetter {

    public final char letter;
    public Type type;
    public final Stmt.For loop;

    public ControlLetter(char letter, Type type, Stmt.For loop) {
        this.letter = letter;
        this.type = type;
        this.loop = loop;
    }

    @Override
    public String toString() {
        return String.valueOf(letter);
    }
}
