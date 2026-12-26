package org.j73.fuzz;

import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.j73.ast.Node;
import org.j73.engine.InterpEngine;
import org.j73.lex.TokenKind;
import org.j73.parse.FrontEnd;
import org.j73.parse.ParseResult;
import org.j73.sema.Analysis;
import org.j73.sema.Dim;
import org.j73.sema.Symbol;
import org.j73.sema.TableShape;
import org.j73.sema.Type;
import org.j73.sema.bound.BFormula;
import org.j73.sema.bound.BModule;
import org.j73.sema.bound.BPreset;
import org.j73.sema.bound.BRoutine;
import org.j73.sema.bound.BStmt;
import org.j73.source.Span;
import org.j73.spi.Profile;
import org.j73.spi.SourceSet;
import org.j73.spi.StartSymbol;
import org.j73.testing.TestData;

/**
 * Lists the language constructs that programs use, and in how many of the programs each of them
 * occurs: a check of what the random programs really contain. The constructs are read from the
 * syntax tree (every kind of node, with its options) and from the bound tree (operators,
 * conversions, references, assignments and parameters, with the classes of their types).
 *
 * <pre>
 * Census [--profile NAME] SOURCE...          the constructs of all programs, with counts
 * Census --missing A [--profile NAME] SOURCE...
 *                                            the constructs of these programs that the list in
 *                                            the file A does not contain
 * </pre>
 *
 * A source is {@code seeds:A-B} (programs of {@link ProgramGen}),
 * {@code structure:A-B} (programs of {@link StructureGen}), a source file, or a directory,
 * which is searched for programs: a directory with a file {@code src.jov} is one program with all
 * of its units, any other source file is a program of its own. Programs that the analysis rejects
 * are left out; their number is printed.
 */
public final class Census {

    /** The components of a record class; reading them from the class each time is slow. */
    private static final ClassValue<RecordComponent[]> COMPONENTS = new ClassValue<>() {
        @Override
        protected RecordComponent[] computeValue(Class<?> type) {
            RecordComponent[] all = type.getRecordComponents();
            for (RecordComponent rc : all) {
                rc.getAccessor().setAccessible(true);
            }
            return all;
        }
    };

    private final Map<String, Integer> counts = new TreeMap<>();
    private Set<String> found;
    private Map<Object, Boolean> seen;
    private int programs;
    private int rejected;

    private Census() {}

    /** The constructs of a program, or null if it is rejected. */
    static Set<String> constructs(SourceSet source, Profile profile) {
        Census c = new Census();
        return c.collect(source, profile) ? c.found : null;
    }

    private boolean collect(SourceSet source, Profile profile) {
        FrontEnd front = new FrontEnd(source);
        ParseResult r = front.parse(StartSymbol.MODULE);
        if (r.hasErrors()) {
            return false;
        }
        Analysis a = InterpEngine.analyze(front, r, profile);
        if (a.hasErrors()) {
            return false;
        }
        found = new TreeSet<>();
        seen = new IdentityHashMap<>();
        r.nodes().forEach(this::syntax);
        r.directives().forEach(d -> found.add("directive " + d.word()));
        for (BModule m : a.modules()) {
            if (m.body() != null) {
                routine(m.body());
            }
            m.subroutines().forEach(this::routine);
        }
        return true;
    }

    // ---------------------------------------------------------------- the syntax tree

    private void syntax(Object n) {
        if (n instanceof Collection<?> c) {
            c.forEach(this::syntax);
            return;
        }
        if (!(n instanceof Node) || !(n instanceof Record) || n instanceof org.j73.ast.Name) {
            return;
        }
        String kind = "syntax " + n.getClass().getSimpleName();
        found.add(kind);
        for (RecordComponent rc : COMPONENTS.get(n.getClass())) {
            Object v = value(rc, n);
            String part = kind + "." + rc.getName();
            if (v == null) {
                found.add(part + " absent");
            } else if (v instanceof Boolean || v instanceof Character || v instanceof TokenKind) {
                found.add(part + " " + v);
            } else if (v instanceof Span) {
                continue;
            } else if (v instanceof Collection<?> c) {
                found.add(part + (c.isEmpty() ? " empty" : c.size() == 1 ? " one" : " several"));
                syntax(v);
            } else if (v instanceof Node) {
                found.add(part + " present");
                syntax(v);
            } else if (rc.getName().equals("attribute") || rc.getName().equals("binding")) {
                found.add(part + " " + v);
            }
        }
    }

    private static Object value(RecordComponent rc, Object n) {
        try {
            return rc.getAccessor().invoke(n);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- the bound tree

    private void routine(BRoutine r) {
        if (r.subroutine() != null) {
            subroutine(r.subroutine());
        }
        r.statements().forEach(this::bound);
        nested(r);
    }

    private void nested(BRoutine r) {
        for (RecordComponent rc : COMPONENTS.get(r.getClass())) {
            if (value(rc, r) instanceof Collection<?> c) {
                for (Object x : c) {
                    if (x instanceof BRoutine q) {
                        found.add("nested subroutine");
                        routine(q);
                    }
                }
            }
        }
    }

    private void subroutine(Symbol.Subroutine s) {
        if (seen.put(s, true) != null) {
            return;
        }
        if (s.function) {
            found.add("function result " + type(s.result));
        }
        for (Symbol.Subroutine.Param p : params(s)) {
            found.add("formal " + (p.input ? "input " : "output ") + binding(p) + formal(p.symbol));
        }
    }

    private static List<Symbol.Subroutine.Param> params(Symbol.Subroutine s) {
        List<Symbol.Subroutine.Param> all = new ArrayList<>(s.inputs);
        all.addAll(s.outputs);
        return all;
    }

    private static String binding(Symbol.Subroutine.Param p) {
        return p.binding == null || p.binding.isEmpty() ? "" : p.binding + " ";
    }

    private static String formal(Symbol s) {
        return switch (s) {
            case Symbol.Item i -> "item " + type(i.type);
            case Symbol.Table t -> "table " + table(t.shape);
            case null -> "none";
            default -> s.kind();
        };
    }

    private void bound(Object n) {
        if (n instanceof Collection<?> c) {
            c.forEach(this::bound);
            return;
        }
        if (n instanceof BStmt.Alternative || n instanceof BStmt || n instanceof BFormula) {
            special(n);
            for (RecordComponent rc : COMPONENTS.get(n.getClass())) {
                bound(value(rc, n));
            }
        }
    }

    private void special(Object n) {
        switch (n) {
            case BStmt.Assign a -> {
                for (BFormula t : a.targets()) {
                    found.add("assign " + type(t.type()) + " := " + type(a.source().type()));
                    found.add("assign to " + place(t));
                }
            }
            case BStmt.For f -> found.add("for " + (f.letter() != null ? "letter " : "item ")
                    + type(f.letter() != null ? f.letter().type : f.variable().type()));
            case BStmt.Case c -> found.add("case " + type(c.selector().type()));
            case BStmt.Call c -> call(c.procedure(), c.inputs(), c.outputs());
            case BFormula.Call c -> {
                found.add("function call " + type(c.type()));
                call(c.function(), c.inputs(), c.outputs());
            }
            case BFormula.Binary b -> found.add("operator " + b.operator() + " " + type(b.left().type()) + " "
                    + type(b.right().type()) + constant(b.value()));
            case BFormula.Unary u -> found.add("operator " + u.operator() + " " + type(u.operand().type())
                    + constant(u.value()));
            case BFormula.Convert c -> found.add("convert to " + type(c.target())
                    + (c.rounding() == ' ' ? "" : "," + c.rounding()) + " from " + type(c.operand().type())
                    + constant(c.value()));
            case BFormula.Implicit i -> found.add("implicit to " + type(i.type()) + " from " + type(i.operand().type())
                    + constant(i.value()));
            case BFormula.Intrinsic i -> {
                StringBuilder sb = new StringBuilder("intrinsic " + i.function());
                i.arguments().forEach(x -> sb.append(' ').append(type(x.type())));
                found.add(sb + constant(i.value()));
            }
            case BFormula.MachineParameter m -> found.add("machine parameter " + m.name());
            case BFormula.Rep r -> found.add("rep of " + place(r.operand()));
            case BFormula.NameArg a -> found.add("name " + a.symbol().kind());
            case BFormula f when place(f) != null -> {
                found.add("use " + place(f));
                data(f);
            }
            default -> {
            }
        }
    }

    private static String constant(Object value) {
        return value == null ? "" : " (constant)";
    }

    private void call(Symbol.Subroutine s, List<BFormula> ins, List<BFormula> outs) {
        subroutine(s);
        if (s.role != Symbol.Role.NONE) {
            found.add("call of a formal " + s.kind());
        }
        List<BFormula> actual = new ArrayList<>(ins);
        actual.addAll(outs);
        List<Symbol.Subroutine.Param> ps = params(s);
        for (int i = 0; i < Math.min(ps.size(), actual.size()); i++) {
            Symbol.Subroutine.Param p = ps.get(i);
            BFormula x = actual.get(i);
            found.add("actual " + (p.input ? "input " : "output ") + binding(p)
                    + (place(x) != null ? place(x) : "formula " + type(x.type())));
        }
    }

    /** A variable or constant, by the place it names; null for any other formula. */
    private static String place(BFormula f) {
        return switch (f) {
            case BFormula.ItemRef r -> data(r.item()) + (r.pointer() != null ? "item @ " : "item ") + type(r.type());
            case BFormula.TableRef r -> data(r.table()) + (r.subscript() == null || r.subscript().isEmpty() ? "table" : "entry")
                    + (r.pointer() != null ? " @ " : " ") + table(r.table().shape);
            case BFormula.TableItemRef r -> (r.item().table == null ? "" : data(r.item().table)) + "table item"
                    + (r.pointer() != null ? " @ " : " ") + layout(r.item().owner) + type(r.type());
            case BFormula.BlockRef r -> data(r.block()) + "block" + (r.pointer() != null ? " @" : "");
            case BFormula.Deref r -> "deref" + (r.subscript() == null || r.subscript().isEmpty() ? " " : " (subscript) ") + type(r.type());
            case BFormula.LetterRef r -> "letter " + type(r.type());
            case BFormula.FunctionResult r -> "function result " + type(r.type());
            case BFormula.Intrinsic i when i.function() == TokenKind.BIT || i.function() == TokenKind.BYTE ->
                    i.function() + " of " + (i.arguments().isEmpty() ? "" : place(i.arguments().get(0)));
            case BFormula.Rep r -> "REP of " + place(r.operand());
            default -> null;
        };
    }

    private static String data(Symbol.Data d) {
        return (d.constant ? "constant " : "") + (d.compool != null ? "compool " : "")
                + (d.block != null ? "block's " : "")
                + (d.formal() ? "formal " : d.alloc == Symbol.Alloc.AUTOMATIC ? "automatic " : "static ");
    }

    /** Presets and layouts of the data a formula names. */
    private void data(BFormula f) {
        Symbol s = switch (f) {
            case BFormula.ItemRef r -> r.item();
            case BFormula.TableRef r -> r.table();
            case BFormula.TableItemRef r -> r.item();
            case BFormula.BlockRef r -> r.block();
            default -> null;
        };
        if (s == null || seen.put(s, true) != null) {
            return;
        }
        BPreset p = switch (s) {
            case Symbol.Table t -> t.presetValue;
            case Symbol.TableItem t -> t.presetValue;
            case Symbol.Block b -> b.presetValue;
            default -> null;
        };
        if (p != null) {
            found.add("preset of " + s.kind());
            options(s.kind(), p.options());
        }
        if (s instanceof Symbol.Item i && i.presetValue != null) {
            found.add("preset of item " + type(i.type));
        }
        if (s instanceof Symbol.TableItem i) {
            found.add("layout " + layout(i.owner) + type(i.type) + (i.packing == ' ' ? "" : " " + i.packing));
        }
        if (s instanceof Symbol.Table t) {
            found.add("dimensions " + t.shape.dims.size() + (t.shape.starDimensions() ? " *" : ""));
            for (Dim d : t.shape.dims) {
                found.add("dimension of " + (d.type() == null ? "integers" : type(d.type())));
            }
        }
    }

    private void options(String of, List<BPreset.Option> options) {
        for (BPreset.Option o : options) {
            found.add("preset option of " + of + ": " + o.getClass().getSimpleName());
            switch (o) {
                case BPreset.Repetition r -> options(of, r.options());
                case BPreset.Positioned p -> options(of, List.of(p.option()));
                case BPreset.Nested x -> options(of, x.options());
                default -> {
                }
            }
        }
    }

    private static String table(TableShape s) {
        return (s.starDimensions() ? "(*) " : "") + layout(s) + (s.unnamedEntry() ? type(s.entryShape().entryType) : "");
    }

    private static String layout(TableShape s) {
        TableShape e = s.entryShape();
        return (s.tight() ? "tight " : s.parallel() ? "parallel " : "")
                + (e.variable ? "variable " : e.specified ? "specified " : "");
    }

    /** The class of a type: the letter of its type-description, or its kind. */
    private static String type(Type t) {
        return switch (t) {
            case Type.Int i -> i.signed() ? "S" : "U";
            case Type.Float f -> "F";
            case Type.Fixed f -> "A";
            case Type.Bit b -> "B";
            case Type.Char c -> "C";
            case Type.Status s -> "STATUS";
            case Type.Pointer p -> p.target() == null ? "P" : "P type";
            case Type.Table x -> "table";
            case Type.Block x -> "block";
            case null -> "none";
            default -> t.getClass().getSimpleName();
        };
    }

    // ---------------------------------------------------------------- sources

    private void add(SourceSet source, Profile profile, String name) {
        programs++;
        if (!collect(source, profile)) {
            rejected++;
            System.err.println("rejected: " + name);
            return;
        }
        found.forEach(f -> counts.merge(f, 1, Integer::sum));
    }

    private void add(String source, Profile profile) throws IOException {
        if (source.startsWith("seeds:")) {
            String[] r = source.substring(6).split("-");
            for (long s = Long.parseLong(r[0]); s <= Long.parseLong(r[r.length - 1]); s++) {
                add(SourceSet.of("seed" + s, ProgramGen.generate(s).text()), profile, "seed " + s);
            }
            return;
        }
        if (source.startsWith("structure:")) {
            String[] r = source.substring(10).split("-");
            for (long s = Long.parseLong(r[0]); s <= Long.parseLong(r[r.length - 1]); s++) {
                add(StructureGen.generate(s), profile, "structure " + s);
            }
            return;
        }
        List<Path> files;
        try (Stream<Path> all = Files.walk(Path.of(source))) {
            files = all.filter(p -> p.toString().endsWith(".jov")).sorted().toList();
        }
        for (Path f : files) {
            Path main = f.resolveSibling("src.jov");
            if (f.equals(main) || !Files.exists(main)) {
                List<SourceSet.Unit> units = new ArrayList<>(List.of(unit(f)));
                if (f.equals(main)) {
                    for (Path g : files) {
                        if (g.getParent().equals(f.getParent()) && !g.equals(f)) {
                            units.add(unit(g));
                        }
                    }
                }
                add(new SourceSet(units), profile, f.toString());
            }
        }
    }

    private static SourceSet.Unit unit(Path p) throws IOException {
        return new SourceSet.Unit(p.getFileName().toString(), Files.readString(p, StandardCharsets.ISO_8859_1));
    }

    public static void main(String[] args) throws IOException {
        String profile = "j73-64";
        Set<String> known = null;
        List<String> sources = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--profile" -> profile = args[++i];
                case "--missing" -> {
                    known = new TreeSet<>();
                    for (String l : Files.readAllLines(Path.of(args[++i]))) {
                        known.add(l.substring(l.indexOf('\t') + 1));
                    }
                }
                default -> sources.add(args[i]);
            }
        }
        Census c = new Census();
        for (String s : sources) {
            c.add(s, TestData.profile(profile));
        }
        for (Map.Entry<String, Integer> e : c.counts.entrySet()) {
            if (known == null || !known.contains(e.getKey())) {
                System.out.println(e.getValue() + "\t" + e.getKey());
            }
        }
        System.err.println(c.programs + " programs, " + c.rejected + " rejected, " + c.counts.size() + " constructs");
    }
}
