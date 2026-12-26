package org.j73.sema;

import java.util.ArrayList;
import java.util.List;

/**
 * The structure of a table or table type (1589C 2.1.2, 2.2): dimensions, structure, entry and
 * the layout of the entry.
 */
public final class TableShape {

    /** The structure of a dimensioned table (2.1.2.2). */
    public enum Structure {
        SERIAL, PARALLEL, TIGHT
    }

    /** The name of the table or table type. */
    public final String name;
    /** Whether a table-type-declaration declares it. */
    public final boolean isType;
    public final List<Dim> dims = new ArrayList<>();
    public Structure structure = Structure.SERIAL;
    /** For a tight table: the explicit or default bits-per-entry. */
    public int bitsPerEntry;
    /** Whether the bits-per-entry was given explicitly. */
    public boolean explicitBitsPerEntry;
    /** A specified table (2.1.2.4). */
    public boolean specified;
    /** A variable-length-entry specified table ({@code V}). */
    public boolean variable;
    /** The entry-size of {@code W NN}, or -1. */
    public int entrySize = -1;
    /** Whether an !ORDER directive applies to the entry (9.11). */
    public boolean order;
    /** For an entry declared with an unnamed item description: its type. */
    public Type entryType;
    public char entryRounding = ' ';
    /** For a specified entry with an unnamed item description: its location (2.1.2.4). */
    public int entryWord;
    public int entryBit;
    public boolean entryStarBit;
    /** The packing specifier preceding the table body or entry type, or a blank. */
    public char packing = ' ';
    /** The items of the entry in textual order, including those of a like-option first. */
    public final List<Symbol.TableItem> items = new ArrayList<>();
    /** The table type whose entry the table or type uses (described by a table-type-name), or null. */
    public TableShape describedBy;
    /** The table type of a like-option, or null. */
    public TableShape like;
    /** The type symbol of a table type. */
    public Symbol.TypeName typeSymbol;
    /** The number of words of an entry, after layout. */
    public int wordsPerEntry;
    /** The minimum number of bits of an entry, after layout. */
    public int entryBits;
    /** Whether the layout could be computed. */
    public boolean laidOut;

    public TableShape(String name, boolean isType) {
        this.name = name;
        this.isType = isType;
    }

    public boolean dimensioned() {
        return !dims.isEmpty();
    }

    public boolean tight() {
        return structure == Structure.TIGHT;
    }

    public boolean parallel() {
        return structure == Structure.PARALLEL;
    }

    /** The table type that holds the entry: the shape itself or the type it is described by. */
    public TableShape entryShape() {
        TableShape s = this;
        while (s.describedBy != null) {
            s = s.describedBy;
        }
        return s;
    }

    /** The items of the entry, also when a table-type-name describes the entry. */
    public List<Symbol.TableItem> entryItems() {
        return entryShape().items;
    }

    /** Whether the entry contains this item (also via the type that describes it). */
    public boolean hasItem(Symbol.TableItem item) {
        return entryItems().contains(item);
    }

    /** Whether the entry has an unnamed item description rather than items. */
    public boolean unnamedEntry() {
        return entryShape().entryType != null;
    }

    /** The number of entries, or -1 if a dimension is {@code *}. */
    public long entries() {
        long n = 1;
        for (Dim d : dims) {
            if (d.count() < 0) {
                return -1;
            }
            n *= d.count();
        }
        return n;
    }

    public boolean starDimensions() {
        return dims.stream().anyMatch(Dim::star);
    }

    /**
     * Whether two items occupy a common bit, so that storing one changes the other. Only the
     * positions of a specified table (2.1.2.4) can have this effect: within an entry, and, since
     * an entry of a variable-length-entry table is one word wherever its items lie, between an
     * entry and the ones after it.
     */
    public boolean sharesBits(int bitsInWord) {
        TableShape e = entryShape();
        if (!e.specified || !laidOut) {
            return false;
        }
        long last = 0;
        if (e.variable) {
            for (Symbol.TableItem i : e.items) {
                last = Math.max(last, i.word + (i.bit + i.bits - 1L) / bitsInWord);
            }
            if (!starDimensions()) {
                last = Math.min(last, entries() - 1);
            }
        }
        for (int i = 0; i < e.items.size(); i++) {
            for (int j = 0; j < e.items.size(); j++) {
                Symbol.TableItem x = e.items.get(i);
                Symbol.TableItem y = e.items.get(j);
                long from = (long) x.word * bitsInWord + x.bit;
                // y in the entry that starts "words" after the entry of x
                for (long words = j > i ? 0 : 1; words <= last; words++) {
                    long to = (y.word + words) * bitsInWord + y.bit;
                    if (from < to + y.bits && to < from + x.bits) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** The shape of one entry: an undimensioned table with the same entry. */
    public TableShape entry() {
        TableShape e = new TableShape(name, false);
        e.describedBy = entryShape();
        e.structure = Structure.SERIAL;
        e.specified = entryShape().specified;
        e.wordsPerEntry = wordsPerEntry;
        e.entryBits = entryBits;
        e.laidOut = laidOut;
        if (tight()) {
            e.structure = Structure.TIGHT;
            e.bitsPerEntry = bitsPerEntry;
        }
        return e;
    }

    public String describe() {
        StringBuilder sb = new StringBuilder(name);
        if (!dims.isEmpty()) {
            sb.append(dims);
        }
        return sb.toString();
    }

    @Override
    public String toString() {
        return describe();
    }
}
