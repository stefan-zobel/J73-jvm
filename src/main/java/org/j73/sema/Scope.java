package org.j73.sema;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A region in which a name has a single meaning (1589C 1.3.2): the compool scope, a module, the
 * program-body, or a subroutine.
 */
public final class Scope {

    public enum Kind {
        /** System-defined names: enclosing the compool scope. */
        SYSTEM,
        /** Names made available from compools, and the names of modules and compools. */
        COMPOOL,
        /** A procedure, main program or compool module. */
        MODULE,
        /** The program-body of a main program module. */
        BODY,
        /** A procedure or function. */
        SUBROUTINE
    }

    public final Kind kind;
    public final Scope parent;
    /** The subroutine of a SUBROUTINE scope. */
    public final Symbol.Subroutine owner;
    private final Map<String, Symbol> names = new LinkedHashMap<>();
    private final List<Type.Status> statusTypes = new ArrayList<>();
    /** The overlay-declarations of the scope outside blocks, in declaration order (2.6). */
    public final List<org.j73.ast.Decl.Overlay> overlays = new ArrayList<>();
    /** The number of words of each spacer of the overlay-declarations in the scope (2.6). */
    public final Map<org.j73.ast.Decl.Spacer, Long> spacers = new java.util.HashMap<>();
    /**
     * The overlay-address of each overlay-declaration of the scope that has one and passed the
     * checks of this implementation, in the units of LOC (2.6).
     */
    public final Map<org.j73.ast.Decl.Overlay, Long> overlayAddresses = new java.util.HashMap<>();

    public Scope(Kind kind, Scope parent, Symbol.Subroutine owner) {
        this.kind = kind;
        this.parent = parent;
        this.owner = owner;
    }

    /** The symbol of a name in this scope or an enclosing one, or null. */
    public Symbol lookup(String key) {
        for (Scope s = this; s != null; s = s.parent) {
            Symbol sym = s.names.get(key);
            if (sym != null) {
                return sym;
            }
        }
        return null;
    }

    /** The symbol of a name declared in this scope itself, or null. */
    public Symbol local(String key) {
        return names.get(key);
    }

    /** Adds a symbol; the caller has checked that the spelling is free. */
    public void add(Symbol sym) {
        sym.scope = this;
        names.put(sym.key(), sym);
    }

    /** Adds a symbol declared elsewhere, such as a name made available by a compool-directive (9.1). */
    public void addImported(Symbol sym) {
        names.put(sym.key(), sym);
    }

    /** Replaces the symbol of a name (an implicit declaration made explicit). */
    public void replace(Symbol sym) {
        sym.scope = this;
        names.put(sym.key(), sym);
    }

    public Collection<Symbol> symbols() {
        return names.values();
    }

    /**
     * Adds the module scopes of the compools whose names are available in this scope, and of the
     * compools those name in turn (9.1), each once. The data a compool declares belongs to the
     * complete program, so its overlay-declarations (2.6) apply wherever its names are used.
     */
    public void addCompools(List<Scope> out) {
        for (Scope s = this; s != null; s = s.parent) {
            if (s.kind != Kind.COMPOOL) {
                continue;
            }
            for (Symbol sym : s.names.values()) {
                Scope home = sym.scope();
                if (home != null && home.kind == Kind.MODULE && !out.contains(home)) {
                    out.add(home);
                    home.addCompools(out);
                }
            }
        }
    }

    /** Records a status type declared in this scope; status constants are typed with them (7.0). */
    public void addStatusType(Type.Status t) {
        for (Type.Status s : statusTypes) {
            if (s.list().equivalent(t.list())) {
                return;
            }
        }
        statusTypes.add(t);
    }

    /**
     * The status types visible here that contain a status constant; types that differ only in
     * size count once.
     */
    public List<Type.Status> statusTypesWith(String constant) {
        List<Type.Status> found = new ArrayList<>();
        for (Scope s = this; s != null; s = s.parent) {
            for (Type.Status t : s.statusTypes) {
                if (t.list().contains(constant) && found.stream().noneMatch(f -> f.list().equivalent(t.list()))) {
                    found.add(t);
                }
            }
        }
        return found;
    }

    /** The innermost subroutine or program-body scope (where statements and labels live), or null. */
    public Scope routine() {
        for (Scope s = this; s != null; s = s.parent) {
            if (s.kind == Kind.SUBROUTINE || s.kind == Kind.BODY) {
                return s;
            }
        }
        return null;
    }

    /** The innermost enclosing subroutine, or null. */
    public Symbol.Subroutine subroutine() {
        for (Scope s = this; s != null; s = s.parent) {
            if (s.kind == Kind.SUBROUTINE) {
                return s.owner;
            }
        }
        return null;
    }

    @Override
    public String toString() {
        return kind + (owner != null ? " " + owner.name() : "");
    }
}
