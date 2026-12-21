package org.j73.interp;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.j73.sema.BlockShape;
import org.j73.sema.Scope;
import org.j73.sema.Symbol;
import org.j73.sema.TableShape;
import org.j73.sema.bound.BModule;
import org.j73.sema.bound.BRoutine;
import org.j73.spi.Profile;

/**
 * The interpreter's storage layout, for a compiler that keeps some data in a word memory as the
 * interpreter does: the places of items in entries and blocks, the sizes of data objects, and the
 * static data it asks for, allocated and preset in an image of the memory.
 */
public final class StaticStorage {

    private final Interpreter in;

    public StaticStorage(Profile profile, List<BModule> modules, BRoutine fragment) {
        this.in = new Interpreter(profile, new Program(modules, fragment), () -> "", List.of(), null,
                new StringBuilder(), new StringBuilder(), Long.MAX_VALUE / 4);
        in.storage.reserveAbsolute();
    }

    /** The first word of a static data object (or of a component of a static block), allocated and preset. */
    public long dataWord(Symbol.Data d) {
        try {
            return in.dataWord(d, null, null);
        } catch (RuntimeError e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }

    public long words(Symbol sym) {
        return in.storage.words(sym);
    }

    public long itemWidth(Symbol.TableItem item) {
        return in.storage.itemWidth(item);
    }

    public long entryWidth(TableShape s) {
        return in.storage.entryWidth(s);
    }

    public int wordsPerEntry(TableShape s) {
        return Storage.wordsPerEntry(s);
    }

    public long tableBits(TableShape s) {
        return in.storage.tableBits(s, Storage.counts(s));
    }

    public long blockWords(BlockShape contents) {
        return in.storage.blockWords(contents);
    }

    public long offsetInType(BlockShape s) {
        return in.storage.offsetInType(s);
    }

    public long componentOffset(Symbol.Data d) {
        return in.storage.componentOffset(d);
    }

    /** The data objects that the overlay-declarations of a scope (outside blocks) name. */
    public Set<Symbol> overlayMembers(Scope s) {
        Set<Symbol> out = new HashSet<>(in.storage.scopeOverlays(s).keySet());
        out.remove(null);
        return out;
    }

    /**
     * The places of the data objects that the overlay-declarations of a scope (outside blocks) name:
     * for each object the number of its overlay-declaration and its word offset in it; the key null
     * gives the number of words of each overlay-declaration.
     */
    public Map<Symbol, long[]> overlayPlaces(Scope s) {
        return new HashMap<>(in.storage.scopeOverlays(s));
    }

    /**
     * The regions of the overlay-declarations with an absolute address (2.6), each the first word
     * followed by the contents of its words after the presets.
     */
    public List<long[]> absoluteRegions() {
        List<long[]> out = new java.util.ArrayList<>();
        int w = in.m.bitsInWord;
        for (Storage.AbsolutePlace p : in.storage.absolutePlaces()) {
            long[] r = new long[(int) p.words() + 1];
            r[0] = p.first();
            for (int i = 0; i < p.words(); i++) {
                r[i + 1] = in.mem.get((p.first() + i) * w, w);
            }
            out.add(r);
        }
        return out;
    }

    /** The first word after the static data allocated so far. */
    public long top() {
        return in.mem.staticTop();
    }

    /** The contents of the words from word 1 to {@link #top()}, as {@code Tables.encode} writes them. */
    public long[] image() {
        long n = top() - 1;
        long[] ws = new long[(int) n];
        int w = in.m.bitsInWord;
        for (int i = 0; i < n; i++) {
            ws[i] = in.mem.get((1L + i) * w, w);
        }
        return ws;
    }
}
