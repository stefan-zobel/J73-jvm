package org.j73.sema.bound;

import java.util.List;
import org.j73.sema.Value;

/** A table or block preset after semantic analysis (1589C 2.1.6). */
public record BPreset(List<Option> options) {

    public BPreset {
        options = List.copyOf(options);
    }

    public sealed interface Option {}

    /** An omitted value: the object stays uninitialized. */
    public record Omitted() implements Option {}

    /** A preset value. */
    public record Item(BFormula value) implements Option {}

    /** {@code count ( options )}. */
    public record Repetition(long count, List<Option> options) implements Option {}

    /** {@code POS (indexes) : option}: initialization starts at the entry with these indexes. */
    public record Positioned(List<Value> indexes, Option option) implements Option {}

    /** A parenthesized table or block preset list within a block preset. */
    public record Nested(List<Option> options) implements Option {}
}
