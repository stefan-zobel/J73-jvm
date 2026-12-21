package org.j73.interp;

import org.j73.source.Span;

/**
 * A violated run-time constraint or another condition that ends the execution of a program. The
 * standard does not say what happens when a constraint is violated at run time; this
 * implementation stops the program and reports the constraint (see docs/interpretations.md).
 */
public final class RuntimeError extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** The violated constraint as {@code section/Cn}, or null. */
    public final String constraint;
    /** Where the error occurred, once known. */
    private Span span;

    public RuntimeError(String constraint, String message) {
        super(message, null, false, false);
        this.constraint = constraint;
    }

    public Span span() {
        return span;
    }

    /** Records the location, unless a more precise one is already known. */
    RuntimeError at(Span s) {
        if (span == null) {
            span = s;
        }
        return this;
    }
}
