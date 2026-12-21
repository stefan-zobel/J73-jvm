package org.j73.jvm;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.j73.sema.Symbol;
import org.j73.sema.bound.BFormula;
import org.j73.sema.bound.BRoutine;
import org.j73.sema.bound.BStmt;

/**
 * The subroutines that each formal subroutine parameter can denote in a complete program (3.3):
 * the subroutines passed for it, also through other formal parameters. A formal subroutine is
 * passed as a number (its id), and an invocation of it selects the subroutine among these.
 */
final class SubroutineArguments {

    /** An actual subroutine parameter of a call: the called subroutine, the parameter's position and the actual. */
    private record Edge(Symbol.Subroutine callee, int index, Symbol.Subroutine actual) {}

    private final ProgramIndex prog;
    private final List<Edge> edges = new ArrayList<>();
    private final Map<Symbol.Subroutine, Set<Symbol.Subroutine>> actuals = new IdentityHashMap<>();
    private final List<Symbol.Subroutine> ids = new ArrayList<>();

    SubroutineArguments(ProgramIndex prog) {
        this.prog = prog;
        List<BRoutine> all = new ArrayList<>(prog.routines.values());
        all.add(prog.main);
        for (BRoutine r : all) {
            for (BStmt s : r.statements()) {
                statement(s);
            }
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (Edge e : edges) {
                for (Symbol.Subroutine target : targets(e.callee())) {
                    if (e.index() >= target.inputs.size()
                            || !(target.inputs.get(e.index()).symbol instanceof Symbol.Subroutine formal)) {
                        continue;
                    }
                    Set<Symbol.Subroutine> set = actuals.computeIfAbsent(formal, k -> new LinkedHashSet<>());
                    for (Symbol.Subroutine a : targets(e.actual())) {
                        changed |= set.add(a);
                    }
                }
            }
        }
        for (Set<Symbol.Subroutine> set : actuals.values()) {
            for (Symbol.Subroutine s : set) {
                if (!ids.contains(s)) {
                    ids.add(s);
                }
            }
        }
    }

    /** The definitions a subroutine name can denote: itself, or the actuals of a formal. */
    private Set<Symbol.Subroutine> targets(Symbol.Subroutine s) {
        if (s.role == Symbol.Role.INPUT) {
            return actuals.getOrDefault(s, Set.of());
        }
        BRoutine r = prog.routine(s);
        Set<Symbol.Subroutine> one = new LinkedHashSet<>();
        one.add(r == null ? s : r.subroutine());
        return one;
    }

    /** The subroutines that a formal subroutine can denote. */
    List<Symbol.Subroutine> actuals(Symbol.Subroutine formal) {
        return new ArrayList<>(actuals.getOrDefault(formal, Set.of()));
    }

    /** The number by which a subroutine is passed. */
    int id(Symbol.Subroutine def) {
        int i = ids.indexOf(def);
        if (i < 0) {
            throw new Unsupported("the subroutine " + def.name() + " as a parameter");
        }
        return i;
    }

    private void call(Symbol.Subroutine callee, List<BFormula> ins, List<BFormula> outs) {
        for (int i = 0; i < ins.size(); i++) {
            if (ins.get(i) instanceof BFormula.NameArg n && n.symbol() instanceof Symbol.Subroutine a) {
                edges.add(new Edge(callee, i, a));
            }
        }
        formulas(ins);
        formulas(outs);
    }

    private void statement(BStmt s) {
        switch (s) {
            case BStmt.Assign a -> {
                formulas(a.targets());
                formula(a.source());
            }
            case BStmt.While w -> {
                formula(w.condition());
                statement(w.body());
            }
            case BStmt.For f -> {
                formula(f.variable());
                formula(f.initial());
                formula(f.by());
                formula(f.then());
                formula(f.whilePhrase());
                statement(f.body());
            }
            case BStmt.If i -> {
                formula(i.condition());
                statement(i.then());
                if (i.otherwise() != null) {
                    statement(i.otherwise());
                }
            }
            case BStmt.Case c -> {
                formula(c.selector());
                for (BStmt.Alternative alt : c.alternatives()) {
                    statement(alt.body());
                }
            }
            case BStmt.Call c -> call(c.procedure(), c.inputs(), c.outputs());
            case BStmt.Stop st -> formula(st.code());
            case BStmt.Compound c -> {
                for (BStmt x : c.statements()) {
                    statement(x);
                }
            }
            default -> {
            }
        }
    }

    private void formulas(List<BFormula> fs) {
        if (fs != null) {
            for (BFormula f : fs) {
                formula(f);
            }
        }
    }

    private void formula(BFormula f) {
        if (f == null) {
            return;
        }
        switch (f) {
            case BFormula.Call c -> call(c.function(), c.inputs(), c.outputs());
            case BFormula.ItemRef r -> formula(r.pointer());
            case BFormula.TableRef r -> {
                formulas(r.subscript());
                formula(r.pointer());
            }
            case BFormula.TableItemRef r -> {
                formulas(r.subscript());
                formula(r.pointer());
            }
            case BFormula.BlockRef r -> formula(r.pointer());
            case BFormula.Deref d -> {
                formula(d.pointer());
                formulas(d.subscript());
            }
            case BFormula.Intrinsic i -> formulas(i.arguments());
            case BFormula.MachineParameter p -> formulas(p.arguments());
            case BFormula.Unary u -> formula(u.operand());
            case BFormula.Binary b -> {
                formula(b.left());
                formula(b.right());
            }
            case BFormula.Convert c -> formula(c.operand());
            case BFormula.Rep r -> formula(r.operand());
            case BFormula.Implicit i -> formula(i.operand());
            default -> {
            }
        }
    }
}
