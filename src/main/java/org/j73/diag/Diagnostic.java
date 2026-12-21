package org.j73.diag;

import org.j73.source.Origin;
import org.j73.source.Position;
import org.j73.source.SourceText;
import org.j73.source.Span;

/**
 * A message about a place in the program.
 *
 * @param severity how serious it is
 * @param span where it applies; possibly inside a define expansion or copied text
 * @param message the message, which cites the section of MIL-STD-1589C where it helps
 */
public record Diagnostic(org.j73.spi.Diagnostic.Severity severity, Span span, String message) {

    /** The message with the chain of define expansions and copies that led to its place. */
    public String fullMessage() {
        StringBuilder sb = new StringBuilder(message);
        SourceText s = span.source();
        while (s.origin() != null) {
            Origin o = s.origin();
            Position p = o.site().position();
            sb.append(o.kind() == Origin.Kind.DEFINE ? " (in the expansion of " : " (in the copy of ")
                    .append(o.name()).append(" at ").append(o.site().source().name()).append(':')
                    .append(p).append(')');
            s = o.site().source();
        }
        return sb.toString();
    }

    /** The form used by the test harness: the position is that in the source unit. */
    public org.j73.spi.Diagnostic toSpi() {
        Span root = span.root();
        Position p = root.position();
        return new org.j73.spi.Diagnostic(severity, root.source().name(), p.line(), p.column(), fullMessage());
    }

    @Override
    public String toString() {
        return toSpi().toString();
    }
}
