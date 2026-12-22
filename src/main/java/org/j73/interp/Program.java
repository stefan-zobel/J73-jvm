package org.j73.interp;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.j73.ast.Module;
import org.j73.sema.Scope;
import org.j73.sema.Symbol;
import org.j73.sema.bound.BModule;
import org.j73.sema.bound.BRoutine;

/**
 * The modules of a complete program bound together (1589C 1.1, 2.5): the routine of each
 * subroutine definition, the definitions of external names, and the main program.
 */
final class Program {

    private final Map<Symbol.Subroutine, BRoutine> routines = new HashMap<>();
    private final Map<String, Symbol.Subroutine> subroutineDefs = new HashMap<>();
    private final Map<String, Symbol.Data> dataDefs = new HashMap<>();
    /** The program body of the main program module, or null. */
    final BRoutine main;
    /**
     * The scopes of the modules and of all routines, in the order of the text, each module
     * followed by the compools whose names it uses (9.1).
     */
    final List<Scope> scopes = new ArrayList<>();

    Program(List<BModule> modules, BRoutine fragment) {
        BRoutine body = null;
        for (BModule m : modules) {
            scope(m.scope());
            m.scope().addCompools(scopes);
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
        }
        if (fragment != null) {
            add(fragment);
            collectData(fragment.scope());
            fragment.scope().addCompools(scopes);
        }
        this.main = body;
    }

    private void scope(Scope s) {
        if (s != null && !scopes.contains(s)) {
            scopes.add(s);
        }
    }

    private void add(BRoutine r) {
        scope(r.scope());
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

    /** The routine of a subroutine definition, or null if the subroutine has none in the program. */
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

    /** The definition of an external data name declared by a REF specification (2.5.2). */
    Symbol.Data definition(Symbol.Data ref) {
        Symbol.Data d = dataDefs.get(ref.key());
        return d != null ? d : ref;
    }
}
