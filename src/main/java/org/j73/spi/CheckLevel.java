package org.j73.spi;

/** How far {@link J73Engine#check} goes. */
public enum CheckLevel {
    /**
     * Parse only. For fragments that use names declared elsewhere, as many examples of the
     * documents do.
     */
    SYNTAX,
    /** Parse and check all static rules of the language (names, types, constraints). */
    SEMANTICS
}
