package org.j73.ast;

import java.util.List;

import org.j73.source.Span;

/** Declarations (1589C 2) and subroutines (3). */
public sealed interface Decl extends Node {

    /**
     * An item-declaration (2.1.1) or a constant item declaration (2.1.3).
     *
     * @param preset the {@code <item-preset-value>}, or null
     */
    record Item(boolean constant, Name name, boolean isStatic, TypeDesc type, Formula preset, Span span)
            implements Decl {}

    /** A table-declaration (2.1.2) or a constant table declaration (2.1.3). */
    record Table(boolean constant, Name name, boolean isStatic, List<Dimension> dimensions,
            TableDescription description, Span span) implements Decl {}

    /**
     * A {@code <dimension>} (2.1.2.1): {@code [lower :] upper}, or {@code *}.
     *
     * @param lower null if omitted
     * @param upper null for {@code *}
     */
    record Dimension(Formula lower, Formula upper, Span span) implements Node {}

    /**
     * A {@code <table-description>} (2.1.2) or the corresponding part of a {@code
     * <table-type-specifier>} (2.2).
     *
     * <p>Without a structure specifier, {@code TABLE T(9) N;} can mean an entry of item type
     * {@code N} or the table type {@code N}; the parser produces an ordinary entry with a
     * {@link TypeDesc.TypeName}.
     *
     * @param structure PARALLEL, {@code T [bits]}, or null
     * @param like the type name of a {@code <like-option>} (2.2), or null
     * @param entry the entry specifier
     */
    record TableDescription(Structure structure, Name like, Entry entry, Span span) implements Node {}

    /**
     * A {@code <structure-specifier>} (2.1.2.2).
     *
     * @param parallel PARALLEL rather than {@code T}
     * @param bitsPerEntry for {@code T}, or null
     */
    record Structure(boolean parallel, Formula bitsPerEntry, Span span) implements Node {}

    /** An entry specifier (2.1.2.3, 2.1.2.4). */
    sealed interface Entry extends Node {}

    /**
     * An ordinary entry specifier (2.1.2.3).
     *
     * @param packing N, M or D, or a blank
     * @param type the item type of the entry, or null when the entry has a body
     * @param body the table items, or null when the entry has a type
     */
    record OrdinaryEntry(char packing, TypeDesc type, Preset preset, List<Decl> body, Span span)
            implements Entry {}

    /**
     * A specified entry specifier (2.1.2.4).
     *
     * @param variable {@code V} rather than {@code W [size]}
     * @param wordsPerEntry the entry size after W, or null
     * @param type the item type, or null when the entry has a body
     * @param location the location specifier of the item type, or null
     * @param body the table items, or null when the entry has a type
     */
    record SpecifiedEntry(boolean variable, Formula wordsPerEntry, TypeDesc type, Location location,
            Preset preset, List<Decl> body, Span span) implements Entry {}

    /**
     * {@code POS ( starting-bit , starting-word )} (2.1.2.4).
     *
     * @param startingBit null for {@code *}
     */
    record Location(Formula startingBit, Formula startingWord, Span span) implements Node {}

    /**
     * An item of a table body: an ordinary (2.1.2.3) or specified (2.1.2.4) table item
     * declaration.
     *
     * @param packing N, M or D, or a blank
     * @param location for a specified table item, or null
     */
    record TableItem(Name name, TypeDesc type, char packing, Location location, Preset preset, Span span)
            implements Decl {}

    /**
     * A block-declaration (2.1.4).
     *
     * @param body the declarations of the block, or null with a type name
     * @param typeName the block type name, or null
     */
    record Block(Name name, boolean isStatic, List<Decl> body, Name typeName, Preset preset, Span span)
            implements Decl {}

    /** {@code TYPE name item-type-description ;} (2.2). */
    record ItemType(Name name, TypeDesc type, Span span) implements Decl {}

    /**
     * {@code TYPE name TABLE table-type-specifier} (2.2).
     *
     * @param description the description, or null if the specifier is a table type name
     * @param typeName for {@code [dimension-list] table-type-name ;}, or null
     */
    record TableType(Name name, List<Dimension> dimensions, TableDescription description, Name typeName,
            Span span) implements Decl {}

    /** {@code TYPE name BLOCK block-body-part} (2.2). */
    record BlockType(Name name, List<Decl> body, Span span) implements Decl {}

    /** {@code LABEL name,... ;} (2.3). */
    record StatementNames(List<Name> names, Span span) implements Decl {}

    /**
     * A define-declaration (2.4). The token stream has already recorded it.
     *
     * @param parameters the formal define parameters
     * @param body the define-string as written
     */
    record Define(Name name, List<Name> parameters, String body, Span span) implements Decl {}

    /**
     * A def-specification (2.5.1) or ref-specification (2.5.2).
     *
     * @param def DEF rather than REF
     * @param compound written with BEGIN ... END
     */
    record External(boolean def, boolean compound, List<Decl> choices, Span span) implements Decl {}

    /** {@code BLOCK INSTANCE name ;} in a def-specification (2.5.1). */
    record BlockInstance(Name name, Span span) implements Decl {}

    /** An overlay-declaration (2.6). */
    record Overlay(Formula address, List<List<OverlayElement>> expression, Span span) implements Decl {}

    /** An element of an overlay-string (2.6). */
    sealed interface OverlayElement extends Node {}

    /** {@code W formula}: a spacer (2.6). */
    record Spacer(Formula words, Span span) implements OverlayElement {}

    /** A data name in an overlay (2.6). */
    record OverlayName(Name name, Span span) implements OverlayElement {}

    /** {@code ( overlay-expression )} (2.6). */
    record OverlayGroup(List<List<OverlayElement>> expression, Span span) implements OverlayElement {}

    /** A null-declaration: {@code ;} or {@code BEGIN END} (2.7). */
    record Null(Span span) implements Decl {}

    /** {@code BEGIN declaration... END} (2.0). */
    record Group(List<Decl> declarations, Span span) implements Decl {}

    /** {@code INLINE name,... ;} (3.4). */
    record Inline(List<Name> names, Span span) implements Decl {}

    /**
     * A subroutine-declaration (3.0): heading and the declarations of the formal parameters.
     */
    record SubroutineDeclaration(Heading heading, Decl parameters, Span span) implements Decl {}

    /**
     * A subroutine-definition (3.0), possibly preceded by DEF in a module.
     *
     * @param def preceded by DEF (1.2.2)
     */
    record SubroutineDefinition(boolean def, Heading heading, Body body, Span span) implements Decl {}

    /**
     * A procedure-heading (3.1) or function-heading (3.2).
     *
     * @param attribute REC, RENT, or null
     * @param resultType the item type of a function, or null for a procedure
     */
    record Heading(Name name, String attribute, List<Parameter> inputs, List<Parameter> outputs,
            TypeDesc resultType, Span span) implements Node {}

    /**
     * A formal input or output parameter (3.3).
     *
     * @param binding BYVAL, BYREF, BYRES, or null
     */
    record Parameter(String binding, Name name, Span span) implements Node {}

    /**
     * A subroutine-body (3.1) or program-body (1.2.3).
     *
     * @param block written with BEGIN ... END; otherwise {@code statements} has one statement
     * @param labels the labels before END
     */
    record Body(boolean block, List<Decl> declarations, List<Stmt> statements,
            List<SubroutineDefinition> subroutines, List<Name> labels, Span span) implements Node {}
}
