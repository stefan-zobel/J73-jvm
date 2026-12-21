package org.j73.diag;

import java.util.ArrayList;
import java.util.List;

import org.j73.source.Span;
import org.j73.spi.Diagnostic.Severity;

/**
 * Collects diagnostics. Reporting can be muted (for text suppressed by {@code !SKIP}) and the
 * collection can be rolled back to an earlier size (when the token stream is rescanned).
 */
public final class Diagnostics {

    private final List<Diagnostic> list = new ArrayList<>();
    private int muted;

    public void error(Span span, String message) {
        add(new Diagnostic(Severity.ERROR, span, message));
    }

    public void warning(Span span, String message) {
        add(new Diagnostic(Severity.WARNING, span, message));
    }

    public void add(Diagnostic d) {
        if (muted == 0) {
            list.add(d);
        }
    }

    /** Stops reporting until the matching {@link #unmute()}. */
    public void mute() {
        muted++;
    }

    public void unmute() {
        muted--;
    }

    /** The current number of diagnostics, for {@link #truncate(int)}. */
    public int mark() {
        return list.size();
    }

    /** Removes the diagnostics reported after {@code mark}. */
    public void truncate(int mark) {
        list.subList(mark, list.size()).clear();
    }

    public boolean hasErrors() {
        return list.stream().anyMatch(d -> d.severity() == Severity.ERROR);
    }

    public List<Diagnostic> all() {
        return List.copyOf(list);
    }
}
