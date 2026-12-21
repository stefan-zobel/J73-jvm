package org.j73.source;

/**
 * How a substituted text came into being.
 *
 * @param kind the kind of substitution
 * @param name the define-name, or the file name of a copy-directive
 * @param site the define-call or copy-directive in the enclosing text
 */
public record Origin(Kind kind, String name, Span site) {

    /** Kinds of substitution. */
    public enum Kind {
        /** A {@code <define-call>} (1589C 2.4.1). */
        DEFINE,
        /** A {@code <copy-directive>} (1589C 9.2.1). */
        COPY
    }
}
