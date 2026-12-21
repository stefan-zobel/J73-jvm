package org.j73.jvm;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.j73.lex.TokenKind;
import org.j73.sema.Symbol;
import org.j73.sema.Value;
import org.j73.sema.bound.BFormula;
import org.j73.sema.bound.BRoutine;
import org.j73.sema.bound.BStmt;

/**
 * Which runs of statements of a program body become methods of their own: the result maps the
 * first statement of each run to the number of statements in it.
 *
 * <p>A run can leave its method only through RETURN, EXIT and GOTO, which the method reports to
 * its caller as a status; so a run qualifies only if every GOTO to a statement name inside it (and
 * every abort phrase naming one) is inside it too.
 */
final class Cuts {

    /** The size in bytes that a method should stay below; HotSpot does not compile methods above 8000 bytes. */
    static final int BUDGET = 7000;

    private final BRoutine routine;
    /** The number of GOTO statements and abort phrases that name each statement name of the body. */
    private final Map<Symbol.Label, Integer> uses = new HashMap<>();
    private final Map<BStmt, Integer> plan = new IdentityHashMap<>();
    private final Map<BStmt, Integer> sizes = new IdentityHashMap<>();
    private double bytesPerNode;
    private int budget;

    Cuts(BRoutine routine) {
        this.routine = routine;
        for (BStmt s : routine.statements()) {
            countUses(s, uses);
        }
    }

    /**
     * Each loop of the body (outside other loops) as a method of its own, and each innermost loop
     * nested in at least two loops, or in one loop when it indexes a table or a string with a step
     * of one: the JIT then compiles the hottest loop as part of a method that is invoked many
     * times, rather than by on-stack replacement of a running frame, which optimizes its index
     * checks less well (a matrix product 600 to 300 ms, a bubble sort 310 to 210 ms). Other loops
     * nested in one loop stay: they gain nothing and pay for the invocation (a bit count 9 %).
     */
    Map<BStmt, Integer> loops() {
        loops(routine.statements());
        return plan;
    }

    private static boolean loop(BStmt s) {
        return s instanceof BStmt.While || s instanceof BStmt.For;
    }

    private void loops(List<BStmt> list) {
        for (int i = 0; i < list.size(); i++) {
            BStmt s = list.get(i);
            if (loop(s) && valid(list, i, i + 1)) {
                plan.put(s, 1);
                for (List<BStmt> child : children(s)) {
                    innerLoops(child, 1);
                }
            } else {
                for (List<BStmt> child : children(s)) {
                    loops(child);
                }
            }
        }
    }

    /** The innermost loops of a list of statements nested in {@code depth} loops, when depth is at least 2. */
    private void innerLoops(List<BStmt> list, int depth) {
        for (int i = 0; i < list.size(); i++) {
            BStmt s = list.get(i);
            int d = loop(s) ? depth + 1 : depth;
            if (loop(s) && (depth >= 2 || depth == 1 && unitStep(s) && indexes(s)) && !containsLoop(s)
                    && valid(list, i, i + 1)) {
                plan.put(s, 1);
                continue;
            }
            for (List<BStmt> child : children(s)) {
                innerLoops(child, d);
            }
        }
    }

    /** Whether a loop is a WHILE loop or a FOR loop whose step is the constant 1 or -1 (or absent). */
    private static boolean unitStep(BStmt s) {
        if (!(s instanceof BStmt.For f)) {
            return true;
        }
        if (f.then() != null) {
            return false;
        }
        if (f.by() == null) {
            return true;
        }
        BFormula by = f.by();
        while (by instanceof BFormula.Implicit imp) {
            by = imp.operand();
        }
        while (by instanceof BFormula.Convert cv) {
            by = cv.operand();
        }
        return by instanceof BFormula.Literal lit && lit.value() instanceof Value.Int v
                && v.value().abs().equals(java.math.BigInteger.ONE);
    }

    /** Whether a statement subscripts a table or takes a substring (BYTE or BIT). */
    private static boolean indexes(BStmt s) {
        boolean[] found = {false};
        new Walk() {
            @Override
            void formula(BFormula f) {
                if (f instanceof BFormula.TableItemRef r && r.subscript() != null && !r.subscript().isEmpty()
                        || f instanceof BFormula.TableRef t && t.subscript() != null && !t.subscript().isEmpty()
                        || f instanceof BFormula.Intrinsic i
                                && (i.function() == TokenKind.BYTE
                                        || i.function() == TokenKind.BIT)) {
                    found[0] = true;
                }
                super.formula(f);
            }
        }.statement(s);
        return found[0];
    }

    private static boolean containsLoop(BStmt s) {
        for (List<BStmt> child : children(s)) {
            for (BStmt x : child) {
                if (loop(x) || containsLoop(x)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Every statement that qualifies as a run of its own (a test of the mechanism). */
    Map<BStmt, Integer> every() {
        every(routine.statements());
        return plan;
    }

    private void every(List<BStmt> list) {
        for (int i = 0; i < list.size(); i++) {
            if (valid(list, i, i + 1)) {
                plan.put(list.get(i), 1);
            }
            for (List<BStmt> child : children(list.get(i))) {
                every(child);
            }
        }
    }

    /**
     * Runs whose estimated size stays within {@code budget} bytes, estimating {@code bytesPerNode}
     * bytes for each node of the bound tree; a statement too large for a run of its own stays and
     * its own statements are cut.
     */
    Map<BStmt, Integer> sized(double bytesPerNode, int budget) {
        this.bytesPerNode = bytesPerNode;
        this.budget = budget;
        sizedList(routine.statements(), true);
        return plan;
    }

    private void sizedList(List<BStmt> list, boolean top) {
        long total = 0;
        for (BStmt s : list) {
            total += size(s);
        }
        if (!top && total <= budget) {
            return;
        }
        int i = 0;
        while (i < list.size()) {
            BStmt s = list.get(i);
            if (size(s) > budget) {
                for (List<BStmt> child : children(s)) {
                    sizedList(child, false);
                }
                i++;
                continue;
            }
            int j = i;
            long acc = 0;
            while (j < list.size() && acc + size(list.get(j)) <= budget) {
                acc += size(list.get(j));
                j++;
            }
            while (j > i && !valid(list, i, j)) {
                j--;
            }
            if (j == i) {
                for (List<BStmt> child : children(s)) {
                    sizedList(child, false);
                }
                i++;
                continue;
            }
            plan.put(s, j - i);
            i = j;
        }
    }

    private long size(BStmt s) {
        Integer known = sizes.get(s);
        if (known == null) {
            int[] n = {0};
            new Walk() {
                @Override
                void statement(BStmt x) {
                    n[0]++;
                    super.statement(x);
                }

                @Override
                void formula(BFormula f) {
                    if (f != null) {
                        n[0]++;
                    }
                    super.formula(f);
                }
            }.statement(s);
            known = n[0];
            sizes.put(s, known);
        }
        return (long) Math.ceil(known * bytesPerNode);
    }

    /** Whether statements {@code from} to {@code to} (exclusive) of a list qualify as a run. */
    private boolean valid(List<BStmt> list, int from, int to) {
        Map<Symbol.Label, Integer> inside = new HashMap<>();
        Map<Symbol.Label, Boolean> defined = new HashMap<>();
        for (int i = from; i < to; i++) {
            countUses(list.get(i), inside);
            defineLabels(list.get(i), defined);
        }
        for (Symbol.Label l : defined.keySet()) {
            if (!inside.getOrDefault(l, 0).equals(uses.getOrDefault(l, 0))) {
                return false;
            }
        }
        return true;
    }

    /** The statement lists directly inside a statement (a single statement counts as a list of one). */
    static List<List<BStmt>> children(BStmt s) {
        return switch (s) {
            case BStmt.Compound c -> List.of(c.statements());
            case BStmt.If i -> i.otherwise() == null ? List.of(List.of(i.then()))
                    : List.of(List.of(i.then()), List.of(i.otherwise()));
            case BStmt.While w -> List.of(List.of(w.body()));
            case BStmt.For f -> List.of(List.of(f.body()));
            case BStmt.Case c -> c.alternatives().stream().map(a -> List.of(a.body())).toList();
            default -> List.of();
        };
    }

    private static void countUses(BStmt s, Map<Symbol.Label, Integer> into) {
        new Walk() {
            @Override
            void name(Symbol sym, BFormula where) {
                if (sym instanceof Symbol.Label l && where == null) {
                    into.merge(l, 1, Integer::sum);
                }
            }
        }.statement(s);
    }

    /** The statement names a statement defines, also inside it. */
    static void defineLabels(BStmt s, Map<Symbol.Label, Boolean> into) {
        for (Symbol.Label l : s.labels()) {
            into.put(l, true);
        }
        switch (s) {
            case BStmt.Null n -> n.endLabels().forEach(l -> into.put(l, true));
            case BStmt.Compound c -> c.endLabels().forEach(l -> into.put(l, true));
            case BStmt.Case c -> c.endLabels().forEach(l -> into.put(l, true));
            default -> {
            }
        }
        for (List<BStmt> child : children(s)) {
            for (BStmt x : child) {
                defineLabels(x, into);
            }
        }
    }
}
