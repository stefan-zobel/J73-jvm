package org.j73.interp;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.j73.corpus.Tsv;
import org.j73.engine.InterpEngine;
import org.j73.parse.FrontEnd;
import org.j73.parse.ParseResult;
import org.j73.sema.Analysis;
import org.j73.sema.Scope;
import org.j73.sema.Symbol;
import org.j73.sema.Type;
import org.j73.sema.Value;
import org.j73.sema.ValueOps;
import org.j73.sema.bound.BFormula;
import org.j73.sema.bound.BModule;
import org.j73.sema.bound.BRoutine;
import org.j73.sema.bound.BStmt;
import org.j73.spi.Profile;
import org.j73.spi.SourceSet;
import org.j73.spi.StartSymbol;
import org.j73.testing.TestData;
import org.junit.jupiter.api.Test;

/**
 * The internal oracle of the interpreter: every formula of the corpus whose value the semantic
 * analysis computes at compile time must have the same value when the interpreter evaluates it
 * (both use the rules of {@link ValueOps}, but the interpreter computes from the operands at run
 * time, through the machine representation of stored constants).
 */
class FoldingConsistencyTest {

    private int compared;
    private final List<String> problems = new ArrayList<>();

    @Test
    void foldedValuesAgreeWithTheInterpreter() throws IOException {
        Map<String, String> profiles = new java.util.HashMap<>();
        Map<String, String> starts = new java.util.HashMap<>();
        Map<String, String> docFiles = new java.util.HashMap<>();
        for (Map<String, String> r : Tsv.read(TestData.root().resolve("doc/cases.tsv")).rows()) {
            docFiles.put(r.get("id"), r.get("file"));
            profiles.put("doc/" + r.get("file"), r.get("profile"));
            starts.put("doc/" + r.get("file"), r.get("start").replace("?", ""));
        }
        for (Map<String, String> r : Tsv.read(TestData.root().resolve("accept/expected.tsv")).rows()) {
            profiles.put("accept/" + r.get("case"), r.get("profile"));
            starts.put("accept/" + r.get("case"), r.get("start"));
        }
        List<Path> files;
        try (Stream<Path> s = Files.walk(TestData.root())) {
            files = s.filter(p -> p.toString().endsWith(".jov")).sorted().toList();
        }
        for (Path p : files) {
            String rel = TestData.root().relativize(p).toString().replace('\\', '/');
            String text = Files.readString(p, StandardCharsets.UTF_8);
            Profile profile = profile(profiles.get(rel));
            List<StartSymbol> order = new ArrayList<>();
            String start = starts.get(rel);
            if (start != null && !start.isEmpty()) {
                try {
                    order.add(StartSymbol.valueOf(start));
                } catch (IllegalArgumentException e) {
                    // not a start symbol name
                }
            }
            order.addAll(List.of(StartSymbol.MODULE, StartSymbol.STATEMENTS, StartSymbol.DECLARATIONS,
                    StartSymbol.FORMULA));
            for (StartSymbol st : order) {
                if (check(rel, text, st, profile)) {
                    break;
                }
            }
        }
        Tsv expr = Tsv.read(TestData.root().resolve("expr/expr.tsv"));
        for (Map<String, String> r : expr.rows()) {
            String decls = r.get("decls").isEmpty() ? "" : Files.readString(TestData.root().resolve("doc")
                    .resolve(docFiles.get(r.get("decls"))), StandardCharsets.UTF_8);
            check(r.get("id"), decls + "\n" + r.get("formula"), StartSymbol.FORMULA, profile(r.get("profile")));
        }
        Tsv wb = Tsv.read(TestData.root().resolve("workbook/exercises.tsv"));
        for (Map<String, String> r : wb.rows()) {
            String kind = r.get("kind");
            if (!kind.equals("expr") && !kind.equals("exec") && !kind.equals("check")) {
                continue;
            }
            StringBuilder decls = new StringBuilder();
            for (String d : r.get("decls").split("\\s+")) {
                if (!d.isEmpty() && docFiles.containsKey(d)) {
                    decls.append(Files.readString(TestData.root().resolve("doc").resolve(docFiles.get(d)),
                            StandardCharsets.UTF_8)).append('\n');
                }
            }
            String in = r.get("input").replace("\\n", "\n");
            if (in.startsWith("@")) {
                String f = docFiles.get(in.substring(1).strip());
                if (f == null) {
                    continue;
                }
                in = Files.readString(TestData.root().resolve("doc").resolve(f), StandardCharsets.UTF_8);
            }
            StartSymbol st = kind.equals("expr") ? StartSymbol.FORMULA : kind.equals("exec") ? StartSymbol.STATEMENTS
                    : null;
            if (st == null) {
                try {
                    st = StartSymbol.valueOf(r.get("query"));
                } catch (IllegalArgumentException e) {
                    continue;
                }
            }
            check(r.get("id"), decls + in, st, profile(r.get("profile")));
        }
        System.out.println("folding consistency: " + compared + " folded formulas compared, " + problems.size()
                + " problems");
        assertTrue(problems.isEmpty(), String.join("\n", problems));
        assertTrue(compared >= 300, "only " + compared + " folded formulas found");
    }

    private final Map<String, Profile> loaded = new java.util.HashMap<>();

    private Profile profile(String name) throws IOException {
        String n = name == null || name.isBlank() ? "j73-32" : name.strip();
        Profile p = loaded.get(n);
        if (p == null) {
            p = TestData.profile(n);
            loaded.put(n, p);
        }
        return p;
    }

    /** Analyzes a text; if it has no errors, compares its folded formulas. */
    private boolean check(String id, String text, StartSymbol start, Profile profile) {
        FrontEnd front = new FrontEnd(SourceSet.of(id, text));
        ParseResult r;
        Analysis a;
        try {
            r = front.parse(start);
            if (r.hasErrors()) {
                return false;
            }
            a = InterpEngine.analyze(front, r, profile);
        } catch (RuntimeException e) {
            return false;
        }
        if (a.hasErrors()) {
            return false;
        }
        Execution.Session session;
        try {
            session = new Execution.Session(a, profile);
        } catch (RuntimeException e) {
            return true;
        }
        Consumer<BFormula> visit = f -> compare(id, session, f);
        for (BModule m : a.modules()) {
            scope(m.scope(), visit);
            if (m.body() != null) {
                routine(m.body(), visit);
            }
            for (BRoutine x : m.subroutines()) {
                routine(x, visit);
            }
        }
        if (a.fragment() != null) {
            routine(a.fragment(), visit);
        }
        if (a.formula() != null) {
            formula(a.formula(), visit, false);
        }
        return true;
    }

    private void compare(String id, Execution.Session session, BFormula f) {
        Value folded = f.value();
        if (folded == null || f instanceof BFormula.Literal || f instanceof BFormula.MachineParameter) {
            return;
        }
        compared++;
        Value actual;
        try {
            actual = session.evaluate(f);
        } catch (RuntimeException e) {
            problems.add(id + ": " + org.j73.sema.bound.BoundPrinter.formula(f) + " folds to " + folded
                    + ", the interpreter fails: " + e.getMessage());
            return;
        }
        if (!same(folded, actual)) {
            problems.add(id + ": " + org.j73.sema.bound.BoundPrinter.formula(f) + " folds to " + folded
                    + ", the interpreter computes " + actual);
        }
    }

    private static boolean same(Value x, Value y) {
        Integer c = ValueOps.compare(x, y);
        if (x instanceof Value.Bits a && y instanceof Value.Bits b) {
            return a.size() == b.size() && a.bits().equals(b.bits());
        }
        if (x instanceof Value.Chars a && y instanceof Value.Chars b) {
            return a.value().equals(b.value());
        }
        return c != null && c == 0;
    }

    private static void scope(Scope s, Consumer<BFormula> visit) {
        for (Symbol sym : s.symbols()) {
            if (sym instanceof Symbol.Item i && i.presetValue != null && sym.scope() == s) {
                formula(i.presetValue, visit, false);
            }
        }
    }

    private static void routine(BRoutine r, Consumer<BFormula> visit) {
        scope(r.scope(), visit);
        for (BStmt s : r.statements()) {
            statement(s, visit);
        }
        for (BRoutine n : r.nested()) {
            routine(n, visit);
        }
    }

    private static void statement(BStmt s, Consumer<BFormula> v) {
        switch (s) {
            case BStmt.Assign a -> {
                a.targets().forEach(t -> formula(t, v, false));
                formula(a.source(), v, false);
            }
            case BStmt.While w -> {
                formula(w.condition(), v, false);
                statement(w.body(), v);
            }
            case BStmt.For f -> {
                formula(f.variable(), v, false);
                formula(f.initial(), v, false);
                formula(f.by(), v, false);
                formula(f.then(), v, false);
                formula(f.whilePhrase(), v, false);
                statement(f.body(), v);
            }
            case BStmt.If i -> {
                formula(i.condition(), v, false);
                statement(i.then(), v);
                if (i.otherwise() != null) {
                    statement(i.otherwise(), v);
                }
            }
            case BStmt.Case c -> {
                formula(c.selector(), v, false);
                c.alternatives().forEach(alt -> statement(alt.body(), v));
            }
            case BStmt.Call c -> {
                c.inputs().forEach(x -> formula(x, v, false));
                c.outputs().forEach(x -> formula(x, v, false));
            }
            case BStmt.Stop st -> formula(st.code(), v, false);
            case BStmt.Compound c -> c.statements().forEach(x -> statement(x, v));
            default -> {
            }
        }
    }

    /**
     * Visits a formula and its operands; the operand of a fixed conversion is evaluated only as part
     * of the conversion, since it is exempt from the range constraint (5.1.3).
     */
    private static void formula(BFormula f, Consumer<BFormula> v, boolean operandOfFixedConversion) {
        if (f == null) {
            return;
        }
        if (!operandOfFixedConversion) {
            v.accept(f);
        }
        switch (f) {
            case BFormula.ItemRef r -> formula(r.pointer(), v, false);
            case BFormula.TableRef r -> {
                formula(r.pointer(), v, false);
                if (r.subscript() != null) {
                    r.subscript().forEach(x -> formula(x, v, false));
                }
            }
            case BFormula.TableItemRef r -> {
                formula(r.pointer(), v, false);
                if (r.subscript() != null) {
                    r.subscript().forEach(x -> formula(x, v, false));
                }
            }
            case BFormula.BlockRef r -> formula(r.pointer(), v, false);
            case BFormula.Deref d -> {
                formula(d.pointer(), v, false);
                if (d.subscript() != null) {
                    d.subscript().forEach(x -> formula(x, v, false));
                }
            }
            case BFormula.Call c -> {
                c.inputs().forEach(x -> formula(x, v, false));
                c.outputs().forEach(x -> formula(x, v, false));
            }
            case BFormula.Intrinsic i -> i.arguments().forEach(x -> formula(x, v, false));
            case BFormula.Unary u -> formula(u.operand(), v, false);
            case BFormula.Binary b -> {
                boolean exempt = b.type() instanceof Type.Fixed || b.type() instanceof Type.FixedQuotient;
                formula(b.left(), v, false);
                formula(b.right(), v, false);
                if (exempt && operandOfFixedConversion) {
                    return;
                }
            }
            case BFormula.Convert c -> formula(c.operand(), v, c.target() instanceof Type.Fixed
                    && c.operand() instanceof BFormula.Binary);
            case BFormula.Rep r -> formula(r.operand(), v, false);
            case BFormula.Implicit i -> formula(i.operand(), v, false);
            default -> {
            }
        }
    }
}
