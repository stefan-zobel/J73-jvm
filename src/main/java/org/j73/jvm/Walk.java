package org.j73.jvm;

import java.util.List;
import org.j73.sema.Symbol;
import org.j73.sema.bound.BFormula;
import org.j73.sema.bound.BRoutine;
import org.j73.sema.bound.BStmt;

/**
 * A walk over the statements and formulas of a routine body (not its nested subroutines), with
 * hooks for the names it uses and the calls it makes.
 */
abstract class Walk {

    /** A name used in the body: a data object, a subroutine, a statement name or a function result. */
    void name(Symbol sym, BFormula where) {
    }

    /** A call; the default walks the actual parameters. */
    void call(Symbol.Subroutine callee, List<BFormula> ins, List<BFormula> outs) {
        formulas(ins);
        formulas(outs);
    }

    void routine(BRoutine r) {
        for (BStmt s : r.statements()) {
            statement(s);
        }
    }

    void statement(BStmt s) {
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
            case BStmt.Call c -> {
                name(c.procedure(), null);
                if (c.abortLabel() != null) {
                    name(c.abortLabel(), null);
                }
                call(c.procedure(), c.inputs(), c.outputs());
            }
            case BStmt.Goto g -> {
                if (g.target() != null) {
                    name(g.target(), null);
                }
            }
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

    final void formulas(List<BFormula> fs) {
        if (fs != null) {
            for (BFormula f : fs) {
                formula(f);
            }
        }
    }

    void formula(BFormula f) {
        if (f == null) {
            return;
        }
        switch (f) {
            case BFormula.Call c -> {
                name(c.function(), f);
                call(c.function(), c.inputs(), c.outputs());
            }
            case BFormula.ItemRef r -> {
                name(r.item(), f);
                formula(r.pointer());
            }
            case BFormula.TableRef r -> {
                if (r.table() != null) {
                    name(r.table(), f);
                }
                formulas(r.subscript());
                formula(r.pointer());
            }
            case BFormula.TableItemRef r -> {
                if (r.item().table != null) {
                    name(r.item().table, f);
                }
                formulas(r.subscript());
                formula(r.pointer());
            }
            case BFormula.BlockRef r -> {
                name(r.block(), f);
                formula(r.pointer());
            }
            case BFormula.FunctionResult r -> name(r.function(), f);
            case BFormula.NameArg n -> name(n.symbol(), f);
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
