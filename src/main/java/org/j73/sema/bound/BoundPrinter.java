package org.j73.sema.bound;

import java.util.List;
import java.util.stream.Collectors;
import org.j73.sema.Analysis;
import org.j73.sema.Scope;
import org.j73.sema.Symbol;
import org.j73.sema.Types;

/** Prints a bound tree for inspection: the declared names with their types, and the typed statements. */
public final class BoundPrinter {

    private final StringBuilder sb = new StringBuilder();

    private BoundPrinter() {}

    public static String print(Analysis a) {
        BoundPrinter p = new BoundPrinter();
        for (BModule m : a.modules()) {
            p.line(0, "MODULE " + m.module().getClass().getSimpleName());
            p.scope(1, m.scope());
            if (m.body() != null) {
                p.routine(1, "PROGRAM-BODY", m.body());
            }
            for (BRoutine r : m.subroutines()) {
                p.routine(1, "SUBROUTINE " + r.subroutine().name(), r);
            }
        }
        if (a.fragment() != null) {
            p.routine(0, "FRAGMENT", a.fragment());
        }
        if (a.formula() != null) {
            p.line(0, "FORMULA " + formula(a.formula()));
        }
        return p.sb.toString();
    }

    private void line(int indent, String text) {
        sb.append("  ".repeat(indent)).append(text).append('\n');
    }

    private void scope(int indent, Scope s) {
        for (Symbol sym : s.symbols()) {
            if (sym.scope() != s) {
                continue;
            }
            line(indent, symbol(sym));
        }
    }

    private static String symbol(Symbol sym) {
        String extra = switch (sym) {
            case Symbol.Item i -> i.type + " " + i.alloc + (i.value != null ? " = " + i.value : "");
            case Symbol.Table t -> Types.typeOf(t) + " " + t.alloc + " words/entry " + t.shape.wordsPerEntry;
            case Symbol.TableItem i -> i.type + " word " + i.word + " bit " + i.bit + " bits " + i.bits;
            case Symbol.Block b -> b.alloc + " words " + b.shape.contents().words;
            case Symbol.TypeName t -> t.typeKind == Symbol.TypeName.Kind.ITEM ? t.itemType.toString() : "";
            case Symbol.Subroutine s -> (s.function ? s.result + " " : "") + "(" + s.inputs + " : " + s.outputs + ")";
            default -> "";
        };
        return sym.kind() + " " + sym.name() + (extra.isEmpty() ? "" : " " + extra);
    }

    private void routine(int indent, String title, BRoutine r) {
        line(indent, title);
        scope(indent + 1, r.scope());
        for (BStmt st : r.statements()) {
            statement(indent + 1, st);
        }
        for (BRoutine n : r.nested()) {
            routine(indent + 1, "SUBROUTINE " + n.subroutine().name(), n);
        }
    }

    private void statement(int indent, BStmt st) {
        String labels = st.labels().stream().map(l -> l.name() + ": ").collect(Collectors.joining());
        switch (st) {
            case BStmt.Assign a -> line(indent, labels + list(a.targets()) + " = " + formula(a.source()));
            case BStmt.While w -> {
                line(indent, labels + "WHILE " + formula(w.condition()));
                statement(indent + 1, w.body());
            }
            case BStmt.For f -> {
                String control = f.letter() != null ? f.letter() + ":" + f.letter().type : formula(f.variable());
                line(indent, labels + "FOR " + control + " = " + formula(f.initial())
                        + (f.by() != null ? " BY " + formula(f.by()) : "")
                        + (f.then() != null ? " THEN " + formula(f.then()) : "")
                        + (f.whilePhrase() != null ? " WHILE " + formula(f.whilePhrase()) : ""));
                statement(indent + 1, f.body());
            }
            case BStmt.If i -> {
                line(indent, labels + "IF " + formula(i.condition()));
                statement(indent + 1, i.then());
                if (i.otherwise() != null) {
                    line(indent, "ELSE");
                    statement(indent + 1, i.otherwise());
                }
            }
            case BStmt.Case c -> {
                line(indent, labels + "CASE " + formula(c.selector()));
                for (BStmt.Alternative alt : c.alternatives()) {
                    line(indent + 1, alt.isDefault() ? "(DEFAULT)" : alt.ranges().stream()
                            .map(r -> r.lower().equals(r.upper()) ? r.lower().toString() : r.lower() + ":" + r.upper())
                            .collect(Collectors.joining(", ", "(", ")")) + (alt.fallthru() ? " FALLTHRU" : ""));
                    statement(indent + 2, alt.body());
                }
            }
            case BStmt.Call c -> line(indent, labels + "CALL " + c.procedure().name() + "(" + list(c.inputs()) + " : "
                    + list(c.outputs()) + ")" + (c.abortLabel() != null ? " ABORT " + c.abortLabel().name() : ""));
            case BStmt.Return r -> line(indent, labels + "RETURN");
            case BStmt.Goto g -> line(indent, labels + "GOTO " + (g.target() == null ? "?" : g.target().name()));
            case BStmt.Exit e -> line(indent, labels + "EXIT");
            case BStmt.Stop s -> line(indent, labels + "STOP" + (s.code() != null ? " " + formula(s.code()) : ""));
            case BStmt.Abort a -> line(indent, labels + "ABORT");
            case BStmt.Null n -> line(indent, labels + ";");
            case BStmt.Compound c -> {
                line(indent, labels + "BEGIN");
                for (BStmt x : c.statements()) {
                    statement(indent + 1, x);
                }
                line(indent, "END");
            }
        }
    }

    private static String list(List<BFormula> fs) {
        return fs.stream().map(BoundPrinter::formula).collect(Collectors.joining(", "));
    }

    /** A formula with the types of its parts: {@code (AA:U 31 + 1:S 31):S 31}. */
    public static String formula(BFormula f) {
        if (f == null) {
            return "-";
        }
        String body = switch (f) {
            case BFormula.Literal l -> String.valueOf(l.value());
            case BFormula.ItemRef i -> i.item().name() + (i.pointer() != null ? " @ " + formula(i.pointer()) : "");
            case BFormula.TableRef t -> t.table().name() + subscript(t.subscript())
                    + (t.pointer() != null ? " @ " + formula(t.pointer()) : "");
            case BFormula.TableItemRef t -> t.item().name() + subscript(t.subscript())
                    + (t.pointer() != null ? " @ " + formula(t.pointer()) : "");
            case BFormula.BlockRef b -> b.block().name();
            case BFormula.Deref d -> "@(" + formula(d.pointer()) + ")" + subscript(d.subscript());
            case BFormula.LetterRef l -> String.valueOf(l.letter());
            case BFormula.FunctionResult r -> r.function().name();
            case BFormula.Call c -> c.function().name() + "(" + list(c.inputs()) + (c.outputs().isEmpty() ? ""
                    : " : " + list(c.outputs())) + ")";
            case BFormula.Intrinsic i -> i.function() + "(" + list(i.arguments()) + ")";
            case BFormula.MachineParameter p -> p.name() + (p.arguments().isEmpty() ? "" : "(" + list(p.arguments()) + ")");
            case BFormula.Unary u -> u.operator().display().replace("'", "") + " " + formula(u.operand());
            case BFormula.Binary b -> "(" + formula(b.left()) + " " + b.operator().display().replace("'", "") + " "
                    + formula(b.right()) + ")";
            case BFormula.Convert c -> "(*" + c.target() + "*)(" + formula(c.operand()) + ")";
            case BFormula.Rep r -> "REP(" + formula(r.operand()) + ")";
            case BFormula.Implicit i -> "implicit(" + formula(i.operand()) + ")";
            case BFormula.NameArg n -> n.symbol().name();
            case BFormula.Invalid x -> "?";
        };
        String value = f.value() != null && !(f instanceof BFormula.Literal) ? " =" + f.value() : "";
        return body + ":" + f.type() + value;
    }

    private static String subscript(List<BFormula> sub) {
        return sub == null ? "" : "(" + list(sub) + ")";
    }
}
