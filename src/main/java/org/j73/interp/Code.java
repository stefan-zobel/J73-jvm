package org.j73.interp;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.j73.sema.Symbol;
import org.j73.sema.bound.BFormula;
import org.j73.sema.bound.BRoutine;
import org.j73.sema.bound.BStmt;
import org.j73.source.Span;

/**
 * The statements of a routine lowered to a flat list of instructions with jumps (1589C 4). Loops
 * follow the algorithm of 4.2; the alternatives of a case statement follow one another, so that
 * FALLTHRU continues with the next one (4.4).
 */
final class Code {

    /** An instruction; jump targets are instruction indices. */
    abstract static sealed class Instr {
        final Span span;

        Instr(Span span) {
            this.span = span;
        }
    }

    static final class Assign extends Instr {
        final BStmt.Assign stmt;

        Assign(BStmt.Assign stmt) {
            super(stmt.span());
            this.stmt = stmt;
        }
    }

    static final class Call extends Instr {
        final BStmt.Call stmt;

        Call(BStmt.Call stmt) {
            super(stmt.span());
            this.stmt = stmt;
        }
    }

    static final class Jump extends Instr {
        int target;

        Jump(Span span) {
            super(span);
        }
    }

    /** Jumps if the condition is FALSE. */
    static final class Branch extends Instr {
        final BFormula condition;
        int target;

        Branch(BFormula condition, Span span) {
            super(span);
            this.condition = condition;
        }
    }

    /** Step 1 of a loop: the initial value is assigned to the control item (4.2). */
    static final class ForInit extends Instr {
        final BStmt.For loop;

        ForInit(BStmt.For loop) {
            super(loop.span());
            this.loop = loop;
        }
    }

    /** Step 4 of a loop: the by- or then-phrase (4.2). */
    static final class ForStep extends Instr {
        final BStmt.For loop;

        ForStep(BStmt.For loop) {
            super(loop.span());
            this.loop = loop;
        }
    }

    /** The end of a loop with a control letter: the letter becomes inaccessible (4.2). */
    static final class ForEnd extends Instr {
        final BStmt.For loop;

        ForEnd(BStmt.For loop) {
            super(loop.span());
            this.loop = loop;
        }
    }

    static final class Case extends Instr {
        final BStmt.Case stmt;
        final int[] targets;
        int defaultTarget = -1;
        int end;

        Case(BStmt.Case stmt) {
            super(stmt.span());
            this.stmt = stmt;
            this.targets = new int[stmt.alternatives().size()];
        }
    }

    static final class Return extends Instr {
        Return(Span span) {
            super(span);
        }
    }

    static final class Stop extends Instr {
        final BFormula code;

        Stop(BFormula code, Span span) {
            super(span);
            this.code = code;
        }
    }

    static final class Abort extends Instr {
        Abort(Span span) {
            super(span);
        }
    }

    /** A GOTO to a formal statement-name parameter (4.7). */
    static final class GotoFormal extends Instr {
        final Symbol.Label label;

        GotoFormal(Symbol.Label label, Span span) {
            super(span);
            this.label = label;
        }
    }

    final Instr[] instructions;
    final Map<Symbol.Label, Integer> labels;

    private Code(Instr[] instructions, Map<Symbol.Label, Integer> labels) {
        this.instructions = instructions;
        this.labels = labels;
    }

    int label(Symbol.Label l) {
        Integer pc = labels.get(l);
        if (pc == null) {
            throw new IllegalStateException("no statement labelled " + l.name());
        }
        return pc;
    }

    // ================================================================== lowering

    static Code lower(BRoutine r) {
        Lowering l = new Lowering();
        for (BStmt s : r.statements()) {
            l.statement(s);
        }
        for (Symbol.Label lab : r.labels()) {
            l.labels.put(lab, l.out.size());
        }
        l.patch();
        return new Code(l.out.toArray(new Instr[0]), l.labels);
    }

    private static final class Lowering {
        final List<Instr> out = new ArrayList<>();
        final Map<Symbol.Label, Integer> labels = new HashMap<>();
        final Map<Jump, Symbol.Label> gotos = new HashMap<>();
        /** The EXIT jumps of the enclosing loops. */
        final Deque<List<Jump>> exits = new ArrayDeque<>();

        void patch() {
            for (Map.Entry<Jump, Symbol.Label> e : gotos.entrySet()) {
                Integer pc = labels.get(e.getValue());
                if (pc == null) {
                    throw new IllegalStateException("no statement labelled " + e.getValue().name());
                }
                e.getKey().target = pc;
            }
        }

        void statement(BStmt s) {
            for (Symbol.Label l : s.labels()) {
                labels.put(l, out.size());
            }
            switch (s) {
                case BStmt.Assign a -> out.add(new Assign(a));
                case BStmt.Call c -> out.add(new Call(c));
                case BStmt.If i -> {
                    Branch b = new Branch(i.condition(), i.span());
                    out.add(b);
                    statement(i.then());
                    if (i.otherwise() != null) {
                        Jump j = new Jump(i.span());
                        out.add(j);
                        b.target = out.size();
                        statement(i.otherwise());
                        j.target = out.size();
                    } else {
                        b.target = out.size();
                    }
                }
                case BStmt.While wh -> {
                    int top = out.size();
                    Branch b = new Branch(wh.condition(), wh.span());
                    out.add(b);
                    exits.push(new ArrayList<>());
                    statement(wh.body());
                    Jump back = new Jump(wh.span());
                    back.target = top;
                    out.add(back);
                    b.target = out.size();
                    for (Jump j : exits.pop()) {
                        j.target = out.size();
                    }
                }
                case BStmt.For f -> {
                    out.add(new ForInit(f));
                    int top = out.size();
                    Branch b = null;
                    if (f.whilePhrase() != null) {
                        b = new Branch(f.whilePhrase(), f.span());
                        out.add(b);
                    }
                    exits.push(new ArrayList<>());
                    statement(f.body());
                    out.add(new ForStep(f));
                    Jump back = new Jump(f.span());
                    back.target = top;
                    out.add(back);
                    int end = out.size();
                    if (b != null) {
                        b.target = end;
                    }
                    for (Jump j : exits.pop()) {
                        j.target = end;
                    }
                    if (f.letter() != null) {
                        out.add(new ForEnd(f));
                    }
                }
                case BStmt.Case c -> {
                    Case ci = new Case(c);
                    out.add(ci);
                    List<Jump> ends = new ArrayList<>();
                    for (int i = 0; i < c.alternatives().size(); i++) {
                        BStmt.Alternative alt = c.alternatives().get(i);
                        ci.targets[i] = out.size();
                        if (alt.isDefault()) {
                            ci.defaultTarget = out.size();
                        }
                        statement(alt.body());
                        if (!alt.fallthru()) {
                            Jump j = new Jump(c.span());
                            out.add(j);
                            ends.add(j);
                        }
                    }
                    for (Symbol.Label l : c.endLabels()) {
                        labels.put(l, out.size());
                    }
                    ci.end = out.size();
                    for (Jump j : ends) {
                        j.target = out.size();
                    }
                }
                case BStmt.Return r -> out.add(new Return(r.span()));
                case BStmt.Goto g -> {
                    if (g.target() != null && g.target().role == Symbol.Role.INPUT) {
                        out.add(new GotoFormal(g.target(), g.span()));
                    } else {
                        Jump j = new Jump(g.span());
                        out.add(j);
                        gotos.put(j, g.target());
                    }
                }
                case BStmt.Exit e -> {
                    Jump j = new Jump(e.span());
                    out.add(j);
                    if (!exits.isEmpty()) {
                        exits.peek().add(j);
                    }
                }
                case BStmt.Stop st -> out.add(new Stop(st.code(), st.span()));
                case BStmt.Abort a -> out.add(new Abort(a.span()));
                case BStmt.Null n -> {
                    for (Symbol.Label l : n.endLabels()) {
                        labels.put(l, out.size());
                    }
                }
                case BStmt.Compound c -> {
                    for (BStmt x : c.statements()) {
                        statement(x);
                    }
                    for (Symbol.Label l : c.endLabels()) {
                        labels.put(l, out.size());
                    }
                }
            }
        }
    }
}
