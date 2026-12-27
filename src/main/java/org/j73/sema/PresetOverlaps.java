package org.j73.sema;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.LongConsumer;
import org.j73.ast.Decl;
import org.j73.sema.bound.BPreset;

/**
 * Checks that presets give no bit two initial values: "An item must not be initialized more than
 * once by initializing another item that overlaps it" (1589C 2.1.6). Data overlaps through
 * overlay-declarations (2.6), within blocks too, and as items of a specified table entry (2.1.2.4).
 */
final class PresetOverlaps {

    private static final String RULE = "; an item must not be initialized more than once by initializing another item"
            + " that overlaps it (2.1.6)";

    private final Analyzer a;
    private final int w;

    /** An overlay-declaration outside blocks. */
    private record Overlay(Decl.Overlay decl, Scope scope) {}

    private final List<Overlay> overlays = new ArrayList<>();
    /** The tables with a preset of their entries and the outermost blocks. */
    private final List<Symbol.Data> data = new ArrayList<>();

    PresetOverlaps(Analyzer analyzer) {
        this.a = analyzer;
        this.w = analyzer.machine.bitsInWord;
    }

    void overlay(Decl.Overlay d, Scope s) {
        overlays.add(new Overlay(d, s));
    }

    void data(Symbol.Data d) {
        data.add(d);
    }

    /** Bits that presets initialize, from {@code start} to before {@code end}, and the object they belong to. */
    private record Range(long start, long end, int owner) {}

    private static final class Ranges {
        final List<Range> list = new ArrayList<>();

        void add(long start, long bits, int owner) {
            if (!list.isEmpty()) {
                Range last = list.getLast();
                if (last.owner == owner && last.end == start) {
                    list.set(list.size() - 1, new Range(last.start, start + bits, owner));
                    return;
                }
            }
            list.add(new Range(start, start + bits, owner));
        }

        /** The pairs of owners that share an initialized bit, each as {lower, higher}. */
        List<int[]> conflicts(int owners) {
            list.sort(Comparator.comparingLong(Range::start).thenComparingInt(Range::owner));
            long[] ends = new long[owners];
            TreeSet<Long> pairs = new TreeSet<>();
            for (Range r : list) {
                for (int o = 0; o < owners; o++) {
                    if (o != r.owner && ends[o] > r.start) {
                        pairs.add((long) Math.min(o, r.owner) * owners + Math.max(o, r.owner));
                    }
                }
                ends[r.owner] = Math.max(ends[r.owner], r.end);
            }
            List<int[]> out = new ArrayList<>();
            for (long p : pairs) {
                out.add(new int[] {(int) (p / owners), (int) (p % owners)});
            }
            return out;
        }
    }

    void check() {
        // overlays with an absolute address can overlap one another (9.5)
        List<Overlay> absolute = new ArrayList<>();
        for (Overlay o : overlays) {
            if (o.scope().overlayAddresses.containsKey(o.decl())) {
                absolute.add(o);
            } else if (o.decl().address() == null) {
                overlays(List.of(o));
            }
        }
        if (!absolute.isEmpty()) {
            overlays(absolute);
        }
        for (Symbol.Data d : data) {
            within(d, null, d);
        }
        overlays.clear();
        data.clear();
    }

    private void overlays(List<Overlay> group) {
        List<Symbol.Data> members = new ArrayList<>();
        List<Overlay> from = new ArrayList<>();
        Ranges ranges = new Ranges();
        for (Overlay o : group) {
            Long address = o.scope().overlayAddresses.get(o.decl());
            long first = address == null ? 0 : address / a.machine.locsInWord;
            Map<Symbol, Long> places = new LinkedHashMap<>();
            if (place(o.decl().expression(), first, o.scope(), places) < 0) {
                return;
            }
            for (Map.Entry<Symbol, Long> e : places.entrySet()) {
                if (e.getKey() instanceof Symbol.Data d) {
                    collect(d, null, e.getValue(), members.size(), ranges);
                    members.add(d);
                    from.add(o);
                }
            }
        }
        for (int[] c : ranges.conflicts(members.size())) {
            // @constraint 2.1.6/C4
            a.error(from.get(c[1]).decl().span(), members.get(c[0]).name() + " and " + members.get(c[1]).name()
                    + " overlap, and both have a preset for the same bits" + RULE);
        }
    }

    /**
     * Gives the names of an overlay-expression their words from word {@code start} (2.6); returns
     * its size, or -1 if a size is unknown.
     */
    private long place(List<List<Decl.OverlayElement>> expr, long start, Scope s, Map<Symbol, Long> places) {
        long size = 0;
        for (List<Decl.OverlayElement> string : expr) {
            long at = start;
            for (Decl.OverlayElement e : string) {
                long words = switch (e) {
                    case Decl.OverlayName n -> {
                        Symbol sym = s.local(n.name().key());
                        if (sym == null) {
                            yield -1;
                        }
                        places.put(sym, at);
                        yield a.layout.words(sym);
                    }
                    case Decl.Spacer sp -> s.spacers.getOrDefault(sp, -1L);
                    case Decl.OverlayGroup g -> place(g.expression(), at, s, places);
                };
                if (words < 0) {
                    return -1;
                }
                at += words;
            }
            size = Math.max(size, at - start);
        }
        return size;
    }

    /** The words of the components of a block from its start, or null if a size is unknown (2.1.4, 2.6). */
    private Map<Symbol, Long> components(BlockShape c) {
        Map<Symbol, Long> places = new HashMap<>();
        long at = 0;
        for (Symbol comp : c.components) {
            if (c.overlaid.contains(comp)) {
                continue;
            }
            places.put(comp, at);
            long words = a.layout.words(comp);
            if (words < 0) {
                return null;
            }
            at += words;
        }
        for (Decl.Overlay d : c.overlayDecls) {
            long words = place(d.expression(), at, c.scope, places);
            if (words < 0) {
                return null;
            }
            at += words;
        }
        return places;
    }

    /** The part of a block preset for component {@code i}, or null. */
    private static BPreset.Option part(Symbol.Block b, BPreset.Option given, int i) {
        List<BPreset.Option> options = given instanceof BPreset.Nested n ? n.options()
                : b.presetValue != null ? b.presetValue.options() : List.of();
        return i < options.size() && !(options.get(i) instanceof BPreset.Omitted) ? options.get(i) : null;
    }

    /**
     * Notes the bits that presets of an object initialize.
     *
     * @param given the preset that the preset of an enclosing block gives the object, or null
     */
    private void collect(Symbol.Data d, BPreset.Option given, long word, int owner, Ranges out) {
        switch (d) {
            case Symbol.Item i -> {
                if (i.presetValue != null || given != null) {
                    out.add(word * w, a.types.storageBits(i.type), owner);
                }
            }
            case Symbol.Table t -> table(t, given, word, (slot, bit, bits) -> out.add(bit, bits, owner));
            case Symbol.Block b -> {
                BlockShape c = b.shape.contents();
                Map<Symbol, Long> places = components(c);
                for (int i = 0; places != null && i < c.components.size(); i++) {
                    if (c.components.get(i) instanceof Symbol.Data x && places.containsKey(x)) {
                        collect(x, part(b, given, i), word + places.get(x), owner, out);
                    }
                }
            }
            default -> {
            }
        }
    }

    private interface Field {
        void at(int slot, long bit, long bits);
    }

    /** Visits the fields of a table that presets initialize; {@code slot} counts the items of an entry. */
    private void table(Symbol.Table t, BPreset.Option given, long word, Field field) {
        TableShape s = t.shape;
        if (a.layout.words(t) < 0) {
            return;
        }
        List<Symbol.TableItem> items = s.entryShape().entryType != null ? List.of() : s.entryShape().items;
        List<BPreset.Option> options = given instanceof BPreset.Nested n ? n.options()
                : t.presetValue != null ? t.presetValue.options() : null;
        if (options != null) {
            int slots = Math.max(1, items.size());
            new Walk(s, slots, p -> field(s, items, word, p / slots, (int) (p % slots), field)).options(options);
        }
        for (int slot = 0; slot < items.size(); slot++) {
            int k = slot;
            if (items.get(slot).presetValue != null && items.get(slot).table == t) {
                new Walk(s, 1, p -> field(s, items, word, p, k, field)).options(items.get(slot).presetValue.options());
            }
        }
    }

    private void field(TableShape s, List<Symbol.TableItem> items, long word, long entry, int slot, Field field) {
        TableShape e = s.entryShape();
        boolean unnamed = items.isEmpty();
        int itemWord = unnamed ? e.specified ? e.entryWord : 0 : items.get(slot).word;
        int itemBit = unnamed ? e.specified && !e.entryStarBit ? e.entryBit : 0 : items.get(slot).bit;
        long bits = unnamed ? a.types.entryWidth(s) : a.types.itemWidth(items.get(slot));
        long bit;
        if (s.parallel()) {
            bit = (word + itemWord * Math.max(s.entries(), 1) + entry) * w + itemBit;
        } else if (s.tight()) {
            long perWord = Math.max(1, w / Math.max(1, s.bitsPerEntry));
            bit = (word + entry / perWord + itemWord) * w + entry % perWord * s.bitsPerEntry + itemBit;
        } else {
            bit = (word + entry * Math.max(1, s.wordsPerEntry) + itemWord) * w + itemBit;
        }
        field.at(slot, bit, bits);
    }

    /** Visits the positions of a table preset that have a value (2.1.6). */
    private static final class Walk {
        private final TableShape s;
        private final int slots;
        private final LongConsumer value;
        private long position;

        Walk(TableShape s, int slots, LongConsumer value) {
            this.s = s;
            this.slots = slots;
            this.value = value;
        }

        void options(List<BPreset.Option> options) {
            for (BPreset.Option o : options) {
                option(o);
            }
        }

        private void option(BPreset.Option o) {
            switch (o) {
                case BPreset.Omitted x -> position++;
                case BPreset.Item x -> value.accept(position++);
                case BPreset.Repetition r -> {
                    for (long i = 0; i < r.count(); i++) {
                        options(r.options());
                    }
                }
                case BPreset.Positioned p -> {
                    long k = 0;
                    for (int i = 0; i < p.indexes().size() && i < s.dims.size(); i++) {
                        Dim d = s.dims.get(i);
                        k = k * Math.max(d.count(), 1) + Dim.ordinal(p.indexes().get(i)) - Dim.ordinal(d.lower());
                    }
                    position = k * slots;
                    option(p.option());
                }
                case BPreset.Nested x -> {
                }
            }
        }
    }

    /** Checks the components of a block, or the items of the entries of a table, against one another. */
    private void within(Symbol.Data d, BPreset.Option given, Symbol.Data declared) {
        Ranges ranges = new Ranges();
        List<? extends Symbol> parts;
        switch (d) {
            case Symbol.Table t -> {
                TableShape e = t.shape.entryShape();
                if (!e.specified || e.entryType != null || given == null && t.presetValue == null) {
                    return;
                }
                parts = e.items;
                table(t, given, 0, (slot, bit, bits) -> ranges.add(bit, bits, slot));
            }
            case Symbol.Block b -> {
                BlockShape c = b.shape.contents();
                parts = c.components;
                Map<Symbol, Long> places = components(c);
                for (int i = 0; places != null && i < c.components.size(); i++) {
                    if (c.components.get(i) instanceof Symbol.Data x && places.containsKey(x)) {
                        collect(x, part(b, given, i), places.get(x), i, ranges);
                        within(x, part(b, given, i), declared);
                    }
                }
            }
            default -> {
                return;
            }
        }
        for (int[] c : ranges.conflicts(parts.size())) {
            // @constraint 2.1.6/C4
            a.error(declared.declaration().span(), parts.get(c[0]).name() + " and " + parts.get(c[1]).name() + " of "
                    + d.name() + " overlap, and both have a preset for the same bits" + RULE);
        }
    }
}
