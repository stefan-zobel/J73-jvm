package org.j73.spi;

/**
 * What a piece of source text is: most examples of the documents are fragments, not modules.
 */
public enum StartSymbol {
    /** One or more modules: {@code <complete-program>} (MIL-STD-1589C 1.1). */
    MODULE,
    /** A sequence of declarations. */
    DECLARATIONS,
    /**
     * A sequence of statements, possibly preceded by declarations they use: the inside of a
     * program-body or subroutine-body without BEGIN and END.
     */
    STATEMENTS,
    /** A single formula (expression), possibly preceded by declarations it uses. */
    FORMULA,
    /** One or more directives. */
    DIRECTIVE
}
