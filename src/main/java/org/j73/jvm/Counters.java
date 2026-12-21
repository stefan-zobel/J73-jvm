package org.j73.jvm;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.j73.lex.TokenKind;
import org.j73.sema.Symbol;
import org.j73.sema.Type;
import org.j73.sema.Value;
import org.j73.sema.bound.BFormula;
import org.j73.sema.bound.BRoutine;
import org.j73.sema.bound.BStmt;

/**
 * The increments of 64-bit counters that need no overflow check.
 *
 * <p>A counter is an item of a signed type of 63 bits (the full range of a {@code long}) that is
 * not a formal parameter, and whose only assignments are constants of magnitude at most 2**52 and
 * increments {@code C = C + K} or {@code C = C - K} by constants of magnitude at most 1024. Starting
 * from such a value, an increment overflows only after more than 2**53 executions of increments,
 * which no run reaches (it would take weeks at billions of increments a second); so the generated
 * code adds without the check, and C2 can turn an increment under a hard-to-predict condition into
 * a conditional move.
 */
final class Counters {

    static final BigInteger MAX_START = BigInteger.ONE.shiftLeft(52);
    static final BigInteger MAX_STEP = BigInteger.valueOf(1024);

    private final Map<Symbol, Boolean> ok = new HashMap<>();
    private final Map<BFormula, Symbol> increments = new IdentityHashMap<>();
    private final java.util.function.Function<Symbol, Symbol> def;

    /**
     * @param exclude the items that are written in other ways the walk does not see (in storage,
     *                in a box, formal parameters)
     */
    Counters(List<BRoutine> routines, java.util.function.Function<Symbol, Symbol> def,
            java.util.function.Predicate<Symbol.Item> exclude) {
        this.def = def;
        Map<BFormula, Symbol> candidates = new IdentityHashMap<>();
        for (BRoutine r : routines) {
            new Walk() {
                @Override
                void statement(BStmt s) {
                    switch (s) {
                        case BStmt.Assign a -> assign(a, candidates);
                        case BStmt.For f -> {
                            if (f.variable() instanceof BFormula.ItemRef ir) {
                                ok.put(def.apply(ir.item()), false);
                            }
                        }
                        default -> {
                        }
                    }
                    super.statement(s);
                }

                @Override
                void call(Symbol.Subroutine callee, List<BFormula> ins, List<BFormula> outs) {
                    for (BFormula o : outs) {
                        if (o instanceof BFormula.ItemRef ir) {
                            ok.put(def.apply(ir.item()), false);
                        }
                    }
                    // an input bound by reference is in a box, which {@code exclude} rules out
                    super.call(callee, ins, outs);
                }

                @Override
                void formula(BFormula f) {
                    if (f instanceof BFormula.Intrinsic i && (i.function() == TokenKind.LOC)) {
                        for (BFormula x : i.arguments()) {
                            if (x instanceof BFormula.ItemRef ir) {
                                ok.put(def.apply(ir.item()), false);
                            }
                        }
                    }
                    super.formula(f);
                }
            }.routine(r);
        }
        for (Map.Entry<Symbol, Boolean> e : ok.entrySet()) {
            if (e.getValue() && e.getKey() instanceof Symbol.Item it && (exclude.test(it) || !counterType(it)
                    || it.formal() || !presetOk(it))) {
                e.setValue(false);
            }
        }
        for (Map.Entry<BFormula, Symbol> e : candidates.entrySet()) {
            if (ok.getOrDefault(e.getValue(), false)) {
                increments.put(e.getKey(), e.getValue());
            }
        }
    }

    /** Whether a formula is the increment of a counter, which needs no overflow check. */
    boolean unchecked(BFormula f) {
        return increments.containsKey(f);
    }

    private static boolean counterType(Symbol.Item it) {
        return it.type instanceof Type.Int t && t.signed() && t.size() >= 63;
    }

    private static boolean presetOk(Symbol.Item it) {
        if (it.presetValue == null) {
            return true;
        }
        Value v = it.presetValue.value();
        if (v == null && it.presetValue instanceof BFormula.Implicit i) {
            v = i.operand().value();
        }
        return v instanceof Value.Int i && i.value().abs().compareTo(MAX_START) <= 0;
    }

    private void assign(BStmt.Assign a, Map<BFormula, Symbol> candidates) {
        BFormula src = a.source() instanceof BFormula.Implicit imp ? imp.operand() : a.source();
        for (BFormula t : a.targets()) {
            if (!(t instanceof BFormula.ItemRef ir) || ir.pointer() != null) {
                continue;
            }
            Symbol x = def.apply(ir.item());
            boolean good;
            Value v = src.value();
            if (v != null) {
                good = v instanceof Value.Int i && i.value().abs().compareTo(MAX_START) <= 0;
            } else if (a.targets().size() == 1 && increment(src, x)) {
                good = true;
                candidates.put(src, x);
            } else {
                good = false;
            }
            ok.merge(x, good, Boolean::logicalAnd);
        }
    }

    /** Whether a formula is X + K, K + X or X - K for a small constant K. */
    private boolean increment(BFormula f, Symbol x) {
        if (!(f instanceof BFormula.Binary b) || (b.operator() != TokenKind.PLUS && b.operator() != TokenKind.MINUS)) {
            return false;
        }
        BFormula l = strip(b.left());
        BFormula r = strip(b.right());
        if (isItem(l, x) && small(r)) {
            return true;
        }
        return b.operator() == TokenKind.PLUS && isItem(r, x) && small(l);
    }

    private static BFormula strip(BFormula f) {
        return f instanceof BFormula.Implicit i ? strip(i.operand()) : f;
    }

    private boolean isItem(BFormula f, Symbol x) {
        return f instanceof BFormula.ItemRef ir && ir.pointer() == null && def.apply(ir.item()) == x;
    }

    private static boolean small(BFormula f) {
        return f.value() instanceof Value.Int i && i.value().abs().compareTo(MAX_STEP) <= 0;
    }

    /** The names of the counters found (for tests). */
    Set<Symbol> counters() {
        Set<Symbol> s = new java.util.HashSet<>();
        for (Map.Entry<Symbol, Boolean> e : ok.entrySet()) {
            if (e.getValue()) {
                s.add(e.getKey());
            }
        }
        return s;
    }

    static List<BRoutine> all(ProgramIndex prog) {
        List<BRoutine> all = new ArrayList<>(prog.routines.values());
        if (prog.main != null && !all.contains(prog.main)) {
            all.add(prog.main);
        }
        return all;
    }
}
