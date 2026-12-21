package org.j73.spi;

import java.util.List;

/**
 * The source text of a check or a run: the main unit first, then further units such as compools.
 *
 * @param units the units; not empty
 */
public record SourceSet(List<Unit> units) {

    /**
     * A unit of source text.
     *
     * @param name a file name, used in diagnostics and by {@code !COPY} and {@code !COMPOOL}
     * @param text the text
     */
    public record Unit(String name, String text) {}

    public SourceSet {
        units = List.copyOf(units);
        if (units.isEmpty()) {
            throw new IllegalArgumentException("no source units");
        }
    }

    /** A source set with a single unit. */
    public static SourceSet of(String name, String text) {
        return new SourceSet(List.of(new Unit(name, text)));
    }
}
