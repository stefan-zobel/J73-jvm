package org.j73.jvm;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.j73.ast.Module;
import org.j73.sema.Scope;
import org.j73.sema.Symbol;
import org.j73.sema.bound.BModule;
import org.j73.sema.bound.BRoutine;

/**
 * The routines and data of a complete program (1.1): the main program body, every subroutine with
 * its definition, and the definitions that REF declarations of other modules denote (2.5). The
 * interpreter resolves names the same way.
 */
final class ProgramIndex {

    final Map<Symbol.Subroutine, BRoutine> routines = new LinkedHashMap<>();
    private final Map<String, Symbol.Subroutine> subroutineDefs = new HashMap<>();
    private final Map<String, Symbol.Data> dataDefs = new HashMap<>();
    /** The scopes of the modules, each followed by the compools whose names it uses (9.1). */
    final List<Scope> scopes = new ArrayList<>();
    final BRoutine main;

    ProgramIndex(List<BModule> modules, BRoutine fragment) {
        BRoutine body = null;
        for (BModule m : modules) {
            if (m.module() instanceof Module.MainProgram && m.body() != null) {
                body = m.body();
                add(m.body());
            }
            for (BRoutine r : m.subroutines()) {
                add(r);
                if (r.subroutine() != null && !subroutineDefs.containsKey(r.subroutine().key())
                        && m.module() instanceof Module.Procedures) {
                    subroutineDefs.put(r.subroutine().key(), r.subroutine());
                }
            }
            collectData(m.scope());
            scopes.add(m.scope());
            m.scope().addCompools(scopes);
        }
        if (fragment != null) {
            add(fragment);
            collectData(fragment.scope());
            fragment.scope().addCompools(scopes);
        }
        // the body of a program, or else the statements of a fragment
        this.main = body != null ? body : fragment;
    }

    private void add(BRoutine r) {
        if (r.subroutine() != null) {
            routines.put(r.subroutine(), r);
            if (r.subroutine().def) {
                subroutineDefs.put(r.subroutine().key(), r.subroutine());
            }
        }
        for (BRoutine n : r.nested()) {
            add(n);
        }
    }

    private void collectData(Scope s) {
        for (Symbol sym : s.symbols()) {
            if (sym instanceof Symbol.Data d && d.def && sym.scope() == s) {
                dataDefs.put(d.key(), d);
            }
        }
    }

    /** The routine that a subroutine name denotes, or null (a subroutine of the library). */
    BRoutine routine(Symbol.Subroutine sub) {
        BRoutine r = routines.get(sub);
        if (r == null && (sub.ref || sub.definition == null)) {
            Symbol.Subroutine def = subroutineDefs.get(sub.key());
            if (def != null) {
                r = routines.get(def);
            }
        }
        return r;
    }

    /** The data object that a name denotes: the definition of a REF declaration (2.5). */
    Symbol.Data definition(Symbol.Data d) {
        if (!d.ref) {
            return d;
        }
        Symbol.Data x = dataDefs.get(d.key());
        return x != null ? x : d;
    }
}
