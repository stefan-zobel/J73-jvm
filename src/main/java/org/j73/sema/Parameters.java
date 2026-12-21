package org.j73.sema;

import java.util.ArrayList;
import java.util.List;
import org.j73.ast.Formula;
import org.j73.sema.bound.BFormula;
import org.j73.source.Span;

/** Matches actual parameters with formal parameters (1589C 3.3, 4.5, 6.3). */
final class Parameters {

    record Bound(List<BFormula> inputs, List<BFormula> outputs) {}

    private final Analyzer a;

    Parameters(Analyzer analyzer) {
        this.a = analyzer;
    }

    /** Binds the actual parameters of a call; returns null after reporting an error. */
    Bound bind(Symbol.Subroutine sub, List<Formula> ins, List<Formula> outs, Span span, Scope s) {
        a.ensureSignature(sub);
        if (ins.size() != sub.inputs.size() || outs.size() != sub.outputs.size()) {
            // @constraint 3.3/C7 4.5/C1 6.3/C1
            a.error(span, sub.name() + " has " + count(sub.inputs.size(), "input") + " and "
                    + count(sub.outputs.size(), "output") + " parameter" + (sub.outputs.size() == 1 ? "" : "s")
                    + "; the call has " + ins.size() + " and " + outs.size() + " (" + (sub.function ? "6.3" : "4.5")
                    + ", 3.3)");
            for (Formula f : ins) {
                a.formulas.bind(f, s);
            }
            return null;
        }
        boolean ok = true;
        List<BFormula> bi = new ArrayList<>();
        for (int i = 0; i < ins.size(); i++) {
            BFormula b = input(sub.inputs.get(i), ins.get(i), s);
            ok &= !b.type().isError() || b instanceof BFormula.NameArg;
            bi.add(b);
        }
        List<BFormula> bo = new ArrayList<>();
        for (int i = 0; i < outs.size(); i++) {
            BFormula b = output(sub.outputs.get(i), outs.get(i), s);
            ok &= !b.type().isError();
            bo.add(b);
        }
        return ok ? new Bound(bi, bo) : null;
    }

    private static String count(int n, String what) {
        return n + " " + what;
    }

    private BFormula input(Symbol.Subroutine.Param p, Formula actual, Scope s) {
        Symbol formal = p.symbol;
        switch (formal) {
            case Symbol.Item item -> {
                // @constraint 3.3/C11
                return a.formulas.coerce(a.formulas.bind(actual, s), item.type, item.rounding, Formulas.Site.PARAMETER, s);
            }
            case Symbol.Table table -> {
                return table(table, a.formulas.bindSettled(actual, s), actual);
            }
            case Symbol.Block block -> {
                return block(block, a.formulas.bindSettled(actual, s), actual);
            }
            case Symbol.Label label -> {
                Symbol sym = actual instanceof Formula.Ref r && r.inputs() == null && r.dereference() == null
                        ? s.lookup(r.name().key()) : null;
                if (!(sym instanceof Symbol.Label l)) {
                    // @constraint 3.3/C14
                    a.error(actual.span(), "the actual parameter for the statement-name parameter " + p + " must be a"
                            + " statement name (3.3)");
                    return new BFormula.Invalid(actual.span());
                }
                a.noteUse(l, ((Formula.Ref) actual).name());
                // @constraint 4.5/C2
                a.statements.checkJumpTarget(l, ((Formula.Ref) actual).name(), s, "an actual parameter", "4.5, 4.7");
                return new BFormula.NameArg(l, Type.ERROR, actual.span());
            }
            case Symbol.Subroutine formalSub -> {
                Symbol sym = actual instanceof Formula.Ref r && r.inputs() == null && r.dereference() == null
                        ? s.lookup(r.name().key()) : null;
                if (!(sym instanceof Symbol.Subroutine actualSub)) {
                    // @constraint 3.3/C15
                    a.error(actual.span(), "the actual parameter for the subroutine parameter " + p + " must be the name"
                            + " of a subroutine (3.3)");
                    return new BFormula.Invalid(actual.span());
                }
                a.noteUse(actualSub, ((Formula.Ref) actual).name());
                a.ensureSignature(actualSub);
                String why = a.declarations.signatureDifference(formalSub, actualSub);
                if (why != null) {
                    // @constraint 3.3/C16
                    a.error(actual.span(), "the parameters and result of " + actualSub.name() + " must match those of the"
                            + " formal parameter " + p + " exactly: " + why + " (3.3, 3.0)");
                    return new BFormula.Invalid(actual.span());
                }
                return new BFormula.NameArg(actualSub, Type.ERROR, actual.span());
            }
            case null, default -> {
                return a.formulas.bindSettled(actual, s);
            }
        }
    }

    private BFormula output(Symbol.Subroutine.Param p, Formula actual, Scope s) {
        Symbol formal = p.symbol;
        if (actual instanceof Formula.Ref r && r.inputs() == null && r.dereference() == null
                && s.lookup(r.name().key()) instanceof Symbol.Subroutine sub && sub.function) {
            // @constraint 3.2/C1
            a.error(actual.span(), "the function name " + sub.name() + " may not be an actual output parameter (3.2)");
            return new BFormula.Invalid(actual.span());
        }
        BFormula target = a.statements.target(actual, s);
        if (target.type().isError()) {
            return target;
        }
        switch (formal) {
            case Symbol.Item item -> {
                Types types = a.types;
                Type at = target.type();
                boolean back = types.implicitlyConvertible(item.type, at, false);
                boolean forward = "BYRES".equals(p.binding) || types.implicitlyConvertible(at, item.type, false);
                if (!back || !forward) {
                    // @constraint 3.3/C11
                    a.error(actual.span(), "the actual output parameter has type " + at + ", which does not match the"
                            + " formal parameter " + p + " of type " + item.type + " by implicit conversion (3.3, 7.0)");
                    return new BFormula.Invalid(actual.span());
                }
                return target;
            }
            case Symbol.Table table -> {
                return table(table, target, actual);
            }
            case Symbol.Block block -> {
                return block(block, target, actual);
            }
            case null, default -> {
                return target;
            }
        }
    }

    private BFormula table(Symbol.Table formal, BFormula actual, Formula raw) {
        if (actual.type().isError()) {
            return actual;
        }
        if (!(actual.type() instanceof Type.Table t) || !a.types.equivalentTables(formal.shape, t.shape())) {
            // @constraint 3.3/C9 3.3/C10 5.6/C1
            a.error(raw.span(), "the actual parameter must be a table equivalent in type to the formal table parameter "
                    + formal.name() + " (3.3, 7.0)");
            return new BFormula.Invalid(raw.span());
        }
        return actual;
    }

    private BFormula block(Symbol.Block formal, BFormula actual, Formula raw) {
        if (actual.type().isError()) {
            return actual;
        }
        if (!(actual.type() instanceof Type.Block b) || !a.types.equivalentBlocks(formal.shape, b.shape())) {
            // @constraint 3.3/C12 3.3/C13
            a.error(raw.span(), "the actual parameter must be a block whose components match those of the formal block"
                    + " parameter " + formal.name() + " (3.3)");
            return new BFormula.Invalid(raw.span());
        }
        return actual;
    }
}
