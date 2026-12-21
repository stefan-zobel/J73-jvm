package org.j73.jvm;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.j73.sema.Symbol;
import org.j73.sema.bound.BFormula;
import org.j73.sema.bound.BRoutine;

/**
 * What the bodies of a program share beyond their own data:
 * <ul>
 * <li>the names that a nested subroutine uses from the subroutines around it, which the enclosing
 * invocation keeps in a frame (an {@code Object[]}) that the nested subroutine receives;</li>
 * <li>the items that are passed to formal parameters bound by reference (3.3), which live in a
 * box (an array of one element) so that the formal parameter can denote them;</li>
 * <li>the routines whose statement names are passed as actual parameters, which need an
 * identity for each invocation so that a GOTO to a formal statement name finds its target.</li>
 * </ul>
 */
final class Captures {

    private final ProgramIndex prog;
    private final SubroutineArguments subArgs;
    /** The routine around each nested routine (keyed by the routine's subroutine). */
    private final Map<Symbol.Subroutine, BRoutine> parents = new IdentityHashMap<>();
    /** The names each routine uses from the subroutines around it, in the order of first use. */
    private final Map<BRoutine, Set<Symbol>> outer = new IdentityHashMap<>();
    /** The names of each subroutine that nested subroutines use, in a fixed order. */
    private final Map<Symbol.Subroutine, Set<Symbol>> captured = new IdentityHashMap<>();
    /** The data objects passed to formal parameters bound by reference. */
    private final Set<Symbol> byRef = new HashSet<>();
    private final Set<BRoutine> passesLabels = java.util.Collections.newSetFromMap(new IdentityHashMap<>());

    Captures(ProgramIndex prog, SubroutineArguments subArgs) {
        this.prog = prog;
        this.subArgs = subArgs;
        List<BRoutine> tops = new ArrayList<>();
        if (prog.main != null) {
            tops.add(prog.main);
        }
        for (BRoutine r : prog.routines.values()) {
            for (BRoutine n : r.nested()) {
                parents.put(n.subroutine(), r);
            }
        }
        if (prog.main != null) {
            for (BRoutine n : prog.main.nested()) {
                parents.put(n.subroutine(), prog.main);
            }
        }
        List<BRoutine> all = new ArrayList<>(prog.routines.values());
        if (prog.main != null && !all.contains(prog.main)) {
            all.add(prog.main);
        }
        for (BRoutine r : all) {
            scan(r);
        }
    }

    /** The routine a nested subroutine is declared in, or null. */
    BRoutine parent(Symbol.Subroutine def) {
        return parents.get(def);
    }

    /** Whether a routine is declared in a subroutine (and so receives the frame of that subroutine). */
    boolean nested(Symbol.Subroutine def) {
        BRoutine p = def == null ? null : parents.get(def);
        return p != null && p.subroutine() != null;
    }

    /** Whether a routine declares nested subroutines (and so makes a frame for each invocation). */
    boolean framed(BRoutine r) {
        return r.subroutine() != null && !r.nested().isEmpty();
    }

    Set<Symbol> outer(BRoutine r) {
        return outer.getOrDefault(r, Set.of());
    }

    List<Symbol> captured(Symbol.Subroutine owner) {
        return new ArrayList<>(captured.getOrDefault(owner, Set.of()));
    }

    boolean isCaptured(Symbol sym) {
        Symbol.Subroutine o = owner(sym);
        return o != null && captured.getOrDefault(o, Set.of()).contains(sym);
    }

    boolean passedByReference(Symbol sym) {
        return byRef.contains(sym);
    }

    boolean passesLabels(BRoutine r) {
        return passesLabels.contains(r);
    }

    static Symbol.Subroutine owner(Symbol sym) {
        return sym.scope() == null ? null : sym.scope().subroutine();
    }

    private Symbol def(Symbol s) {
        return s instanceof Symbol.Data d ? prog.definition(d) : s;
    }

    private void scan(BRoutine r) {
        Symbol.Subroutine self = r.subroutine();
        new Walk() {
            @Override
            void name(Symbol sym0, BFormula where) {
                if (sym0 instanceof Symbol.Subroutine s && s.role != Symbol.Role.INPUT) {
                    return;
                }
                Symbol sym = def(sym0);
                if (where instanceof BFormula.NameArg && sym instanceof Symbol.Label l && l.role != Symbol.Role.INPUT
                        && owner(l) == self) {
                    passesLabels.add(r);
                }
                Symbol.Subroutine o = owner(sym);
                if (o == null || o == self) {
                    return;
                }
                outer.computeIfAbsent(r, k -> new LinkedHashSet<>()).add(sym);
                captured.computeIfAbsent(o, k -> new LinkedHashSet<>()).add(sym);
            }

            @Override
            void call(Symbol.Subroutine callee, List<BFormula> ins, List<BFormula> outs) {
                List<Symbol.Subroutine> targets = new ArrayList<>();
                if (callee.role == Symbol.Role.INPUT) {
                    targets.addAll(subArgs.actuals(callee));
                } else {
                    BRoutine t = prog.routine(callee);
                    if (t != null) {
                        targets.add(t.subroutine());
                    }
                }
                for (Symbol.Subroutine t : targets) {
                    byReference(t.inputs, ins);
                    byReference(t.outputs, outs);
                }
                super.call(callee, ins, outs);
            }

            private void byReference(List<Symbol.Subroutine.Param> formals, List<BFormula> actuals) {
                for (int i = 0; i < Math.min(formals.size(), actuals.size()); i++) {
                    Symbol.Subroutine.Param p = formals.get(i);
                    if ("BYREF".equals(p.binding) && p.symbol instanceof Symbol.Item
                            && actuals.get(i) instanceof BFormula.ItemRef ir && ir.pointer() == null) {
                        byRef.add(def(ir.item()));
                    }
                }
            }
        }.routine(r);
    }
}
