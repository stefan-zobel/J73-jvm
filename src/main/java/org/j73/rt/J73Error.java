package org.j73.rt;

/**
 * A violated run-time rule of a compiled program: the constraint (or null), the message and the
 * place of the statement in which it happened, as {@code file:line:column}. The message has the
 * same text as the interpreter's.
 */
public final class J73Error extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public final String constraint;
    public final String where;

    public J73Error(String constraint, String message, String where) {
        super(message, null, false, false);
        this.constraint = constraint;
        this.where = where;
    }

    /** The text the program writes to standard error, as the interpreter does. */
    public String report() {
        StringBuilder sb = new StringBuilder("run-time error");
        if (where != null) {
            sb.append(" at ").append(where);
        }
        sb.append(": ").append(getMessage());
        if (constraint != null) {
            sb.append(" [constraint ").append(constraint).append(']');
        }
        return sb.toString();
    }
}
