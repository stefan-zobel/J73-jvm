package org.j73.sema;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.j73.ast.Decl;
import org.j73.ast.Name;

/** Checks overlay-declarations (1589C 2.6). */
final class Overlays {

    private final Analyzer a;
    /** The data objects that an overlay-declaration of the current analysis has placed. */
    private final Set<Symbol> placed = new HashSet<>();

    Overlays(Analyzer analyzer) {
        this.a = analyzer;
    }

    void overlay(Decl.Overlay d, Scope s, Declarations.Ctx ctx) {
        BlockShape block = ctx.block();
        if (block != null && d.address() != null) {
            // @constraint 2.6/C4
            a.error(d.address().span(), "an overlay-declaration within a block must not include an absolute address"
                    + " (2.6)");
        }
        if (block != null && block.order) {
            // @constraint 2.6/C5 9.11/C1
            a.error(d.span(), "a block affected by an !ORDER directive cannot contain an overlay-declaration (2.6, 9.11)");
        }
        BigInteger address = null;
        if (d.address() != null) {
            address = a.formulas.compileTimeInteger(d.address(), s, "the overlay-address");
        }
        List<Name> names = new ArrayList<>();
        elements(d.expression(), names, s);
        List<Symbol> members = new ArrayList<>();
        if (block != null) {
            block.overlayDecls.add(d);
            block.scope = s;
        } else {
            s.overlays.add(d);
            a.presetOverlaps.overlay(d, s);
        }
        if (block != null) {
            long words = words(d.expression(), s);
            if (words >= 0) {
                block.overlayWords.add(words);
            } else {
                block.overlayWords.add(-1L);
            }
            for (Name n : names) {
                if (s.local(n.key()) instanceof Symbol.Data data && data.block == block) {
                    block.overlaid.add(data);
                }
            }
        }
        Set<String> seen = new HashSet<>();
        Symbol.Alloc alloc = null;
        for (Name n : names) {
            Symbol sym = s.local(n.key());
            if (sym == null) {
                Symbol outer = s.lookup(n.key());
                // @constraint 2.6/C6
                a.error(n.span(), n.text() + (outer == null ? " is not declared" : " is not declared in the scope of the"
                        + " overlay-declaration") + "; the declarations of all data names in an overlay-declaration"
                        + " must precede it in the same scope (2.6)");
                continue;
            }
            a.noteUse(sym, n);
            if (!(sym instanceof Symbol.Data data) || sym instanceof Symbol.Item i && i.constant
                    || sym instanceof Symbol.Table t && t.constant) {
                a.error(n.span(), n.text() + " is " + Declarations.article(sym.kind()) + "; an overlay-declaration names"
                        + " items, tables and blocks, not constants (2.6)");
                continue;
            }
            if (data.formal()) {
                // @constraint 2.6/C8 3.3/C3
                a.error(n.span(), "the formal parameter " + n.text() + " cannot be used in an overlay-declaration (2.6,"
                        + " 3.3)");
                continue;
            }
            if (block != null && data.block != block) {
                // @constraint 2.6/C2
                a.error(n.span(), "an overlay-declaration within a block must not reference data names declared outside"
                        + " the block or within nested blocks (2.6)");
            } else if (block == null && data.block != null) {
                // @constraint 2.6/C3
                a.error(n.span(), "an overlay-declaration outside a block must not reference data names declared within"
                        + " a block (2.6)");
            }
            if (!seen.add(n.key()) || !placed.add(sym)) {
                // @constraint 2.6/C7
                a.error(n.span(), "overlay-declarations specify more than one physical location for " + n.text()
                        + " (2.6)");
            }
            if (alloc == null) {
                alloc = data.alloc;
            } else if (alloc != data.alloc) {
                // @constraint 2.6/C1
                a.error(n.span(), "all data objects of an overlay-declaration must have the same allocation permanence"
                        + " (2.6)");
            }
            if (d.address() != null && data.alloc != Symbol.Alloc.STATIC) {
                // @constraint 2.6/C9
                a.error(n.span(), "with an overlay-address, all data names must have STATIC allocation (2.6)");
            }
            if (d.address() != null && data.ref) {
                a.error(n.span(), n.text() + " is declared by a REF specification; this implementation places at an"
                        + " absolute address only data that the module itself allocates, so the overlay-declaration"
                        + " belongs with the DEF specification of " + n.text() + " (2.6)");
            }
            members.add(sym);
        }
        if (address != null && block == null) {
            absolute(d, s, address, members);
        }
    }

    /** An overlay-declaration with an absolute address: its first word and its size in words. */
    private record Absolute(Decl.Overlay decl, long first, long words, List<Symbol> members) {}

    /** The overlay-declarations with an absolute address of the current analysis. */
    private final List<Absolute> absolutes = new ArrayList<>();
    /** The pairs of data names that interference-directives relate (9.5), in both orders. */
    private final Set<List<Symbol>> interferences = new HashSet<>();

    /**
     * Checks an overlay-address against the rules of this implementation, which takes it as the
     * value of LOC for the first word of the overlay (2.6: "The meaning of an overlay-address is
     * implementation-dependent and machine dependent"), and records it.
     */
    private void absolute(Decl.Overlay d, Scope s, BigInteger address, List<Symbol> members) {
        Machine m = a.machine;
        BigInteger locs = BigInteger.valueOf(m.locsInWord);
        if (address.signum() <= 0 || address.mod(locs).signum() != 0) {
            a.error(d.address().span(), "the overlay-address " + address + " must be a positive multiple of LOCSINWORD ("
                    + m.locsInWord + "): this implementation takes it as the value of LOC for the first word of the"
                    + " overlay, and 0 is NULL (2.6, 6.3.1)");
            return;
        }
        long total = m.storageWords();
        BigInteger first = address.divide(locs);
        long words = Math.max(0, words(d.expression(), s));
        if (first.add(BigInteger.valueOf(words)).compareTo(BigInteger.valueOf(total)) > 0) {
            a.error(d.address().span(), "the overlay at address " + address + " lies beyond the storage of this"
                    + " implementation, which has " + total + " words (2.6)");
            return;
        }
        long w = first.longValue();
        long half = total / 2;
        if (w < half && w + words > half) {
            a.error(d.address().span(), "the overlay at address " + address + " must not extend across word " + half
                    + ", where this implementation divides the static data from the stack (2.6)");
            return;
        }
        s.overlayAddresses.put(d, address.longValue());
        absolutes.add(new Absolute(d, w, words, List.copyOf(members)));
    }

    /** Records that an interference-directive relates two data names (9.5). */
    void interference(Symbol left, Symbol right) {
        if (left != null && right != null) {
            interferences.add(List.of(left, right));
            interferences.add(List.of(right, left));
        }
    }

    /**
     * Warns about absolute overlays that overlap one another without an interference-directive for
     * their names: 9.5 says such overlap "must be stated by the use of an interference-directive".
     */
    void checkOverlaps() {
        for (int i = 0; i < absolutes.size(); i++) {
            Absolute x = absolutes.get(i);
            for (int j = i + 1; j < absolutes.size(); j++) {
                Absolute y = absolutes.get(j);
                if (x.first() >= y.first() + y.words() || y.first() >= x.first() + x.words() || stated(x, y)) {
                    continue;
                }
                a.warning(y.decl().span(), "the overlays at the absolute addresses of " + name(x) + " and " + name(y)
                        + " overlap; 9.5 requires an !INTERFERENCE directive to state this");
            }
        }
        absolutes.clear();
        interferences.clear();
    }

    private boolean stated(Absolute x, Absolute y) {
        for (Symbol p : x.members()) {
            for (Symbol q : y.members()) {
                if (interferences.contains(List.of(p, q))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String name(Absolute x) {
        return x.members().isEmpty() ? "an overlay" : x.members().getFirst().name();
    }

    /**
     * The words an overlay expression occupies: the strings overlay one another, and the elements
     * of a string follow one another (2.6). -1 if a size is unknown.
     */
    private long words(List<List<Decl.OverlayElement>> expr, Scope s) {
        long max = 0;
        for (List<Decl.OverlayElement> string : expr) {
            long sum = 0;
            for (Decl.OverlayElement e : string) {
                long w = switch (e) {
                    case Decl.OverlayName n -> s.local(n.name().key()) instanceof Symbol sym ? a.layout.words(sym) : -1;
                    case Decl.Spacer sp -> {
                        Value v = a.formulas.bindSettled(sp.words(), s).value();
                        yield v instanceof Value.Int i ? i.value().longValue() : -1;
                    }
                    case Decl.OverlayGroup g -> words(g.expression(), s);
                };
                if (w < 0) {
                    return -1;
                }
                sum += w;
            }
            max = Math.max(max, sum);
        }
        return max;
    }

    private void elements(List<List<Decl.OverlayElement>> expr, List<Name> names, Scope s) {
        for (List<Decl.OverlayElement> string : expr) {
            for (Decl.OverlayElement e : string) {
                switch (e) {
                    case Decl.OverlayName n -> names.add(n.name());
                    case Decl.Spacer sp -> {
                        java.math.BigInteger w = a.formulas.compileTimeInteger(sp.words(), s, "the spacer");
                        if (w != null) {
                            s.spacers.put(sp, w.longValue());
                        }
                    }
                    case Decl.OverlayGroup g -> elements(g.expression(), names, s);
                }
            }
        }
    }
}
