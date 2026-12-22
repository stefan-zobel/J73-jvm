package org.j73.sema;

import java.util.List;

/** The type rules of 1589C 7.0 and the sizes of 6.3.8, for one target machine. */
public final class Types {

    private final Machine m;

    public Types(Machine machine) {
        this.m = machine;
    }

    public Machine machine() {
        return m;
    }

    // ------------------------------------------------------------------ equivalence (7.0)

    /**
     * Type equivalence (7.0). A type name abbreviates its description, so only the resolved types
     * are compared.
     */
    public boolean equivalent(Type a, Type b) {
        if (a.isError() || b.isError()) {
            return true;
        }
        return switch (a) {
            // Bit: equal size attributes
            case Type.Bit x -> b instanceof Type.Bit y && x.size() == y.size();
            // Integer: both S or U, equal sizes
            case Type.Int x -> b instanceof Type.Int y && x.signed() == y.signed() && x.size() == y.size();
            // Floating: equal precision
            case Type.Float x -> b instanceof Type.Float y && x.precision() == y.precision();
            // Fixed: equal scale and fraction
            case Type.Fixed x -> b instanceof Type.Fixed y && x.scale() == y.scale() && x.fraction() == y.fraction();
            // Character: equal size
            case Type.Char x -> b instanceof Type.Char y && x.size() == y.size();
            // Pointer: both untyped, or typed referring to the same type-declaration
            case Type.Pointer x -> b instanceof Type.Pointer y && samePointerTarget(x, y);
            // Status: equivalent lists and the same size
            case Type.Status x -> b instanceof Type.Status y && x.size() == y.size() && x.list().equivalent(y.list());
            case Type.Table x -> b instanceof Type.Table y && equivalentTables(x.shape(), y.shape());
            case Type.Block x -> b instanceof Type.Block y && equivalentBlocks(x.shape(), y.shape());
            default -> a.equals(b);
        };
    }

    private static boolean samePointerTarget(Type.Pointer x, Type.Pointer y) {
        if (x.untyped() || y.untyped()) {
            return x.untyped() && y.untyped();
        }
        Symbol.TypeName tx = x.target().type();
        Symbol.TypeName ty = y.target().type();
        return tx == null || ty == null || tx == ty;
    }

    /** Table equivalence (7.0). A {@code *} dimension matches any number of elements. */
    public boolean equivalentTables(TableShape a, TableShape b) {
        if (a.dims.size() != b.dims.size()) {
            return false;
        }
        for (int i = 0; i < a.dims.size(); i++) {
            long ca = a.dims.get(i).count();
            long cb = b.dims.get(i).count();
            if (ca >= 0 && cb >= 0 && ca != cb) {
                return false;
            }
        }
        if (a.dimensioned() && (a.structure != b.structure
                || (a.tight() && a.bitsPerEntry != b.bitsPerEntry))) {
            return false;
        }
        TableShape ea = a.entryShape();
        TableShape eb = b.entryShape();
        if (ea == eb) {
            return true;
        }
        if (ea.specified != eb.specified || ea.order != eb.order) {
            return false;
        }
        if ((ea.entryType == null) != (eb.entryType == null)) {
            return false;
        }
        if (ea.entryType != null) {
            return equivalent(ea.entryType, eb.entryType) && ea.packing == eb.packing;
        }
        if (ea.specified && (ea.variable != eb.variable || ea.wordsPerEntry != eb.wordsPerEntry)) {
            return false;
        }
        List<Symbol.TableItem> ia = ea.items;
        List<Symbol.TableItem> ib = eb.items;
        if (ia.size() != ib.size()) {
            return false;
        }
        for (int i = 0; i < ia.size(); i++) {
            Symbol.TableItem x = ia.get(i);
            Symbol.TableItem y = ib.get(i);
            if (!equivalent(x.type, y.type)) {
                return false;
            }
            if (ea.specified ? (x.word != y.word || x.bit != y.bit) : packing(ea, x) != packing(eb, y)) {
                return false;
            }
        }
        return true;
    }

    /** The explicit or implied packing of an item of an ordinary table (2.1.2.3). */
    public static char packing(TableShape entry, Symbol.TableItem item) {
        if (item.packing != ' ') {
            return item.packing;
        }
        if (entry.packing != ' ') {
            return entry.packing;
        }
        return item.owner != null && item.owner.tight() ? 'D' : 'N';
    }

    /**
     * Block parameter matching (3.3): equivalent components in the same textual order, !ORDER in
     * both or neither, and overlay-declarations with the same effect.
     */
    public boolean equivalentBlocks(BlockShape a, BlockShape b) {
        BlockShape x = a.contents();
        BlockShape y = b.contents();
        if (x == y) {
            return true;
        }
        if (x.order != y.order || x.components.size() != y.components.size() || !x.overlays.equals(y.overlays)) {
            return false;
        }
        for (int i = 0; i < x.components.size(); i++) {
            Type tx = typeOf(x.components.get(i));
            Type ty = typeOf(y.components.get(i));
            if (tx == null || ty == null || !equivalent(tx, ty)) {
                return false;
            }
        }
        return true;
    }

    /** The type of a data object. */
    public static Type typeOf(Symbol s) {
        return switch (s) {
            case Symbol.Item i -> i.type;
            case Symbol.Table t -> new Type.Table(t.shape);
            case Symbol.Block b -> new Type.Block(b.shape);
            case Symbol.TableItem i -> i.type;
            default -> null;
        };
    }

    // ------------------------------------------------------------------ implicit conversion (7.0)

    /**
     * Whether a value of type {@code from} is implicitly converted to {@code to}, as in an
     * assignment (4.1), preset (2.1.6) or item parameter (3.3). Real literals and ambiguous
     * status constants are handled by the caller, which knows their values.
     *
     * @param booleanContext whether the syntax requires a boolean-formula, where bit strings are
     *     not truncated (7.0, 5.2.2)
     */
    public boolean implicitlyConvertible(Type from, Type to, boolean booleanContext) {
        if (from.isError() || to.isError()) {
            return true;
        }
        return switch (to) {
            // a bit string is converted to any size, but not truncated to a boolean
            case Type.Bit t -> from instanceof Type.Bit f && (!booleanContext || f.size() <= t.size());
            // any integer type to any other
            case Type.Int t -> from instanceof Type.Int;
            // floating to the same or greater precision
            case Type.Float t -> from instanceof Type.Float f && f.precision() <= t.precision();
            // fixed if scale and fraction of the target are at least as large
            case Type.Fixed t -> from instanceof Type.Fixed f && f.scale() <= t.scale() && f.fraction() <= t.fraction();
            // character strings to any size
            case Type.Char t -> from instanceof Type.Char;
            // equivalent pointers, typed to untyped, NULL to any pointer
            case Type.Pointer t -> from instanceof Type.NullPointer
                    || (from instanceof Type.Pointer f && (t.untyped() || equivalent(f, t)));
            // status types that differ only in size
            case Type.Status t -> from instanceof Type.Status f && f.list().equivalent(t.list());
            // no implicit table conversions
            case Type.Table t -> from instanceof Type.Table && equivalent(from, to);
            case Type.Block t -> from instanceof Type.Block && equivalent(from, to);
            default -> false;
        };
    }

    // ------------------------------------------------------------------ sizes (6.3.8, 2.1)

    /** The logical BITSIZE of a value of this type (6.3.8), or -1 if unknown. */
    public long bitSize(Type t) {
        return switch (t) {
            case Type.Bit b -> b.size();
            case Type.Int i -> i.signed() ? i.size() + 1 : i.size();
            case Type.Fixed f -> f.scale() + f.fraction() + 1L;
            case Type.Float f -> m.floatBits(f.precision());
            case Type.Char c -> (long) c.size() * m.bitsInByte;
            case Type.Pointer p -> m.bitsInPointer;
            case Type.NullPointer p -> m.bitsInPointer;
            case Type.Status s -> s.list().signed() ? s.size() + 1L : s.size();
            case Type.Table tt -> tableBits(tt.shape());
            case Type.Block b -> b.shape().contents().laidOut ? (long) b.shape().contents().words * m.bitsInWord : -1;
            default -> -1;
        };
    }

    /** The BITSIZE of a table or table entry (6.3.8). */
    public long tableBits(TableShape s) {
        TableShape e = s.entryShape();
        if (!s.dimensioned() && e.entryType != null && !s.tight()) {
            // an entry whose type class is not table: the item (6.3.8, Note)
            return bitSize(e.entryType);
        }
        int wpe = s.wordsPerEntry > 0 ? s.wordsPerEntry : e.wordsPerEntry;
        long n = s.entries();
        if (n < 0 || (!s.laidOut && !e.laidOut)) {
            return -1;
        }
        if (s.tight()) {
            if (!s.dimensioned()) {
                return s.bitsPerEntry;
            }
            int perWord = Math.max(1, m.bitsInWord / Math.max(1, s.bitsPerEntry));
            long full = (n - 1) / perWord;
            long last = n - full * perWord;
            return full * m.bitsInWord + last * s.bitsPerEntry;
        }
        return n * wpe * m.bitsInWord;
    }

    /**
     * The number of bits an unpacked item of this type occupies: integer, fixed and floating
     * items use their implemented precision (1.4); other types their logical size.
     */
    public long storageBits(Type t) {
        return switch (t) {
            case Type.Int i -> {
                int impl = m.implInt(i.size());
                int bits = impl < 0 ? i.size() : impl;
                yield i.signed() ? bits + 1L : bits;
            }
            case Type.Fixed f -> {
                int impl = m.implFixed(f.scale(), f.fraction());
                yield (impl < 0 ? f.precision() : impl) + 1L;
            }
            default -> bitSize(t);
        };
    }

    /** The number of bits that the unnamed item of a table entry occupies (2.1.2.2-2.1.2.4). */
    public long entryWidth(TableShape s) {
        TableShape e = s.entryShape();
        if (e.specified) {
            return e.entryStarBit ? storageBits(e.entryType) : bitSize(e.entryType);
        }
        return e.entryBits > 0 ? e.entryBits : storageBits(e.entryType);
    }

    /** The number of bits that a table item occupies in its entry (2.1.2.2-2.1.2.4). */
    public long itemWidth(Symbol.TableItem item) {
        TableShape owner = item.owner;
        boolean packed = owner.specified || owner.tight() || packing(owner, item) != 'N';
        return packed ? item.bits : storageBits(item.type);
    }

    /** The number of words needed for {@code bits} bits. */
    public long words(long bits) {
        return (bits + m.bitsInWord - 1) / m.bitsInWord;
    }

    // ------------------------------------------------------------------ result types (5.1)

    /** The type of an integer operator with two operands (5.1.1). */
    public Type.Int integerResult(Type.Int a, Type.Int b) {
        return signedOfSize(Math.max(a.size(), b.size()));
    }

    /** S NN-1, where NN is the number of bits supplied for a signed integer of size {@code size} (5.1.1). */
    public Type.Int signedOfSize(int size) {
        int impl = m.implInt(size);
        return new Type.Int(true, impl < 0 ? size : impl);
    }
}
