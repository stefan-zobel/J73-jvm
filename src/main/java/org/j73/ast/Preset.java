package org.j73.ast;

import java.util.List;

import org.j73.source.Span;

/**
 * The values of a table or block preset (1589C 2.1.6): a comma-separated list of options.
 *
 * <p>A repetition count followed by a parenthesized list and a name with a parenthesized list
 * cannot be told apart without knowing what the name is: {@code N(1,2)} is a {@link Value}
 * holding a {@link Formula.Ref} until semantic analysis decides.
 */
public record Preset(List<Option> options, Span span) implements Node {

    /** One element of a preset list. */
    public sealed interface Option extends Node {}

    /** An omitted value ({@code ,,}). */
    public record Omitted(Span span) implements Option {}

    /** A preset value. */
    public record Value(Formula value, Span span) implements Option {}

    /** {@code count ( options )}: a repetition (2.1.6). */
    public record Repetition(Formula count, List<Option> options, Span span) implements Option {}

    /** {@code POS ( index,... ) :} before an option: a specified preset sublist (2.1.6). */
    public record Positioned(List<Formula> indexes, Option option, Span span) implements Option {}

    /** {@code ( list )} in a block preset: the values of a table or block in the block (2.1.6). */
    public record Nested(List<Option> options, Span span) implements Option {}
}
