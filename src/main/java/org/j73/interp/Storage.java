package org.j73.interp;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.j73.ast.Decl;
import org.j73.rt.Memory;
import org.j73.sema.BlockShape;
import org.j73.sema.Dim;
import org.j73.sema.Machine;
import org.j73.sema.Scope;
import org.j73.sema.Symbol;
import org.j73.sema.TableShape;
import org.j73.sema.Type;
import org.j73.sema.Types;
import org.j73.sema.Value;
import org.j73.sema.bound.BPreset;

/**
 * The allocation of data objects (1589C 2.1.2-2.1.5, 2.6): static data in the static area, the
 * automatic data of a routine in its frame, the components of blocks one after another followed
 * by the overlay-declarations of the block, and the places of table entries and table items.
 *
 * <p>Static data is allocated, and preset, when the program first refers to it; since presets are
 * known at compile time, this cannot be told from allocation at the start of the program.
 */
final class Storage {

    /** The automatic data of a routine: word offsets in its frame, the frame size, the result slot. */
    record RoutineLayout(Map<Symbol, Long> offsets, long words, long resultOffset) {}

    private final Interpreter in;
    private final Memory mem;
    private final Machine m;
    private final Types types;
    private final int w;
    private final Map<Object, Long> statics = new HashMap<>();
    private final Map<BlockShape, Map<Symbol, Long>> blockOffsets = new HashMap<>();
    private final Map<Scope, Map<Symbol, long[]>> scopeOverlays = new HashMap<>();
    private final Map<Object, RoutineLayout> routineLayouts = new HashMap<>();
    private final Map<Object, Long> codeAddresses = new HashMap<>();

    Storage(Interpreter in) {
        this.in = in;
        this.mem = in.mem;
        this.m = in.m;
        this.types = in.types;
        this.w = m.bitsInWord;
    }

    // ================================================================== sizes

    /** The number of words a data object occupies. */
    long words(Symbol sym) {
        return switch (sym) {
            case Symbol.Item i -> Math.max(1, types.words(types.storageBits(i.type)));
            case Symbol.Table t -> Math.max(1, tableWords(t.shape, counts(t.shape)));
            case Symbol.Block b -> Math.max(1, blockWords(b.shape.contents()));
            default -> 0;
        };
    }

    /** The entry counts of the dimensions of a table (-1 for a * dimension). */
    static long[] counts(TableShape shape) {
        long[] c = new long[shape.dims.size()];
        for (int i = 0; i < c.length; i++) {
            c[i] = shape.dims.get(i).count();
        }
        return c;
    }

    static long entries(long[] counts) {
        long n = 1;
        for (long c : counts) {
            n *= c;
        }
        return n;
    }

    static int wordsPerEntry(TableShape s) {
        return s.wordsPerEntry > 0 ? s.wordsPerEntry : Math.max(1, s.entryShape().wordsPerEntry);
    }

    /** The number of words of a table with the given entry counts (2.1.2.2). */
    long tableWords(TableShape s, long[] counts) {
        long n = entries(counts);
        if (n < 0) {
            throw new RuntimeError(null, "the table " + s.name + " has * dimensions; its size is not known");
        }
        if (s.tight()) {
            long perWord = Math.max(1, w / Math.max(1, s.bitsPerEntry));
            return (n + perWord - 1) / perWord;
        }
        return n * wordsPerEntry(s);
    }

    /** The number of bits of a table (REP and assignment of a whole table). */
    long tableBits(TableShape s, long[] counts) {
        if (!s.dimensioned()) {
            TableShape e = s.entryShape();
            if (e.entryType != null && !s.tight()) {
                return entryWidth(s);
            }
            return s.tight() ? s.bitsPerEntry : (long) wordsPerEntry(s) * w;
        }
        if (s.tight()) {
            long n = entries(counts);
            int perWord = Math.max(1, w / Math.max(1, s.bitsPerEntry));
            long full = (n - 1) / perWord;
            long last = n - full * perWord;
            return full * w + last * s.bitsPerEntry;
        }
        return tableWords(s, counts) * w;
    }

    long blockWords(BlockShape contents) {
        Map<Symbol, Long> offsets = blockOffsets(contents);
        return offsets.getOrDefault(null, 0L);
    }

    // ================================================================== blocks and overlays (2.1.4, 2.6)

    /**
     * The word offsets of the components of a block shape (the shape that declares them); the entry
     * with key null holds the size of the block.
     */
    Map<Symbol, Long> blockOffsets(BlockShape shape) {
        Map<Symbol, Long> known = blockOffsets.get(shape);
        if (known != null) {
            return known;
        }
        BlockShape c = shape.contents();
        Map<Symbol, Long> offsets = new HashMap<>();
        long at = 0;
        for (Symbol comp : c.components) {
            if (c.overlaid.contains(comp)) {
                continue;
            }
            offsets.put(comp, at);
            at += words(comp);
        }
        for (Decl.Overlay d : c.overlayDecls) {
            at += overlay(d.expression(), at, c.scope, offsets);
        }
        offsets.put(null, at);
        blockOffsets.put(shape, offsets);
        if (c != shape) {
            blockOffsets.put(c, offsets);
        }
        return offsets;
    }

    /** Places the names of an overlay-expression from word {@code start}; returns its size (2.6). */
    private long overlay(List<List<Decl.OverlayElement>> expr, long start, Scope scope, Map<Symbol, Long> offsets) {
        long size = 0;
        for (List<Decl.OverlayElement> string : expr) {
            long pos = start;
            for (Decl.OverlayElement e : string) {
                switch (e) {
                    case Decl.OverlayName n -> {
                        Symbol sym = scope.local(n.name().key());
                        offsets.put(sym, pos);
                        pos += words(sym);
                    }
                    case Decl.Spacer sp -> pos += scope.spacers.getOrDefault(sp, 0L);
                    case Decl.OverlayGroup g -> pos += overlay(g.expression(), pos, scope, offsets);
                }
            }
            size = Math.max(size, pos - start);
        }
        return size;
    }

    /** The word offset of a component within the block shape that declares it. */
    long componentOffset(Symbol.Data comp) {
        Long off = blockOffsets(comp.block).get(comp);
        if (off == null) {
            throw new IllegalStateException("no offset for " + comp.name() + " in block " + comp.block.name());
        }
        return off;
    }

    /** The word offset of a block shape within the outermost block type that contains it. */
    long offsetInType(BlockShape s) {
        if (s.isType || s.symbol == null) {
            return 0;
        }
        return offsetInType(s.enclosing) + componentOffset(s.symbol);
    }

    /**
     * The overlay-declarations of a scope outside blocks: for each name, the index of its
     * overlay-declaration and its word offset in it; the key null maps to the sizes.
     */
    Map<Symbol, long[]> scopeOverlays(Scope s) {
        Map<Symbol, long[]> known = scopeOverlays.get(s);
        if (known != null) {
            return known;
        }
        Map<Symbol, long[]> result = new HashMap<>();
        long[] sizes = new long[s.overlays.size()];
        for (int i = 0; i < s.overlays.size(); i++) {
            Decl.Overlay d = s.overlays.get(i);
            Map<Symbol, Long> offsets = new LinkedHashMap<>();
            sizes[i] = overlay(d.expression(), 0, s, offsets);
            for (Map.Entry<Symbol, Long> e : offsets.entrySet()) {
                result.put(e.getKey(), new long[] {i, e.getValue()});
            }
        }
        result.put(null, sizes);
        scopeOverlays.put(s, result);
        return result;
    }

    // ================================================================== static data

    private static Object key(Symbol.Data d) {
        return d.def || d.ref ? "EXT " + d.key() : d;
    }

    /** The first word of a static data object, allocating and presetting it on first use. */
    long staticWord(Symbol.Data d0) {
        Object k = key(d0);
        Long known = statics.get(k);
        if (known != null) {
            return known;
        }
        Symbol.Data d = d0.ref ? in.program.definition(d0) : d0;
        Scope s = d.scope();
        Map<Symbol, long[]> ov = s == null ? Map.of() : scopeOverlays(s);
        long[] place = ov.get(d);
        if (place != null) {
            int index = (int) place[0];
            if (s.overlayAddresses.containsKey(s.overlays.get(index))) {
                throw new IllegalStateException("the overlay-declaration of " + d.name() + " has an absolute address,"
                        + " but its region was not reserved");
            }
            long first = mem.allocateStatic(ov.get(null)[index]);
            placeOverlay(ov, index, first);
            presetOverlay(ov, index, first);
            return statics.get(k);
        }
        long first = mem.allocateStatic(words(d));
        if (d.zeroed) {
            // !INITIALIZE: all zero bits, then the presets of the object and its components (9.10)
            mem.clear(first, words(d));
        }
        statics.put(k, first);
        if (d0 != d) {
            statics.put(key(d), first);
        }
        preset(d, first);
        return first;
    }

    /** Gives the names of an overlay-declaration their places from word {@code first}, clearing it for !INITIALIZE. */
    private void placeOverlay(Map<Symbol, long[]> ov, int index, long first) {
        long size = ov.get(null)[index];
        for (Map.Entry<Symbol, long[]> e : ov.entrySet()) {
            if (e.getKey() instanceof Symbol.Data x && e.getValue()[0] == index) {
                statics.put(key(x), first + e.getValue()[1]);
                if (x.zeroed) {
                    mem.clear(first, size);
                }
            }
        }
    }

    private void presetOverlay(Map<Symbol, long[]> ov, int index, long first) {
        for (Map.Entry<Symbol, long[]> e : ov.entrySet()) {
            if (e.getKey() instanceof Symbol.Data x && e.getValue()[0] == index) {
                preset(x, first + e.getValue()[1]);
            }
        }
    }

    private boolean reserved;

    /**
     * Places the overlay-declarations with an absolute address (2.6), before any other static data
     * is allocated: this implementation takes the overlay-address as the value of LOC for the first
     * word of the overlay. All regions are reserved first, then cleared for !INITIALIZE, then
     * preset, so that a later preset is never lost to an overlapping region. Unlike other static
     * data they are preset when the program starts, not when it first refers to them, because data
     * at an absolute address may be reached in other ways too (9.5).
     */
    void reserveAbsolute() {
        if (reserved) {
            return;
        }
        reserved = true;
        List<AbsolutePlace> places = absolutePlaces();
        for (AbsolutePlace p : places) {
            mem.reserve(p.first(), p.words());
        }
        for (AbsolutePlace p : places) {
            placeOverlay(p.overlays(), p.index(), p.first());
        }
        for (AbsolutePlace p : places) {
            presetOverlay(p.overlays(), p.index(), p.first());
        }
    }

    /**
     * An overlay-declaration with an absolute address: the places of its scope's overlays, its
     * number among them, its first word and its number of words.
     */
    record AbsolutePlace(Map<Symbol, long[]> overlays, int index, long first, long words) {}

    /** The overlay-declarations with an absolute address of the program, in the order of the text. */
    List<AbsolutePlace> absolutePlaces() {
        List<AbsolutePlace> out = new java.util.ArrayList<>();
        for (Scope s : in.program.scopes) {
            if (s.overlayAddresses.isEmpty()) {
                continue;
            }
            Map<Symbol, long[]> ov = scopeOverlays(s);
            for (int i = 0; i < s.overlays.size(); i++) {
                Long address = s.overlayAddresses.get(s.overlays.get(i));
                if (address != null) {
                    out.add(new AbsolutePlace(ov, i, address / m.locsInWord, ov.get(null)[i]));
                }
            }
        }
        return out;
    }

    /** A word whose address stands for a statement or subroutine (LOC, 6.3.1). */
    long codeWord(Object target) {
        return codeAddresses.computeIfAbsent(target, t -> mem.allocateStatic(1));
    }

    // ================================================================== routines

    /** The layout of the automatic data of a subroutine (null: the program body or a fragment). */
    RoutineLayout layout(Symbol.Subroutine sub, Scope scope) {
        Object k = sub != null ? sub : scope;
        RoutineLayout known = routineLayouts.get(k);
        if (known != null) {
            return known;
        }
        Map<Symbol, Long> offsets = new HashMap<>();
        long at = 0;
        if (scope != null && scope.kind == Scope.Kind.SUBROUTINE) {
            Map<Symbol, long[]> ov = scopeOverlays(scope);
            long[] sizes = ov.get(null);
            long[] starts = new long[sizes.length];
            for (int i = 0; i < sizes.length; i++) {
                int index = i;
                boolean automatic = ov.entrySet().stream().anyMatch(e -> e.getKey() instanceof Symbol.Data x
                        && e.getValue()[0] == index && x.alloc == Symbol.Alloc.AUTOMATIC);
                if (automatic) {
                    starts[i] = at;
                    at += sizes[i];
                }
            }
            for (Map.Entry<Symbol, long[]> e : ov.entrySet()) {
                if (e.getKey() instanceof Symbol.Data x && x.alloc == Symbol.Alloc.AUTOMATIC) {
                    offsets.put(x, starts[(int) e.getValue()[0]] + e.getValue()[1]);
                }
            }
            for (Symbol sym : scope.symbols()) {
                if (sym.scope() != scope || !(sym instanceof Symbol.Data d) || d.block != null
                        || offsets.containsKey(d)) {
                    continue;
                }
                // an item bound by reference still gets a slot: an actual parameter that cannot be
                // passed by reference is passed through a temporary (3.3, BYREF)
                boolean slot = d.formal() ? valueBound(sub, d) || d instanceof Symbol.Item
                        : d.alloc == Symbol.Alloc.AUTOMATIC;
                if (slot) {
                    offsets.put(d, at);
                    at += d instanceof Symbol.Table t && t.shape.starDimensions() ? 0 : words(d);
                }
            }
        }
        long result = -1;
        if (sub != null && sub.function) {
            result = at;
            at += Math.max(1, types.words(types.storageBits(sub.result)));
        }
        RoutineLayout layout = new RoutineLayout(offsets, at, result);
        routineLayouts.put(k, layout);
        return layout;
    }

    /** The binding of a formal parameter (3.3). */
    static String binding(Symbol.Subroutine sub, Symbol formal) {
        for (Symbol.Subroutine.Param p : sub.inputs) {
            if (p.symbol == formal) {
                return p.binding;
            }
        }
        for (Symbol.Subroutine.Param p : sub.outputs) {
            if (p.symbol == formal) {
                return p.binding;
            }
        }
        return null;
    }

    /**
     * Whether a formal data parameter has storage of its own (value, value-result or result
     * binding) rather than denoting the actual parameter (reference binding), by the standard rules
     * of 3.3: reference binding for tables and blocks unless BYVAL is given, value or value-result
     * binding for items unless BYREF is given.
     */
    static boolean valueBound(Symbol.Subroutine sub, Symbol.Data formal) {
        String b = binding(sub, formal);
        if (formal instanceof Symbol.Item) {
            return !"BYREF".equals(b);
        }
        return "BYVAL".equals(b) || "BYRES".equals(b);
    }

    // ================================================================== tables

    /** The width of the unnamed item of a table entry (2.1.2.3, 2.1.2.4). */
    long entryWidth(TableShape s) {
        TableShape e = s.entryShape();
        if (e.specified) {
            return e.entryStarBit ? types.storageBits(e.entryType) : types.bitSize(e.entryType);
        }
        return e.entryBits > 0 ? e.entryBits : types.storageBits(e.entryType);
    }

    /** The width of a table item in its entry. */
    long itemWidth(Symbol.TableItem item) {
        TableShape owner = item.owner;
        boolean packed = owner.specified || owner.tight() || Types.packing(owner, item) != 'N';
        return packed ? item.bits : types.storageBits(item.type);
    }

    /**
     * The linear entry number of a subscript (row-major order, 2.1.6), checking the bounds (6.1).
     *
     * @param counts the entry counts of the dimensions (from the actual table for * dimensions)
     */
    long entryNumber(TableShape s, long[] counts, List<Value> index) {
        long k = 0;
        for (int i = 0; i < index.size(); i++) {
            Dim d = s.dims.get(i);
            long lower = d.star() ? 0 : Dim.ordinal(d.lower());
            long upper = d.star() ? counts[i] - 1 : Dim.ordinal(d.upper());
            long v = Dim.ordinal(index.get(i));
            if (v < lower || v > upper) {
                // @constraint 6.1/C7
                throw new RuntimeError("6.1/C7", "the index " + index.get(i) + " is outside the bounds " + (d.star()
                        ? "0:" + upper : d.toString()) + (index.size() > 1 ? " of dimension " + i + " (counted from"
                        + " 0)" : "") + " of " + s.name + " (6.1)");
            }
            k = k * counts[i] + (v - lower);
        }
        return k;
    }

    /** The bit address of entry {@code k} of a serial or tight table at word {@code base}. */
    long entryBit(TableShape s, long base, long k) {
        if (s.tight()) {
            long perWord = Math.max(1, w / Math.max(1, s.bitsPerEntry));
            return (base + k / perWord) * w + (k % perWord) * s.bitsPerEntry;
        }
        return (base + k * wordsPerEntry(s)) * w;
    }

    /** The place of an item of entry {@code k} of a table at word {@code base} with {@code n} entries. */
    Place itemPlace(TableShape s, long base, long k, long n, Symbol.TableItem item) {
        long width = itemWidth(item);
        long bit;
        if (s.parallel()) {
            bit = (base + item.word * Math.max(n, 1) + k) * w + item.bit;
        } else {
            bit = entryBit(s, base, k) + (long) item.word * w + item.bit;
        }
        return new Place(bit, width, item.type, item.rounding);
    }

    /** The place of entry {@code k} of a table: its unnamed item, or the entry as a table. */
    Place entryPlace(TableShape s, long base, long k, long n, Type entryType) {
        TableShape e = s.entryShape();
        if (e.entryType != null) {
            long width = entryWidth(s);
            long bit;
            if (s.parallel()) {
                bit = (base + k) * w;
            } else {
                bit = entryBit(s, base, k);
                if (e.specified) {
                    bit += (long) e.entryWord * w + (e.entryStarBit ? 0 : e.entryBit);
                }
            }
            return new Place(bit, width, e.entryType, e.entryRounding);
        }
        if (s.parallel() && wordsPerEntry(s) > 1) {
            throw new RuntimeError(null, "an entry of the parallel table " + s.name + " does not occupy consecutive"
                    + " words; this implementation cannot treat it as a whole");
        }
        long width = s.tight() ? s.bitsPerEntry : (long) wordsPerEntry(s) * w;
        long bit = s.parallel() ? (base + k) * w : entryBit(s, base, k);
        return new Place(bit, width, entryType, ' ');
    }

    // ================================================================== presets (2.1.6)

    private void preset(Symbol.Data d, long word) {
        switch (d) {
            case Symbol.Item i -> {
                if (i.presetValue != null) {
                    in.store(new Place(word * w, types.storageBits(i.type), i.type, i.rounding),
                            in.eval(i.presetValue, null));
                }
            }
            case Symbol.Table t -> presetTable(t, word);
            case Symbol.Block b -> presetBlock(b, word);
            default -> {
            }
        }
    }

    private void presetTable(Symbol.Table t, long word) {
        TableShape s = t.shape;
        long[] c = counts(s);
        long n = entries(c);
        TableShape e = s.entryShape();
        if (t.presetValue != null) {
            List<Symbol.TableItem> slots = e.entryType != null ? null : e.items;
            new TablePreset(s, word, n, slots).apply(t.presetValue.options());
        }
        for (Symbol.TableItem item : e.items) {
            if (item.presetValue != null && item.table == t) {
                new TablePreset(s, word, n, List.of(item)).apply(item.presetValue.options());
            }
        }
    }

    private void presetBlock(Symbol.Block b, long word) {
        BlockShape c = b.shape.contents();
        Map<Symbol, Long> offsets = blockOffsets(c);
        if (b.shape.describedBy == null) {
            for (Symbol comp : c.components) {
                if (comp instanceof Symbol.Data x) {
                    preset(x, word + offsets.get(comp));
                }
            }
        }
        if (b.presetValue != null) {
            presetComponents(c, word, b.presetValue.options());
        }
    }

    private void presetComponents(BlockShape c, long word, List<BPreset.Option> options) {
        Map<Symbol, Long> offsets = blockOffsets(c);
        for (int i = 0; i < options.size() && i < c.components.size(); i++) {
            Symbol comp = c.components.get(i);
            long at = word + offsets.get(comp);
            switch (options.get(i)) {
                case BPreset.Item v when comp instanceof Symbol.Item item -> in.store(new Place(at * w,
                        types.storageBits(item.type), item.type, item.rounding), in.eval(v.value(), null));
                case BPreset.Nested nested when comp instanceof Symbol.Table t -> {
                    TableShape e = t.shape.entryShape();
                    new TablePreset(t.shape, at, entries(counts(t.shape)), e.entryType != null ? null : e.items)
                            .apply(nested.options());
                }
                case BPreset.Nested nested when comp instanceof Symbol.Block nb ->
                        presetComponents(nb.shape.contents(), at, nested.options());
                default -> {
                }
            }
        }
    }

    /** Walks a table preset: values for the slots (items, or the unnamed item) of entry after entry. */
    private final class TablePreset {
        final TableShape s;
        final long base;
        final long n;
        final List<Symbol.TableItem> slots;
        long position;

        TablePreset(TableShape s, long base, long n, List<Symbol.TableItem> slots) {
            this.s = s;
            this.base = base;
            this.n = n;
            this.slots = slots;
        }

        int slotCount() {
            return slots == null ? 1 : Math.max(1, slots.size());
        }

        void apply(List<BPreset.Option> options) {
            for (BPreset.Option o : options) {
                option(o);
            }
        }

        void option(BPreset.Option o) {
            switch (o) {
                case BPreset.Omitted x -> position++;
                case BPreset.Item v -> {
                    long k = position / slotCount();
                    int slot = (int) (position % slotCount());
                    Place p = slots == null ? entryPlace(s, base, k, n, null) : itemPlace(s, base, k, n, slots.get(slot));
                    in.store(p, in.eval(v.value(), null));
                    position++;
                }
                case BPreset.Repetition r -> {
                    for (long i = 0; i < r.count(); i++) {
                        apply(r.options());
                    }
                }
                case BPreset.Positioned pos -> {
                    long k = 0;
                    for (int i = 0; i < pos.indexes().size(); i++) {
                        Dim d = s.dims.get(i);
                        k = k * Math.max(d.count(), 1) + (Dim.ordinal(pos.indexes().get(i)) - Dim.ordinal(d.lower()));
                    }
                    position = k * slotCount();
                    option(pos.option());
                }
                case BPreset.Nested x -> {
                }
            }
        }
    }
}
