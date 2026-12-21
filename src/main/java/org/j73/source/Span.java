package org.j73.source;

/**
 * A range of characters in a {@link SourceText}.
 *
 * @param source the text
 * @param start the offset of the first character
 * @param end the offset after the last character
 */
public record Span(SourceText source, int start, int end) {

    public Span {
        if (start < 0 || end < start || end > source.length()) {
            throw new IllegalArgumentException("bad span " + start + ".." + end + " in " + source);
        }
    }

    /** The smallest span that covers this span and {@code other}, if both are in the same text. */
    public Span to(Span other) {
        if (other.source != source) {
            return this;
        }
        return new Span(source, Math.min(start, other.start), Math.max(end, other.end));
    }

    /**
     * The span in the source unit that this span stems from: the outermost define-call or
     * copy-directive whose substitution contains it, or this span itself.
     */
    public Span root() {
        Span s = this;
        while (s.source.origin() != null) {
            s = s.source.origin().site();
        }
        return s;
    }

    /** The position of the start. */
    public Position position() {
        return source.position(start);
    }

    /** The characters of the span. */
    public String text() {
        return source.text().substring(start, end);
    }

    @Override
    public String toString() {
        return source.name() + ":" + position();
    }
}
