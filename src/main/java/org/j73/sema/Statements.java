package org.j73.sema;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.j73.ast.Formula;
import org.j73.ast.Name;
import org.j73.ast.Stmt;
import org.j73.lex.TokenKind;
import org.j73.sema.bound.BFormula;
import org.j73.sema.bound.BStmt;

/** Analyzes statements (1589C 4). */
final class Statements {

    private final Analyzer a;
    private final Formulas f;
    /** The loop statements enclosing the current statement within the current routine, outermost first. */
    private final Deque<Stmt> loops = new ArrayDeque<>();
    /** The control variables of the enclosing loops. */
    private final Deque<Symbol.Item> controlVariables = new ArrayDeque<>();

    Statements(Analyzer analyzer) {
        this.a = analyzer;
        this.f = analyzer.formulas;
    }

    // ================================================================== labels

    /**
     * Declares the statement names of the labels in a routine (4.0): labels throughout a scope must
     * be unique (4.3), and their spelling must not be that of another name in the scope (1.3.2).
     */
    void collectLabels(List<Stmt> statements, List<Name> endLabels, Scope s) {
        List<Stmt> chain = new ArrayList<>();
        for (Stmt st : statements) {
            collect(st, chain, s);
        }
        for (Name n : endLabels) {
            label(n, chain, s);
        }
    }

    private void collect(Stmt st, List<Stmt> chain, Scope s) {
        for (Name n : st.labels()) {
            label(n, chain, s);
        }
        switch (st) {
            case Stmt.Compound c -> {
                c.statements().forEach(x -> collect(x, chain, s));
                c.endLabels().forEach(n -> label(n, chain, s));
            }
            case Stmt.Null n -> n.endLabels().forEach(x -> label(x, chain, s));
            case Stmt.If i -> {
                collect(i.then(), chain, s);
                if (i.otherwise() != null) {
                    collect(i.otherwise(), chain, s);
                }
            }
            case Stmt.While w -> {
                chain.add(w);
                collect(w.body(), chain, s);
                chain.removeLast();
            }
            case Stmt.For fo -> {
                chain.add(fo);
                collect(fo.body(), chain, s);
                chain.removeLast();
            }
            case Stmt.Case c -> {
                c.alternatives().forEach(alt -> collect(alt.body(), chain, s));
                c.endLabels().forEach(n -> label(n, chain, s));
            }
            default -> {
            }
        }
    }

    private void label(Name n, List<Stmt> chain, Scope s) {
        Symbol old = s.local(n.key());
        if (old instanceof Symbol.Label l && !l.defined && l.role == Symbol.Role.NONE) {
            l.defined = true;
            l.loops = List.copyOf(chain);
            return;
        }
        if (old instanceof Symbol.Label) {
            // @constraint 4.3/C1
            a.error(n.span(), "the label " + n.text() + " occurs twice in this scope; labels throughout a scope must be"
                    + " unique (4.3)");
            return;
        }
        Symbol.Label l = new Symbol.Label(n.text(), n);
        l.defined = true;
        l.loops = List.copyOf(chain);
        a.declarations.declareName(l, n, s);
    }

    // ================================================================== statements

    List<BStmt> statements(List<Stmt> statements, Scope s) {
        List<BStmt> out = new ArrayList<>();
        for (Stmt st : statements) {
            out.add(statement(st, s));
        }
        return out;
    }

    private List<Symbol.Label> labels(List<Name> names, Scope s) {
        List<Symbol.Label> out = new ArrayList<>();
        for (Name n : names) {
            if (s.local(n.key()) instanceof Symbol.Label l) {
                out.add(l);
            }
        }
        return out;
    }

    BStmt statement(Stmt st, Scope s) {
        a.atStatement(st, s);
        List<Symbol.Label> ls = labels(st.labels(), s);
        return switch (st) {
            case Stmt.Assignment x -> assignment(x, ls, s);
            case Stmt.While x -> {
                BFormula c = condition(x.condition(), s, "WHILE clause", "4.2");
                loops.addLast(x);
                BStmt body = statement(x.body(), s);
                loops.removeLast();
                yield new BStmt.While(ls, c, body, x.span());
            }
            case Stmt.For x -> forLoop(x, ls, s);
            case Stmt.If x -> {
                BFormula c = condition(x.condition(), s, "IF statement", "4.3");
                BStmt then = statement(x.then(), s);
                BStmt otherwise = x.otherwise() == null ? null : statement(x.otherwise(), s);
                yield new BStmt.If(ls, c, then, otherwise, x.span());
            }
            case Stmt.Case x -> caseStatement(x, ls, s);
            case Stmt.Call x -> call(x, ls, s);
            case Stmt.Return x -> {
                if (s.subroutine() == null) {
                    // @constraint 4.6/C1
                    a.error(x.span(), "a RETURN statement can appear only within the body of a subroutine (4.6)");
                }
                yield new BStmt.Return(ls, x.span());
            }
            case Stmt.Goto x -> {
                Symbol.Label l = jumpTarget(x.target(), s, "a GOTO statement");
                yield new BStmt.Goto(ls, l, x.span());
            }
            case Stmt.Exit x -> {
                if (loops.isEmpty()) {
                    // @constraint 4.8/C1
                    a.error(x.span(), "an EXIT statement can appear only in a controlled statement (4.8)");
                }
                yield new BStmt.Exit(ls, x.span());
            }
            case Stmt.Stop x -> {
                BFormula code = null;
                if (x.code() != null) {
                    code = f.bindSettled(x.code(), s);
                    if (!code.type().isError() && !(code.type() instanceof Type.Int)) {
                        a.error(x.code().span(), "the formula of a STOP statement is an integer formula (4.9)");
                    } else if (code.value() != null) {
                        BigInteger v = code.value().asInteger();
                        if (v.compareTo(BigInteger.valueOf(a.machine.minStop)) < 0
                                || v.compareTo(BigInteger.valueOf(a.machine.maxStop)) > 0) {
                            // @constraint 4.9/C1
                            a.error(x.code().span(), "the value " + v + " of the STOP statement is outside MINSTOP .."
                                    + " MAXSTOP (" + a.machine.minStop + " .. " + a.machine.maxStop + ") (4.9)");
                        }
                    }
                }
                yield new BStmt.Stop(ls, code, x.span());
            }
            case Stmt.Abort x -> new BStmt.Abort(ls, x.span());
            case Stmt.Null x -> new BStmt.Null(ls, labels(x.endLabels(), s), x.span());
            case Stmt.Compound x -> new BStmt.Compound(ls, statements(x.statements(), s), labels(x.endLabels(), s),
                    x.span());
        };
    }

    /** A boolean-formula of an IF statement or WHILE clause or phrase (5.2.2). */
    BFormula condition(Formula c, Scope s, String where, String section) {
        BFormula b = f.bindSettled(c, s);
        if (b.type().isError()) {
            return b;
        }
        if (!(b.type() instanceof Type.Bit bit) || bit.size() != 1) {
            // @constraint 4.3/C2 4.2/C10 5.2.2/C1
            a.error(c.span(), "the condition of the " + where + " is a boolean formula of one bit; this formula has type "
                    + b.type() + ", which is not implicitly converted (" + section + ", 5.2.2)");
            return new BFormula.Invalid(c.span());
        }
        return b;
    }

    // ================================================================== assignment (4.1)

    private BStmt assignment(Stmt.Assignment x, List<Symbol.Label> ls, Scope s) {
        List<BFormula> targets = new ArrayList<>();
        for (Formula t : x.targets()) {
            targets.add(target(t, s));
        }
        BFormula value = f.bind(x.value(), s);
        String cls = null;
        for (BFormula t : targets) {
            if (t.type().isError()) {
                continue;
            }
            if (cls == null) {
                cls = t.type().className();
            } else if (!cls.equals(t.type().className())) {
                // @constraint 4.1/C2
                a.error(t.span(), "all variables of an assignment must be of the same type class; this one is "
                        + t.type().className() + ", the first " + cls + " (4.1)");
            }
        }
        BFormula source = value;
        for (int i = 0; i < targets.size(); i++) {
            BFormula t = targets.get(i);
            if (t.type().isError()) {
                continue;
            }
            // @constraint 4.1/C1
            BFormula c = f.coerce(value, t.type(), Formulas.roundingOf(t), Formulas.Site.ASSIGNMENT, s);
            if (i == 0) {
                source = c;
            }
            if (c.type().isError()) {
                break;
            }
        }
        if (source.type() instanceof Type.RealLiteral || source.type() instanceof Type.StatusConstant) {
            source = f.settle(source, s);
        }
        return new BStmt.Assign(ls, targets, source, x.span());
    }

    /**
     * A variable as the target of an assignment or an actual output parameter (6.1): it must be a
     * variable whose value can be changed.
     */
    BFormula target(Formula t, Scope s) {
        BFormula b = switch (t) {
            case Formula.Ref r -> f.ref(r, s, true);
            case Formula.Dereference d -> f.bind(d, s);
            case Formula.Intrinsic i when i.function() == TokenKind.BIT || i.function() == TokenKind.BYTE ->
                    f.substringVariable(i, s);
            case Formula.Conversion c when c.letter() == 'R' -> {
                BFormula inner = target(c.argument(), s);
                if (inner.type().isError()) {
                    yield inner;
                }
                yield new BFormula.Rep(inner, new Type.Bit((int) Math.max(1, a.layout.occupiedBits(inner))), c.span());
            }
            case Formula.Letter l -> {
                // @constraint 4.2/C1
                a.error(t.span(), "the control letter " + l.letter() + " cannot be used where its value can be altered"
                        + " (4.2)");
                yield new BFormula.Invalid(t.span());
            }
            case Formula.Parenthesized p -> target(p.inner(), s);
            default -> {
                a.error(t.span(), "a variable is expected here (6.1)");
                yield new BFormula.Invalid(t.span());
            }
        };
        if (b.type().isError()) {
            return b;
        }
        String problem = switch (b) {
            case BFormula.ItemRef i -> i.item().constant ? "the constant item " + i.item().name() + " cannot be changed"
                    + " (2.1.3)" : inputParameter(i.item());
            case BFormula.TableRef tr -> tr.table().constant ? "the constant table " + tr.table().name()
                    + " cannot be changed (2.1.3)"
                    : tr.subscript() == null || tr.subscript().isEmpty() ? inputParameter(tr.table()) : null;
            case BFormula.TableItemRef ti -> ti.item().table != null && ti.item().table.constant
                    ? "an item of the constant table " + ti.item().table.name() + " cannot be changed (2.1.3)"
                    : null;
            case BFormula.Deref d -> d.type() instanceof Type.Block ? "a block is not a variable (6.1)" : null;
            case BFormula.FunctionResult r -> null;
            case BFormula.Intrinsic i -> null;
            case BFormula.Rep r -> null;
            case BFormula.BlockRef r -> null;
            case BFormula.LetterRef l -> "the control letter " + l.letter() + " cannot be used where its value can be"
                    + " altered (4.2)";
            default -> "this formula is not a variable (6.1)";
        };
        if (problem != null) {
            a.error(t.span(), problem);
            return new BFormula.Invalid(t.span());
        }
        Symbol.Data inputTable = switch (b) {
            case BFormula.TableItemRef ti when ti.item().table != null && ti.item().table.role == Symbol.Role.INPUT ->
                    ti.item().table;
            case BFormula.TableRef tr when tr.subscript() != null && !tr.subscript().isEmpty()
                    && tr.table().role == Symbol.Role.INPUT -> tr.table();
            default -> null;
        };
        if (inputTable != null) {
            // 3.3 forbids altering a formal input parameter, but its Notes say that the components of a
            // formal parameter are not formal parameters themselves; the rule is therefore not applied
            // as an error to the entries and items of an input table.
            a.warning(t.span(), "a component of the formal input table " + inputTable.name() + " is changed;"
                    + " 3.3 does not say whether this is allowed, an output parameter is portable (3.3)");
        }
        if (b instanceof BFormula.ItemRef i && controlVariables.contains(i.item())) {
            // @constraint 4.2/C2
            a.warning(t.span(), "assignment to the control variable " + i.item().name() + " of an enclosing loop"
                    + " (4.2)");
        }
        return b;
    }

    private static String inputParameter(Symbol.Data d) {
        if (d.role == Symbol.Role.INPUT) {
            // @constraint 4.1/C3 3.3/C2
            return "the formal input parameter " + d.name() + " cannot be changed (3.3, 4.1)";
        }
        return null;
    }

    // ================================================================== loops (4.2)

    private BStmt forLoop(Stmt.For x, List<Symbol.Label> ls, Scope s) {
        Name control = x.control();
        ControlLetter letter = null;
        BFormula variable = null;
        Type type;
        char rounding = ' ';
        BFormula initial = f.bind(x.initial(), s);
        if (control.text().length() == 1) {
            char c = Character.toUpperCase(control.text().charAt(0));
            if (a.controlLetter(c) != null) {
                // @constraint 4.2/C9
                a.error(control.span(), "the control letter " + c + " is already the control letter of an enclosing loop"
                        + " statement (4.2)");
            }
            if (Formulas.ambiguousStatus(initial)
                    && s.statusTypesWith(((Type.StatusConstant) initial.type()).constant()).size() != 1) {
                // @constraint 4.2/C8
                a.error(x.initial().span(), "the initial value of a control letter cannot be a status constant that"
                        + " belongs to more than one status type (4.2)");
                initial = new BFormula.Invalid(x.initial().span());
            }
            initial = f.settle(initial, s);
            type = initial.type();
            letter = new ControlLetter(c, type, x);
        } else {
            variable = target(new Formula.Ref(control, null, null, null, control.span()), s);
            if (!variable.type().isError() && !(variable instanceof BFormula.ItemRef)) {
                a.error(control.span(), "the control variable of a loop is an item name (4.2)");
                variable = new BFormula.Invalid(control.span());
            }
            type = variable.type();
            rounding = Formulas.roundingOf(variable);
            // @constraint 4.2/C4
            initial = f.coerce(initial, type, rounding, Formulas.Site.LOOP, s);
        }
        if (type instanceof Type.Table) {
            // @constraint 4.2/C6
            a.error(x.initial().span(), "the initial value cannot be of type table (4.2)");
            type = Type.ERROR;
        }
        if (letter != null) {
            a.pushLetter(letter);
        }
        if (variable instanceof BFormula.ItemRef i) {
            controlVariables.addLast(i.item());
        }
        BFormula by = null;
        if (x.by() != null) {
            by = byFormula(x.by(), type, s);
        }
        BFormula then = null;
        if (x.then() != null) {
            then = f.coerce(f.bind(x.then(), s), type, rounding, Formulas.Site.LOOP, s);
        }
        BFormula whilePhrase = x.whilePhrase() == null ? null : condition(x.whilePhrase(), s, "WHILE phrase", "4.2");
        loops.addLast(x);
        BStmt body = statement(x.body(), s);
        loops.removeLast();
        if (letter != null) {
            a.popLetter();
        }
        if (variable instanceof BFormula.ItemRef) {
            controlVariables.removeLast();
        }
        return new BStmt.For(ls, letter, variable, initial, by, then, whilePhrase, body, x.span());
    }

    /**
     * The by-formula: it must be legally addable to the control item, and the sum must be
     * convertible to the control item's type (4.2).
     */
    private BFormula byFormula(Formula by, Type control, Scope s) {
        BFormula b = f.bind(by, s);
        if (b.type() instanceof Type.RealLiteral && (control instanceof Type.Float || control instanceof Type.Fixed)) {
            b = f.coerce(b, control, ' ', Formulas.Site.LOOP, s);
        } else {
            b = f.settle(b, s);
        }
        Type t = b.type();
        if (t.isError() || control.isError()) {
            return b;
        }
        boolean addable;
        boolean convertible;
        switch (control) {
            case Type.Int c -> {
                addable = t instanceof Type.Int;
                convertible = true;
            }
            case Type.Float c -> {
                addable = t instanceof Type.Float;
                convertible = addable && ((Type.Float) t).precision() <= c.precision();
            }
            case Type.Fixed c -> {
                addable = t instanceof Type.Fixed tf && tf.scale() == c.scale();
                convertible = addable && ((Type.Fixed) t).fraction() <= c.fraction();
            }
            default -> {
                addable = false;
                convertible = false;
            }
        }
        if (!addable) {
            // @constraint 4.2/C7
            a.error(by.span(), "the by-formula of type " + t + " cannot be added to the control item of type " + control
                    + " (4.2, 5.1)");
            return new BFormula.Invalid(by.span());
        }
        if (!convertible) {
            // @constraint 4.2/C4 4.2/C5
            a.error(by.span(), "the sum of the by-formula and the control item is not implicitly convertible to the type"
                    + " " + control + " of the control item (4.2)");
            return new BFormula.Invalid(by.span());
        }
        return b;
    }

    // ================================================================== case (4.4)

    private BStmt caseStatement(Stmt.Case x, List<Symbol.Label> ls, Scope s) {
        BFormula sel = f.bindSettled(x.selector(), s);
        Type st = sel.type();
        if (!st.isError() && !(st instanceof Type.Int || st instanceof Type.Bit || st instanceof Type.Char
                || st instanceof Type.Status)) {
            a.error(x.selector().span(), "the case selector is an integer, bit, character or status formula; this one"
                    + " has type " + st + " (4.4)");
            st = Type.ERROR;
        }
        List<BStmt.Alternative> alts = new ArrayList<>();
        List<long[]> ranges = new ArrayList<>();
        List<org.j73.sema.Value> singles = new ArrayList<>();
        int defaults = 0;
        for (Stmt.Alternative alt : x.alternatives()) {
            List<BStmt.CaseRange> rs = new ArrayList<>();
            boolean isDefault = alt.indexes().isEmpty();
            if (isDefault && ++defaults == 2) {
                // @constraint 4.4/C6
                a.error(alt.span(), "a case statement has at most one default option (4.4)");
            }
            for (Stmt.CaseIndex ci : alt.indexes()) {
                BStmt.CaseRange r = caseIndex(ci, st, s, ranges, singles);
                if (r != null) {
                    rs.add(r);
                }
            }
            BStmt body = statement(alt.body(), s);
            alts.add(new BStmt.Alternative(rs, isDefault, body, alt.fallthru()));
        }
        if (defaults == 0 && sel.value() != null && !covered(sel.value(), alts)) {
            // @constraint 4.4/C2
            a.error(x.selector().span(), "the case selector has the value " + sel.value() + ", which no case index"
                    + " represents, and there is no default option (4.4)");
        }
        return new BStmt.Case(ls, sel, alts, labels(x.endLabels(), s), x.span());
    }

    private BStmt.CaseRange caseIndex(Stmt.CaseIndex ci, Type st, Scope s, List<long[]> ranges,
            List<org.j73.sema.Value> singles) {
        // @constraint 4.4/C3
        BFormula lo = f.coerce(f.bind(ci.lower(), s), st, ' ', Formulas.Site.CASE, s);
        BFormula hi = ci.upper() == null ? null : f.coerce(f.bind(ci.upper(), s), st, ' ', Formulas.Site.CASE, s);
        if (lo.type().isError() || (hi != null && hi.type().isError())) {
            return null;
        }
        if (!f.requireCompileTime(lo, "a case index") || (hi != null && !f.requireCompileTime(hi, "a case index"))) {
            return null;
        }
        if (hi != null) {
            if (!(st instanceof Type.Int) && !(st instanceof Type.Status)) {
                a.error(ci.span(), "a case index range is allowed only for integer and status selectors (4.4)");
                return null;
            }
            if (st instanceof Type.Status ss && !ss.list().defaultRepresentation()) {
                // @constraint 4.4/C4
                a.error(ci.span(), "a case index range is legal only if the status type has the default representation"
                        + " (4.4)");
                return null;
            }
        }
        org.j73.sema.Value lv = lo.value();
        org.j73.sema.Value hv = hi == null ? lv : hi.value();
        if (st instanceof Type.Int || st instanceof Type.Status) {
            long l = Dim.ordinal(lv);
            long h = Dim.ordinal(hv);
            if (h < l) {
                // @constraint 4.4/C5
                a.error(ci.span(), "the upper bound of the case index is less than its lower bound (4.4)");
                return null;
            }
            for (long[] r : ranges) {
                if (l <= r[1] && r[0] <= h) {
                    // @constraint 4.4/C1
                    a.error(ci.span(), "this case index designates values that another case index of the case statement"
                            + " also designates (4.4)");
                    return null;
                }
            }
            ranges.add(new long[] {l, h});
        } else {
            for (org.j73.sema.Value v : singles) {
                if (Integer.valueOf(0).equals(Formulas.compare(v, lv))) {
                    // @constraint 4.4/C1
                    a.error(ci.span(), "the case index value " + lv + " occurs twice in the case statement (4.4)");
                    return null;
                }
            }
            singles.add(lv);
        }
        return new BStmt.CaseRange(lv, hv);
    }

    private static boolean covered(org.j73.sema.Value v, List<BStmt.Alternative> alts) {
        for (BStmt.Alternative alt : alts) {
            for (BStmt.CaseRange r : alt.ranges()) {
                Integer lo = Formulas.compare(v, r.lower());
                Integer hi = Formulas.compare(v, r.upper());
                if (lo != null && hi != null && lo >= 0 && hi <= 0) {
                    return true;
                }
            }
        }
        return false;
    }

    // ================================================================== calls and jumps (4.5, 4.7)

    private BStmt call(Stmt.Call x, List<Symbol.Label> ls, Scope s) {
        Symbol sym = s.lookup(x.procedure().key());
        if (sym == null) {
            // @constraint 2.0/C1
            a.error(x.procedure().span(), x.procedure().text() + " is not declared (2.0)");
            return new BStmt.Null(ls, List.of(), x.span());
        }
        a.noteUse(sym, x.procedure());
        if (!(sym instanceof Symbol.Subroutine sub)) {
            a.error(x.procedure().span(), x.procedure().text() + " is " + Declarations.article(sym.kind())
                    + ", not a procedure (4.5)");
            return new BStmt.Null(ls, List.of(), x.span());
        }
        a.ensureSignature(sub);
        if (sub.function) {
            // @constraint 4.5/C1
            a.error(x.procedure().span(), sub.name() + " is a function; a procedure call statement names a procedure"
                    + " (4.5)");
            return new BStmt.Null(ls, List.of(), x.span());
        }
        if (Formulas.isWithin(s, sub) && !sub.recursive()) {
            // @constraint 3.1/C3
            a.warning(x.procedure().span(), "this call of " + sub.name() + " within its own body is a recursive"
                    + " invocation, but " + sub.name() + " is not declared REC (3.1)");
        }
        List<Formula> ins = x.inputs() == null ? List.of() : x.inputs();
        List<Formula> outs = x.outputs() == null ? List.of() : x.outputs();
        Parameters.Bound args = a.parameters.bind(sub, ins, outs, x.span(), s);
        a.noteCall(s, sub);
        Symbol.Label abort = null;
        if (x.abortLabel() != null) {
            abort = jumpTarget(x.abortLabel(), s, "an abort phrase");
        }
        return new BStmt.Call(ls, sub, args == null ? List.of() : args.inputs(),
                args == null ? List.of() : args.outputs(), abort, x.span());
    }

    /** The statement name of a GOTO statement or abort phrase (4.7). */
    private Symbol.Label jumpTarget(Name n, Scope s, String what) {
        Symbol sym = s.lookup(n.key());
        if (!(sym instanceof Symbol.Label l)) {
            // @constraint 4.7/C1
            a.error(n.span(), n.text() + (sym == null ? " is not known in this scope" : " is not a statement name")
                    + " (4.7)");
            return null;
        }
        a.noteUse(l, n);
        checkJumpTarget(l, n, s, what, what.contains("abort") ? "4.5, 4.7" : "4.7");
        return l;
    }

    /**
     * The constraints on the statement name of a GOTO statement, also for abort phrases and actual
     * parameters (4.7, 4.5, 4.2).
     */
    void checkJumpTarget(Symbol.Label l, Name n, Scope s, String what, String sections) {
        Scope here = s.routine();
        if (l.role == Symbol.Role.INPUT) {
            if (l.scope() != here) {
                a.error(n.span(), "the formal statement name " + n.text() + " belongs to an enclosing subroutine ("
                        + sections + ")");
            }
            return;
        }
        if (l.ref || !l.defined || l.scope() != here) {
            // @constraint 4.7/C2
            a.error(n.span(), n.text() + " labels a statement in " + (l.ref || !l.defined ? "another module"
                    : "an enclosing subroutine or program body") + "; it cannot be the target of " + what + " ("
                    + sections + ")");
            return;
        }
        for (Stmt loop : l.loops) {
            if (!loops.contains(loop)) {
                // @constraint 4.7/C3 4.2/C3
                a.error(n.span(), n.text() + " labels a statement within a controlled statement; it can be the target"
                        + " of " + what + " only within that controlled statement (" + sections + ", 4.2)");
                return;
            }
        }
    }

    /** Clears the loop state between routines. */
    void reset() {
        loops.clear();
        controlVariables.clear();
    }
}
