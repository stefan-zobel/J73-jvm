package org.j73.ast;

import java.util.List;

import org.j73.source.Span;

/** Item type descriptions (1589C 2.1.1) and type names. */
public sealed interface TypeDesc extends Node {

    /**
     * {@code S} or {@code U} with optional round-or-truncate and size (2.1.1.1).
     *
     * @param signed S rather than U
     * @param rounding R, T or Z, or a blank
     * @param size the {@code <integer-size>}, or null
     */
    record IntegerType(boolean signed, char rounding, Formula size, Span span) implements TypeDesc {}

    /** {@code F} with optional round-or-truncate and precision (2.1.1.2). */
    record FloatingType(char rounding, Formula precision, Span span) implements TypeDesc {}

    /** {@code A} with optional round-or-truncate, a scale and an optional fraction (2.1.1.3). */
    record FixedType(char rounding, Formula scale, Formula fraction, Span span) implements TypeDesc {}

    /** {@code B} with optional size (2.1.1.4). */
    record BitType(Formula size, Span span) implements TypeDesc {}

    /** {@code C} with optional size (2.1.1.5). */
    record CharacterType(Formula size, Span span) implements TypeDesc {}

    /** {@code STATUS} with optional size and a status list (2.1.1.6). */
    record StatusType(Formula size, List<StatusSublist> sublists, Span span) implements TypeDesc {}

    /**
     * A {@code <default-sublist>} (index null) or {@code <specified-sublist>} of a status list.
     */
    record StatusSublist(Formula index, List<Formula.StatusConstant> constants, Span span) implements Node {}

    /** {@code P} with an optional type name (2.1.1.7). */
    record PointerType(Name typeName, Span span) implements TypeDesc {}

    /** A type name: an item, table or block type name (2.2); which one is decided later. */
    record TypeName(Name name, Span span) implements TypeDesc {}
}
