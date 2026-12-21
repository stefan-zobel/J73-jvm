package org.j73.sema;

import java.util.ArrayList;
import java.util.List;

/** The contents of a block or block type (1589C 2.1.4, 2.2). */
public final class BlockShape {

    private final String name;
    /** Whether a block-type-declaration declares it. */
    public final boolean isType;
    /** The data objects of the block in textual order: items, tables and blocks. */
    public final List<Symbol> components = new ArrayList<>();
    /** Whether an !ORDER directive applies (9.11). */
    public boolean order;
    /** Whether the block contains an overlay-declaration. */
    public boolean hasOverlay;
    /** The overlay-declarations of the block, as text, for parameter matching (3.3). */
    public final List<String> overlays = new ArrayList<>();
    /** The components that overlay-declarations place, and the words each overlay-declaration occupies (2.6). */
    public final java.util.Set<Symbol> overlaid = new java.util.HashSet<>();
    public final List<Long> overlayWords = new ArrayList<>();
    /** The overlay-declarations of the block body, in declaration order (2.6). */
    public final List<org.j73.ast.Decl.Overlay> overlayDecls = new ArrayList<>();
    /** The scope in which the components are declared. */
    public Scope scope;
    /** The block declared with this shape, or null for a block type. */
    public Symbol.Block symbol;
    /** The block type whose contents the block has, or null. */
    public BlockShape describedBy;
    /** The block that encloses this one, or null. */
    public BlockShape enclosing;
    /** The type symbol of a block type. */
    public Symbol.TypeName typeSymbol;
    /** The allocation permanence of the block, which its components inherit (2.1.4). */
    public Symbol.Alloc alloc = Symbol.Alloc.STATIC;
    /** The number of words, after layout. */
    public int words;
    public boolean laidOut;

    public BlockShape(String name, boolean isType) {
        this.name = name;
        this.isType = isType;
    }

    public String name() {
        return name;
    }

    /** The shape holding the components. */
    public BlockShape contents() {
        BlockShape s = this;
        while (s.describedBy != null) {
            s = s.describedBy;
        }
        return s;
    }

    /** Whether this block lies within a block type (its components are reached through pointers). */
    public boolean inType() {
        for (BlockShape b = this; b != null; b = b.enclosing) {
            if (b.isType) {
                return true;
            }
        }
        return false;
    }

    /** The outermost block type that contains this block, or null. */
    public BlockShape outerType() {
        BlockShape found = null;
        for (BlockShape b = this; b != null; b = b.enclosing) {
            if (b.isType) {
                found = b;
            }
        }
        return found;
    }

    @Override
    public String toString() {
        return name;
    }
}
