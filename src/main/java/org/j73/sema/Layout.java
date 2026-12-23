package org.j73.sema;

import java.util.ArrayList;
import java.util.List;
import org.j73.sema.bound.BFormula;
import org.j73.source.Span;

/**
 * Allocates the items of table entries and the components of blocks (1589C 2.1.2.2-2.1.2.4,
 * 2.1.4, 9.11) and checks the positioning constraints.
 *
 * <p>Where the standard leaves the layout to the implementation, this implementation allocates
 * as follows (see docs/interpretations.md): items are allocated in declaration order (the items
 * of a like-option keep their positions); a packed item takes the first free place in the entry
 * that satisfies the packing rules, or with !ORDER the first such place after the previous item;
 * an unpacked item starts at bit 0 of a word of its own; M packing is D packing; character
 * items of packed entries start on a byte boundary.
 */
final class Layout {

    private final Analyzer a;
    private final Machine m;
    private final Types types;

    Layout(Analyzer analyzer) {
        this.a = analyzer;
        this.m = analyzer.machine;
        this.types = analyzer.types;
    }

    // ================================================================== tables

    void table(TableShape shape, Span span) {
        if (shape.describedBy != null) {
            TableShape t = shape.describedBy;
            shape.wordsPerEntry = t.wordsPerEntry;
            shape.entryBits = t.entryBits;
            shape.laidOut = t.laidOut;
            if (t.tight() && !shape.tight()) {
                shape.structure = t.structure;
                shape.bitsPerEntry = t.bitsPerEntry;
            }
            totalSize(shape, span);
            return;
        }
        boolean ok = shape.specified ? specified(shape, span) : ordinary(shape, span);
        if (!ok) {
            return;
        }
        if (shape.tight()) {
            if (!shape.explicitBitsPerEntry) {
                shape.bitsPerEntry = shape.entryBits;
            } else if (shape.bitsPerEntry < shape.entryBits) {
                // @constraint 2.1.2.2/C1
                a.error(span, "the bits-per-entry (" + shape.bitsPerEntry + ") is less than the minimum number of bits"
                        + " needed to store the entry (" + shape.entryBits + ") (2.1.2.2)");
            }
            if (shape.bitsPerEntry > m.bitsInWord) {
                // @constraint 2.1.2.2/C3
                a.error(span, "the bits-per-entry (" + shape.bitsPerEntry + ") must not exceed BITSINWORD ("
                        + m.bitsInWord + ") (2.1.2.2)");
            }
            shape.wordsPerEntry = 1;
        }
        if (shape.wordsPerEntry > m.maxBits / m.bitsInWord) {
            // @constraint 2.1.2.3/C7
            a.error(span, "an entry occupies " + shape.wordsPerEntry + " words, more than MAXBITS/BITSINWORD ("
                    + (m.maxBits / m.bitsInWord) + ") (2.1.2.3)");
        }
        shape.laidOut = true;
        totalSize(shape, span);
    }

    private void totalSize(TableShape shape, Span span) {
        long n = shape.entries();
        if (n < 0 || !shape.laidOut) {
            return;
        }
        long words;
        if (shape.tight()) {
            long perWord = Math.max(1, m.bitsInWord / Math.max(1, shape.bitsPerEntry));
            words = (n + perWord - 1) / perWord;
        } else {
            words = n * shape.wordsPerEntry;
        }
        if (words > m.maxTableSize) {
            // @constraint 2.1.2.1/C7
            a.error(span, "the table occupies " + words + " words, more than MAXTABLESIZE (" + m.maxTableSize + ")"
                    + " (2.1.2.1)");
        }
    }

    /** The entry of an ordinary table (2.1.2.3). */
    private boolean ordinary(TableShape shape, Span span) {
        if (shape.entryType != null) {
            if (shape.entryType.isError()) {
                return false;
            }
            long bits = packed(shape, shape.packing) ? types.bitSize(shape.entryType) : types.storageBits(shape.entryType);
            shape.entryBits = (int) bits;
            shape.wordsPerEntry = (int) Math.max(1, types.words(bits));
            return true;
        }
        if (shape.items.stream().anyMatch(i -> i.type.isError())) {
            return false;
        }
        if (shape.tight()) {
            long declared = shape.items.stream().filter(i -> i.owner == shape).count();
            boolean anyN = shape.items.stream().anyMatch(i -> i.owner == shape && Types.packing(shape, i) == 'N');
            if (anyN && declared + (shape.like == null ? 0 : shape.like.entryItems().size()) > 1) {
                // @constraint 2.1.2.3/C6
                a.error(span, "a packing specifier of N is permitted in a tightly structured table only if the entry"
                        + " contains only one item (2.1.2.3)");
            }
        }
        Words words = new Words();
        if (shape.like != null) {
            for (Symbol.TableItem i : shape.like.entryItems()) {
                int bits = (int) types.itemWidth(i);
                boolean alone = !i.owner.tight() && Types.packing(i.owner, i) == 'N';
                words.occupy(i.word, i.bit, alone ? wholeWords(bits) : bits);
            }
        }
        for (Symbol.TableItem item : shape.items) {
            if (item.owner != shape) {
                continue;
            }
            char p = Types.packing(shape, item);
            boolean pack = p != 'N';
            int bits = (int) (pack ? types.bitSize(item.type) : types.storageBits(item.type));
            item.bits = (int) types.bitSize(item.type);
            if (!pack) {
                int w = words.newWords((int) Math.max(1, types.words(bits)), shape.order);
                item.word = w;
                item.bit = 0;
            } else {
                boolean isChar = item.type instanceof Type.Char;
                int[] place = words.place(bits, isChar, shape.order);
                item.word = place[0];
                item.bit = place[1];
            }
            words.occupy(item.word, item.bit, pack || shape.tight() ? bits : wholeWords(bits));
            if (shape.parallel() && item.bit + bits > m.bitsInWord) {
                // @constraint 2.1.2.2/C4
                a.error(item.declaration().span(), "items in a parallel table must not cross word boundaries (2.1.2.2)");
            }
        }
        shape.wordsPerEntry = Math.max(1, words.count());
        shape.entryBits = shape.tight() ? words.usedBits() : shape.wordsPerEntry * m.bitsInWord;
        if (shape.tight() && words.count() > 1) {
            shape.entryBits = words.count() * m.bitsInWord;
        }
        return true;
    }

    /** The bits of all words of an unpacked item of {@code bits} bits: no item shares them (2.1.2.3). */
    private int wholeWords(int bits) {
        return (int) Math.max(1, types.words(bits)) * m.bitsInWord;
    }

    private static boolean packed(TableShape shape, char packing) {
        return packing == 'D' || packing == 'M' || (packing == ' ' && shape.tight());
    }

    /** The entry of a specified table (2.1.2.4). */
    private boolean specified(TableShape shape, Span span) {
        int entrySize = shape.variable ? -1 : shape.entrySize;
        boolean tight = shape.tight();
        int maxEnd = 0;
        if (shape.entryType != null) {
            if (shape.entryType.isError()) {
                return false;
            }
            maxEnd = position(shape.entryType, shape.entryWord, shape.entryBit, shape.entryStarBit, "the entry", span,
                    entrySize, tight, shape.bitsPerEntry, shape.explicitBitsPerEntry);
        } else {
            for (Symbol.TableItem item : shape.items) {
                if (item.type.isError()) {
                    return false;
                }
                if (item.owner != shape) {
                    maxEnd = Math.max(maxEnd, item.word * m.bitsInWord + item.bit + item.bits);
                    continue;
                }
                int end = position(item.type, item.word, item.bit, item.starBit, item.name(),
                        item.declaration().span(), entrySize, tight, shape.bitsPerEntry, shape.explicitBitsPerEntry);
                item.bits = (int) (item.starBit ? types.storageBits(item.type) : types.bitSize(item.type));
                if (item.starBit) {
                    item.bit = 0;
                }
                maxEnd = Math.max(maxEnd, end);
            }
        }
        if (tight) {
            shape.entryBits = maxEnd;
            shape.wordsPerEntry = 1;
        } else {
            shape.wordsPerEntry = shape.variable ? 1 : entrySize > 0 ? entrySize : (int) Math.max(1, types.words(maxEnd));
            shape.entryBits = shape.wordsPerEntry * m.bitsInWord;
        }
        return true;
    }

    /** Checks the position of a specified item; returns the bit after its end, counted from the entry start. */
    private int position(Type type, int word, int bit, boolean star, String name, Span span, int entrySize,
            boolean tight, int bitsPerEntry, boolean explicitBits) {
        long bits = star ? types.storageBits(type) : types.bitSize(type);
        int b = star ? 0 : bit;
        if (word < 0) {
            // @constraint 2.1.2.4/C3
            a.error(span, "the starting-word of " + name + " must be non-negative (2.1.2.4)");
        }
        if (b < 0) {
            // @constraint 2.1.2.4/C6
            a.error(span, "the starting-bit of " + name + " must be non-negative (2.1.2.4)");
            return 0;
        }
        if (tight) {
            if (word != 0) {
                // @constraint 2.1.2.4/C5
                a.error(span, "in a tightly structured table the starting-word must be zero (2.1.2.4)");
            }
            if (explicitBits && b + bits > bitsPerEntry) {
                // @constraint 2.1.2.4/C8
                a.error(span, "the starting-bit plus the bits of " + name + " (" + (b + bits) + ") exceed the"
                        + " bits-per-entry (" + bitsPerEntry + ") (2.1.2.4)");
            }
            return (int) (b + bits);
        }
        if (b >= m.bitsInWord) {
            // @constraint 2.1.2.4/C7
            a.error(span, "the starting-bit of " + name + " must be less than BITSINWORD (" + m.bitsInWord + ")"
                    + " (2.1.2.4)");
            return 0;
        }
        long wordsOccupied = (b + bits + m.bitsInWord - 1) / m.bitsInWord;
        if (entrySize > 0 && word + wordsOccupied > entrySize) {
            // @constraint 2.1.2.4/C4
            a.error(span, "the starting-word of " + name + " plus the words it occupies (" + (word + wordsOccupied)
                    + ") exceed the entry-size (" + entrySize + ") (2.1.2.4)");
        }
        boolean crosses = b + bits > m.bitsInWord;
        if (type instanceof Type.Char) {
            if (crosses && !m.bytePos.contains((long) b)) {
                // @constraint 2.1.2.4/C16 2.1.2.4/C17
                a.error(span, "a character item that crosses a word boundary must start on a byte boundary (BYTEPOS)"
                        + " (2.1.2.4)");
            }
        } else if (bits <= m.bitsInWord && crosses) {
            // @constraint 2.1.2.4/C15
            a.error(span, "the item " + name + " of " + bits + " bits starts at bit " + b + " and crosses a word"
                    + " boundary (2.1.2.4)");
        } else if (bits > m.bitsInWord && b != 0) {
            // @constraint 2.1.2.4/C6
            a.error(span, "the item " + name + " is longer than a word and must start on a word boundary (2.1.2.4)");
        }
        return (int) (word * m.bitsInWord + b + bits);
    }

    /** Whether two items of a specified table share a bit. */
    boolean overlap(Symbol.TableItem x, Symbol.TableItem y) {
        long xs = (long) x.word * m.bitsInWord + x.bit;
        long ys = (long) y.word * m.bitsInWord + y.bit;
        return xs < ys + y.bits && ys < xs + x.bits;
    }

    /** The occupied words of an entry. */
    private final class Words {
        private final List<boolean[]> used = new ArrayList<>();
        private int cursorWord;
        private int cursorBit;

        int count() {
            return used.size();
        }

        int usedBits() {
            int last = 0;
            for (int w = 0; w < used.size(); w++) {
                for (int b = 0; b < m.bitsInWord; b++) {
                    if (used.get(w)[b]) {
                        last = w * m.bitsInWord + b + 1;
                    }
                }
            }
            return last;
        }

        private void ensure(int words) {
            while (used.size() < words) {
                used.add(new boolean[m.bitsInWord]);
            }
        }

        void occupy(int word, int bit, int bits) {
            if (word < 0) {
                return;
            }
            int start = word * m.bitsInWord + bit;
            ensure((start + bits + m.bitsInWord - 1) / m.bitsInWord);
            for (int i = start; i < start + bits; i++) {
                used.get(i / m.bitsInWord)[i % m.bitsInWord] = true;
            }
            int end = start + bits;
            if (end > cursorWord * m.bitsInWord + cursorBit) {
                cursorWord = end / m.bitsInWord;
                cursorBit = end % m.bitsInWord;
            }
        }

        int newWords(int n, boolean order) {
            int w = order && cursorBit > 0 ? cursorWord + 1 : order ? cursorWord : used.size();
            if (!order) {
                w = used.size();
            }
            ensure(w + n);
            return w;
        }

        /** The place {word, bit} of a packed item of {@code bits} bits (2.1.2.3, D packing). */
        int[] place(int bits, boolean isChar, boolean order) {
            if (bits >= m.bitsInWord && !isChar) {
                return new int[] {newWords(1, order), 0};
            }
            int startWord = order ? cursorWord : 0;
            for (int w = startWord; ; w++) {
                ensure(w + 1);
                int from = order && w == cursorWord ? cursorBit : 0;
                for (int b = from; b < m.bitsInWord; b++) {
                    if (isChar && !m.bytePos.contains((long) b)) {
                        continue;
                    }
                    if (!isChar && b + bits > m.bitsInWord) {
                        break;
                    }
                    if (free(w, b, bits)) {
                        return new int[] {w, b};
                    }
                }
            }
        }

        private boolean free(int w, int b, int bits) {
            int start = w * m.bitsInWord + b;
            ensure((start + bits + m.bitsInWord - 1) / m.bitsInWord);
            for (int i = start; i < start + bits; i++) {
                if (used.get(i / m.bitsInWord)[i % m.bitsInWord]) {
                    return false;
                }
            }
            return true;
        }
    }

    // ================================================================== blocks

    /** The size of a block: its components one after the other (2.1.4). */
    void block(BlockShape shape) {
        BlockShape c = shape.contents();
        if (c != shape) {
            shape.words = c.words;
            shape.laidOut = c.laidOut;
            return;
        }
        long words = 0;
        for (Symbol sym : shape.components) {
            if (shape.overlaid.contains(sym)) {
                continue;
            }
            long w = words(sym);
            if (w < 0) {
                return;
            }
            words += w;
        }
        for (long w : shape.overlayWords) {
            if (w < 0) {
                return;
            }
            words += w;
        }
        shape.words = (int) words;
        shape.laidOut = true;
    }

    /** The number of words a data object occupies, or -1 if unknown. */
    long words(Symbol sym) {
        return switch (sym) {
            case Symbol.Item i -> i.type.isError() ? -1 : types.words(types.storageBits(i.type));
            case Symbol.Table t -> tableWords(t.shape);
            case Symbol.Block b -> b.shape.contents().laidOut ? b.shape.contents().words : -1;
            default -> -1;
        };
    }

    private long tableWords(TableShape t) {
        long n = t.entries();
        if (n < 0 || !t.laidOut) {
            return -1;
        }
        if (t.tight()) {
            long perWord = Math.max(1, m.bitsInWord / Math.max(1, t.bitsPerEntry));
            return (n + perWord - 1) / perWord;
        }
        return n * t.wordsPerEntry;
    }

    /** The number of bits a variable actually occupies, for REP (7.0). */
    long occupiedBits(BFormula x) {
        return switch (x) {
            case BFormula.ItemRef i -> types.storageBits(i.item().type);
            case BFormula.TableItemRef i -> {
                TableShape owner = i.item().owner;
                boolean pack = owner.specified || owner.tight() || Types.packing(owner, i.item()) != 'N';
                yield pack ? i.item().bits : types.storageBits(i.item().type);
            }
            case BFormula.TableRef t when t.subscript() == null -> types.tableBits(t.table().shape);
            case BFormula.TableRef t -> t.table().shape.tight() ? t.table().shape.bitsPerEntry
                    : (long) t.table().shape.wordsPerEntry * m.bitsInWord;
            case BFormula.BlockRef b -> (long) b.block().shape.contents().words * m.bitsInWord;
            default -> Math.max(types.bitSize(x.type()), 0);
        };
    }
}
