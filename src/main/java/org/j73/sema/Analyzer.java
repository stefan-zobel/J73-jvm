package org.j73.sema;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.j73.ast.Decl;
import org.j73.ast.Directive;
import org.j73.ast.Formula;
import org.j73.ast.Module;
import org.j73.ast.Name;
import org.j73.ast.Node;
import org.j73.ast.Stmt;
import org.j73.diag.Diagnostic;
import org.j73.diag.Diagnostics;
import org.j73.parse.ParseResult;
import org.j73.sema.bound.BFormula;
import org.j73.sema.bound.BModule;
import org.j73.sema.bound.BRoutine;
import org.j73.sema.bound.BStmt;
import org.j73.source.Span;
import org.j73.spi.Profile;

/**
 * Semantic analysis of a parsed text (1589C 1-9): resolves names, determines types and
 * compile-time values, lays out data, and checks the static constraints of the standard. The
 * result is a bound tree for the interpreter.
 */
public final class Analyzer {

    /** Provides the parsed text of a compool module named by a compool-directive (9.1). */
    public interface CompoolSource {
        /** The parse result of the unit with this file name, or null if there is none. */
        ParseResult parse(String fileName);
    }

    final Machine machine;
    final Types types;
    final Diagnostics diags = new Diagnostics();
    final Formulas formulas;
    final Declarations declarations;
    final Statements statements;
    final Layout layout;
    final Parameters parameters;
    final Overlays overlays;
    final PresetOverlaps presetOverlaps;
    final Directives directives;
    private final CompoolSource compools;
    private final Map<String, Scope> compoolCache;
    private final Set<String> compoolsInProgress;
    private final Deque<ControlLetter> letters = new ArrayDeque<>();
    /** Whether the formula being bound is the operand of a fixed conversion (5.1.3). */
    boolean inFixedConversion;

    private record Deferred<T>(T item, Scope scope) {}

    private final List<Deferred<Decl.Inline>> inlines = new ArrayList<>();
    private final List<Deferred<Symbol.Label>> statementNames = new ArrayList<>();
    private final List<Symbol.Subroutine[]> declarationPairs = new ArrayList<>();
    private final Map<Symbol.Subroutine, Directives.Heading> headings = new HashMap<>();
    private final Map<Symbol.Subroutine, Set<Symbol.Subroutine>> calls = new LinkedHashMap<>();

    public Analyzer(Profile profile, CompoolSource compools) {
        this(new Machine(profile), compools, new HashMap<>(), new HashSet<>());
    }

    private Analyzer(Machine machine, CompoolSource compools, Map<String, Scope> cache, Set<String> inProgress) {
        this.machine = machine;
        this.types = new Types(machine);
        this.compools = compools;
        this.compoolCache = cache;
        this.compoolsInProgress = inProgress;
        this.formulas = new Formulas(this);
        this.layout = new Layout(this);
        this.directives = new Directives(this);
        this.declarations = new Declarations(this);
        this.statements = new Statements(this);
        this.parameters = new Parameters(this);
        this.overlays = new Overlays(this);
        this.presetOverlaps = new PresetOverlaps(this);
    }

    public Machine machine() {
        return machine;
    }

    public Types types() {
        return types;
    }

    // ================================================================== diagnostics

    void error(Span span, String message) {
        if (span != null) {
            diags.error(span, message);
        }
    }

    void warning(Span span, String message) {
        if (span != null) {
            diags.warning(span, message);
        }
    }

    // ================================================================== entry

    /** Analyzes a parse result without syntax errors. */
    public Analysis analyze(ParseResult parsed) {
        directives.setDirectives(parsed.directives());
        Scope system = new Scope(Scope.Kind.SYSTEM, null, null);
        MachineSpecific.declare(system);
        List<BModule> modules = new ArrayList<>();
        BRoutine fragment = null;
        BFormula formula = null;
        Scope last = null;
        switch (parsed.start()) {
            case MODULE -> {
                for (Node n : parsed.nodes()) {
                    if (n instanceof Module m) {
                        BModule bm = module(m, system);
                        modules.add(bm);
                        last = bm.scope();
                    }
                }
            }
            case DECLARATIONS -> {
                Scope ms = fragmentModule(system, parsed);
                List<Decl> decls = new ArrayList<>();
                List<Decl.SubroutineDefinition> defs = new ArrayList<>();
                for (Node n : parsed.nodes()) {
                    if (n instanceof Decl.SubroutineDefinition d) {
                        defs.add(d);
                    } else if (n instanceof Decl d) {
                        decls.add(d);
                    }
                }
                predeclare(defs, ms);
                declarations.declare(decls, ms, Declarations.Ctx.TOP);
                List<BRoutine> nested = subroutines(defs, ms);
                fragment = new BRoutine(null, ms, List.of(), List.of(), nested);
                last = ms;
            }
            case STATEMENTS, FORMULA -> {
                Scope ms = fragmentModule(system, parsed);
                Scope body = new Scope(Scope.Kind.BODY, ms, null);
                directives.scope(fullSpan(parsed), body);
                List<Decl> decls = new ArrayList<>();
                List<Stmt> stmts = new ArrayList<>();
                Formula f = null;
                for (Node n : parsed.nodes()) {
                    switch (n) {
                        case Decl d -> decls.add(d);
                        case Stmt s -> stmts.add(s);
                        case Formula x -> f = x;
                        default -> {
                        }
                    }
                }
                declarations.declare(decls, body, Declarations.Ctx.TOP);
                statements.collectLabels(stmts, List.of(), body);
                statements.reset();
                letters.clear();
                List<BStmt> bound = statements.statements(stmts, body);
                if (!stmts.isEmpty()) {
                    directives.statements(stmts.getFirst().span(), stmts.getLast().span());
                }
                if (f != null) {
                    formula = formulas.bindSettled(f, body);
                }
                fragment = new BRoutine(null, body, bound, List.of(), List.of());
                last = body;
            }
            case DIRECTIVE -> {
            }
        }
        finish();
        return new Analysis(modules, fragment, formula, last, diags.all());
    }

    /**
     * Binds a formula in a scope of an earlier {@link #analyze} of this analyzer, as the queries of
     * an execution need; the result holds the formula and the diagnostics it caused.
     */
    public Analysis query(Formula f, Scope scope) {
        int before = diags.all().size();
        BFormula b = formulas.bindSettled(f, scope);
        List<Diagnostic> all = diags.all();
        return new Analysis(List.of(), null, b, scope, all.subList(before, all.size()));
    }

    private Span fullSpan(ParseResult parsed) {
        Span first = null;
        Span lastSpan = null;
        for (Node n : parsed.nodes()) {
            if (first == null) {
                first = n.span();
            }
            lastSpan = n.span();
        }
        if (first == null) {
            return null;
        }
        return new Span(first.root().source(), 0, first.root().source().text().length());
    }

    private Scope fragmentModule(Scope system, ParseResult parsed) {
        Scope compool = new Scope(Scope.Kind.COMPOOL, system, null);
        importCompools(directives.all(), null, compool);
        Scope ms = new Scope(Scope.Kind.MODULE, compool, null);
        Span all = fullSpan(parsed);
        if (all != null) {
            directives.scope(all, ms);
        }
        return ms;
    }

    // ================================================================== modules (1.2)

    private BModule module(Module m, Scope system) {
        Scope compool = new Scope(Scope.Kind.COMPOOL, system, null);
        importCompools(directives.all(), m.span(), compool);
        Scope ms = new Scope(Scope.Kind.MODULE, compool, null);
        directives.scope(m.span(), ms);
        switch (m) {
            case Module.Compool c -> {
                addModuleName(c.name(), compool);
                declarations.declare(c.declarations(), ms, Declarations.Ctx.TOP);
                return new BModule(m, ms, null, List.of());
            }
            case Module.Procedures p -> {
                predeclare(p.subroutines(), ms);
                declarations.declare(p.declarations(), ms, Declarations.Ctx.TOP);
                return new BModule(m, ms, null, subroutines(p.subroutines(), ms));
            }
            case Module.MainProgram mp -> {
                addModuleName(mp.name(), compool);
                predeclare(mp.subroutines(), ms);
                declarations.declare(mp.declarations(), ms, Declarations.Ctx.TOP);
                for (Decl.SubroutineDefinition d : mp.subroutines()) {
                    if (ms.local(d.heading().name().key()) instanceof Symbol.Subroutine sub) {
                        ensureSignature(sub);
                    }
                }
                Scope bs = new Scope(Scope.Kind.BODY, ms, null);
                directives.scope(mp.body().span(), bs);
                BRoutine body = routine(mp.body(), bs, null);
                if (mp.body().statements().stream().allMatch(s -> s instanceof Stmt.Null)) {
                    // @constraint 1.2.3/C1
                    error(mp.body().span(), "the program-body must contain at least one non-null statement (1.2.3)");
                }
                return new BModule(m, ms, body, subroutines(mp.subroutines(), ms));
            }
        }
    }

    private void addModuleName(Name n, Scope compool) {
        Symbol old = compool.local(n.key());
        if (old != null) {
            // @constraint 1.3.2/C1
            error(n.span(), n.text() + " is already declared in the compool scope as " + Declarations.article(old.kind())
                    + " (1.3.2)");
            return;
        }
        compool.add(new Symbol.ModuleName(n.text(), n));
    }

    // ================================================================== routines

    /** Declares the subroutines defined in a scope, whose names may be used before their definitions (2.0). */
    private void predeclare(List<Decl.SubroutineDefinition> defs, Scope s) {
        for (Decl.SubroutineDefinition d : defs) {
            Name n = d.heading().name();
            Symbol.Subroutine sym = new Symbol.Subroutine(n.text(), n);
            sym.definition = d;
            sym.heading = d.heading();
            sym.def = d.def();
            sym.function = d.heading().resultType() != null;
            sym.attribute = d.heading().attribute();
            if (declarations.declareName(sym, n, s) && sym.def) {
                Scope compool = compoolScopeOf(s);
                if (compool != null && compool.local(sym.key()) instanceof Symbol.Subroutine ref && ref.ref) {
                    declarationPairs.add(new Symbol.Subroutine[] {ref, sym});
                }
            }
        }
    }

    /** The signatures, then the bodies, of the subroutines defined in a scope. */
    private List<BRoutine> subroutines(List<Decl.SubroutineDefinition> defs, Scope s) {
        List<Symbol.Subroutine> syms = new ArrayList<>();
        for (Decl.SubroutineDefinition d : defs) {
            if (s.local(d.heading().name().key()) instanceof Symbol.Subroutine sub && sub.definition == d) {
                ensureSignature(sub);
                syms.add(sub);
            }
        }
        List<BRoutine> out = new ArrayList<>();
        for (Symbol.Subroutine sub : syms) {
            out.add(routine(sub.definition.body(), sub.body, sub));
        }
        return out;
    }

    /**
     * Analyzes a program-body or subroutine-body. For a subroutine the declarations were analyzed
     * with its signature.
     */
    private BRoutine routine(Decl.Body body, Scope s, Symbol.Subroutine sub) {
        if (sub == null) {
            predeclare(body.subroutines(), s);
            declarations.declare(body.declarations(), s, Declarations.Ctx.TOP);
            for (Decl.SubroutineDefinition d : body.subroutines()) {
                if (s.local(d.heading().name().key()) instanceof Symbol.Subroutine nested) {
                    ensureSignature(nested);
                }
            }
        }
        statements.collectLabels(body.statements(), body.labels(), s);
        statements.reset();
        letters.clear();
        List<BStmt> bound = statements.statements(body.statements(), s);
        if (!body.statements().isEmpty()) {
            directives.statements(body.statements().getFirst().span(), body.span());
        }
        for (Decl.SubroutineDefinition d : body.subroutines()) {
            directives.excludeFromStatements(d.span());
        }
        List<Symbol.Label> endLabels = new ArrayList<>();
        for (Name n : body.labels()) {
            if (s.local(n.key()) instanceof Symbol.Label l) {
                endLabels.add(l);
            }
        }
        List<BRoutine> nested = new ArrayList<>();
        for (Decl.SubroutineDefinition d : body.subroutines()) {
            if (s.local(d.heading().name().key()) instanceof Symbol.Subroutine n && n.definition == d) {
                nested.add(routine(d.body(), n.body, n));
            }
        }
        return new BRoutine(sub, s, bound, endLabels, nested);
    }

    /** Analyzes the heading and the declarations of a subroutine definition, once. */
    void ensureSignature(Symbol.Subroutine sub) {
        if (sub.signatureDone || sub.definition == null) {
            return;
        }
        sub.signatureDone = true;
        Decl.SubroutineDefinition def = sub.definition;
        Scope ss = new Scope(Scope.Kind.SUBROUTINE, sub.scope(), sub);
        sub.body = ss;
        directives.scope(def.span(), ss);
        heading(sub, def.heading(), ss);
        headings.put(sub, directives.heading(def.heading().span(), def.body().span(), sub, false));
        Set<String> formals = formalNames(sub);
        Declarations.Ctx ctx = new Declarations.Ctx(null, null, false, formals, false);
        Decl.Body body = def.body();
        predeclare(body.subroutines(), ss);
        declarations.declare(body.declarations(), ss, ctx);
        checkFormalsDeclared(sub, def.heading().span());
        for (Decl.SubroutineDefinition d : body.subroutines()) {
            if (ss.local(d.heading().name().key()) instanceof Symbol.Subroutine nested) {
                ensureSignature(nested);
            }
        }
    }

    private static Set<String> formalNames(Symbol.Subroutine sub) {
        Set<String> formals = new LinkedHashSet<>();
        sub.inputs.forEach(p -> formals.add(p.name.key()));
        sub.outputs.forEach(p -> formals.add(p.name.key()));
        return formals;
    }

    /** The heading of a subroutine: attribute, formal parameters and result type (3.1, 3.2, 3.3). */
    private void heading(Symbol.Subroutine sub, Decl.Heading h, Scope ss) {
        sub.attribute = h.attribute();
        sub.function = h.resultType() != null;
        Set<String> seen = new HashSet<>();
        for (Decl.Parameter p : h.inputs()) {
            if (!seen.add(p.name().key())) {
                // @constraint 3.3/C1
                error(p.name().span(), p.name().text() + " occurs twice in the formal parameter list (3.3)");
            }
            if ("BYRES".equals(p.binding())) {
                // @constraint 3.3/C17
                error(p.span(), "BYRES binding must not be specified for input parameters (3.3)");
            }
            sub.inputs.add(new Symbol.Subroutine.Param(p.binding(), p.name(), true));
        }
        for (Decl.Parameter p : h.outputs()) {
            if (!seen.add(p.name().key())) {
                // @constraint 3.3/C1
                error(p.name().span(), p.name().text() + " occurs twice in the formal parameter list (3.3)");
            }
            sub.outputs.add(new Symbol.Subroutine.Param(p.binding(), p.name(), false));
        }
        if (h.resultType() != null) {
            Declarations.TypeInfo t = declarations.itemType(h.resultType(), ss);
            if (t != null) {
                sub.result = t.type();
                sub.resultRounding = t.rounding();
                if (t.type() instanceof Type.Status st && sub.scope() != null) {
                    sub.scope().addStatusType(st);
                }
            }
        }
    }

    private void checkFormalsDeclared(Symbol.Subroutine sub, Span heading) {
        List<Symbol.Subroutine.Param> all = new ArrayList<>(sub.inputs);
        all.addAll(sub.outputs);
        for (Symbol.Subroutine.Param p : all) {
            if (p.symbol == null) {
                // @constraint 3.3/C6
                error(p.name.span(), "the formal parameter " + p.name.text() + " has no declaration in the subroutine"
                        + " (3.3)");
            } else if (!p.input && !(p.symbol instanceof Symbol.Data)) {
                error(p.name.span(), "a formal output parameter is a data name (3.3)");
            }
        }
    }

    /** A subroutine-declaration (3.0): a REF'd subroutine, a formal subroutine, or the declaration of one defined here. */
    void subroutineDeclaration(Decl.SubroutineDeclaration d, Scope s, Declarations.Ctx ctx) {
        Name n = d.heading().name();
        Symbol existing = s.local(n.key());
        boolean formal = ctx.formals() != null && ctx.formals().contains(n.key());
        Symbol.Subroutine sym = new Symbol.Subroutine(n.text(), n);
        sym.declarationNode = d;
        sym.heading = d.heading();
        sym.ref = "REF".equals(ctx.external());
        sym.function = d.heading().resultType() != null;
        boolean paired = false;
        if (formal) {
            sym.role = Symbol.Role.INPUT;
            if (ctx.external() != null) {
                error(n.span(), "a formal parameter cannot be declared external (2.5, 3.3)");
            }
            if (declarations.declareName(sym, n, s) && s.owner != null) {
                for (Symbol.Subroutine.Param p : s.owner.inputs) {
                    if (p.name.key().equals(n.key()) && p.symbol == null) {
                        p.symbol = sym;
                    }
                }
                for (Symbol.Subroutine.Param p : s.owner.outputs) {
                    if (p.name.key().equals(n.key())) {
                        error(n.span(), "a formal output parameter is a data name, not a subroutine (3.3)");
                    }
                }
            }
        } else if (existing instanceof Symbol.Subroutine def && def.definition != null && def.declarationNode == null
                && !sym.ref) {
            def.declarationNode = d;
            paired = true;
            declarationPairs.add(new Symbol.Subroutine[] {sym, def});
        } else {
            declarations.declareName(sym, n, s);
        }
        Scope ds = new Scope(Scope.Kind.SUBROUTINE, s, sym);
        sym.body = ds;
        heading(sym, d.heading(), ds);
        Directives.Heading h = directives.heading(d.heading().span(), d.parameters().span(), sym, true);
        headings.put(sym, h);
        directives.noInitialize(d.span());
        Declarations.Ctx inner = new Declarations.Ctx(null, null, false, formalNames(sym), true);
        declarations.declaration(d.parameters(), ds, inner);
        checkFormalsDeclared(sym, d.heading().span());
        sym.signatureDone = true;
        if (paired) {
            sym.signatureDone = true;
        }
    }

    // ================================================================== compools (9.1)

    /** Makes the names of the compools named by compool-directives available in the compool scope. */
    private void importCompools(List<Directive> all, Span module, Scope compool) {
        for (Directive d : all) {
            if (!d.word().equals("COMPOOL")) {
                continue;
            }
            if (module != null && !Directives.Region.of(module).contains(d.span())) {
                continue;
            }
            if (d.fileName() == null) {
                continue;
            }
            Scope cs = compoolScope(d.fileName(), d.span());
            if (cs == null) {
                continue;
            }
            if (d.allNames() || d.names().isEmpty()) {
                for (Symbol sym : cs.symbols()) {
                    importSymbol(sym, compool, d.span());
                }
                continue;
            }
            for (int i = 0; i < d.names().size(); i++) {
                Name n = d.names().get(i);
                boolean paren = d.parenthesized().size() > i && d.parenthesized().get(i);
                Symbol sym = cs.local(n.key());
                if (sym == null) {
                    // @constraint 9.1/C2
                    error(n.span(), n.text() + " is not declared in the compool " + d.fileName() + " (9.1)");
                    continue;
                }
                boolean component = sym instanceof Symbol.TableItem ti && ti.owner.isType
                        || sym instanceof Symbol.Data data && (data.block != null && data.block.inType() || data.formal());
                if (component) {
                    // @constraint 9.1/C3
                    error(n.span(), n.text() + " is a component of a type declaration or a formal parameter; it cannot be"
                            + " a compool-declared name (9.1)");
                    continue;
                }
                importSymbol(sym, compool, n.span());
                for (Symbol assoc : associated(sym, paren)) {
                    if (cs.local(assoc.key()) == assoc) {
                        importSymbol(assoc, compool, n.span());
                    }
                }
                Symbol.Table table = sym instanceof Symbol.Table t ? t
                        : sym instanceof Symbol.TableItem ti ? ti.table : null;
                if (table != null) {
                    // the status lists and status type names of its dimensions (9.1)
                    for (Dim dim : table.shape.dims) {
                        if (dim.type() instanceof Type.Status st) {
                            compool.addStatusType(st);
                            for (Symbol c : cs.symbols()) {
                                if (c instanceof Symbol.TypeName tn && tn.scope() == cs && tn.itemType instanceof Type.Status ts
                                        && types.equivalent(ts, st)) {
                                    importSymbol(tn, compool, n.span());
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /** The names made available together with a compool-declared name (9.1). */
    private static List<Symbol> associated(Symbol sym, boolean paren) {
        List<Symbol> out = new ArrayList<>();
        switch (sym) {
            case Symbol.Item i -> {
                addType(out, i.typeName);
                addPointerType(out, i.type);
            }
            case Symbol.TableItem i -> {
                addType(out, i.typeName);
                addPointerType(out, i.type);
                if (i.table != null) {
                    out.add(i.table);
                }
            }
            case Symbol.Table t -> {
                addType(out, t.typeName);
                if (paren) {
                    for (Symbol.TableItem i : t.shape.items) {
                        out.add(i);
                        addType(out, i.typeName);
                        addPointerType(out, i.type);
                    }
                }
            }
            case Symbol.Block b -> {
                addType(out, b.typeName);
                if (paren) {
                    componentsOf(b.shape.contents(), out);
                }
            }
            case Symbol.TypeName t -> {
                if (t.table != null) {
                    out.addAll(t.table.items);
                }
                if (t.block != null) {
                    componentsOf(t.block, out);
                }
                addPointerType(out, t.itemType);
            }
            case Symbol.Subroutine s -> {
                List<Symbol.Subroutine.Param> ps = new ArrayList<>(s.inputs);
                ps.addAll(s.outputs);
                for (Symbol.Subroutine.Param p : ps) {
                    if (p.symbol instanceof Symbol.Item i) {
                        addType(out, i.typeName);
                    } else if (p.symbol instanceof Symbol.Table t) {
                        addType(out, t.typeName);
                    } else if (p.symbol instanceof Symbol.Block b) {
                        addType(out, b.typeName);
                    }
                }
            }
            default -> {
            }
        }
        return out;
    }

    private static void componentsOf(BlockShape b, List<Symbol> out) {
        for (Symbol c : b.components) {
            out.add(c);
            if (c instanceof Symbol.Table t) {
                out.addAll(t.shape.items);
                addType(out, t.typeName);
            } else if (c instanceof Symbol.Item i) {
                addType(out, i.typeName);
            } else if (c instanceof Symbol.Block nb) {
                addType(out, nb.typeName);
                componentsOf(nb.shape.contents(), out);
            }
        }
    }

    private static void addType(List<Symbol> out, Symbol.TypeName t) {
        if (t != null) {
            out.add(t);
        }
    }

    private static void addPointerType(List<Symbol> out, Type t) {
        if (t instanceof Type.Pointer p && !p.untyped() && p.target().type() != null) {
            out.add(p.target().type());
        }
    }

    private void importSymbol(Symbol sym, Scope compool, Span at) {
        Symbol old = compool.local(sym.key());
        if (old == sym) {
            return;
        }
        if (old != null) {
            // @constraint 1.3.2/C1
            error(at, sym.name() + " is made available twice in the compool scope with different meanings (1.3.2)");
            return;
        }
        compool.addImported(sym);
        Type t = switch (sym) {
            case Symbol.Item i -> i.type;
            case Symbol.TableItem i -> i.type;
            case Symbol.TypeName tn -> tn.itemType;
            case Symbol.Subroutine s -> s.result;
            default -> null;
        };
        if (t instanceof Type.Status st) {
            compool.addStatusType(st);
        }
    }

    /** The module scope of an analyzed compool, or null. */
    private Scope compoolScope(String fileName, Span at) {
        if (compoolCache.containsKey(fileName)) {
            return compoolCache.get(fileName);
        }
        if (compools == null || !compoolsInProgress.add(fileName)) {
            return null;
        }
        try {
            ParseResult pr = compools.parse(fileName);
            if (pr == null || pr.hasErrors()) {
                compoolCache.put(fileName, null);
                return null;
            }
            Analyzer sub = new Analyzer(machine, compools, compoolCache, compoolsInProgress);
            Analysis an = sub.analyze(pr);
            Scope result = null;
            for (BModule m : an.modules()) {
                if (m.module() instanceof Module.Compool) {
                    result = m.scope();
                }
            }
            if (an.hasErrors()) {
                error(at, "the compool '" + fileName + "' has errors: " + an.diagnostics().stream()
                        .filter(x -> x.severity() == org.j73.spi.Diagnostic.Severity.ERROR).findFirst()
                        .map(x -> x.toSpi().toString()).orElse(""));
            }
            compoolCache.put(fileName, result);
            return result;
        } finally {
            compoolsInProgress.remove(fileName);
        }
    }

    private static Scope compoolScopeOf(Scope s) {
        for (Scope x = s; x != null; x = x.parent) {
            if (x.kind == Scope.Kind.COMPOOL) {
                return x;
            }
        }
        return null;
    }

    /**
     * A DEF'd data declaration and a REF of the same name in a compool this module accesses must
     * agree in name, type and all attributes (2.5.1).
     */
    void checkExternalAgreement(Symbol sym, Name n, Scope s) {
        if (!sym.external()) {
            return;
        }
        Scope compool = compoolScopeOf(s);
        if (compool == null || compool == s) {
            return;
        }
        Symbol other = compool.local(sym.key());
        if (other == null || other == sym || !other.external() || other.def == sym.def) {
            return;
        }
        Type a1 = Types.typeOf(sym);
        Type a2 = Types.typeOf(other);
        boolean agree = sym.getClass() == other.getClass() && a1 != null && a2 != null && types.equivalent(a1, a2);
        if (agree && sym instanceof Symbol.Data d1 && other instanceof Symbol.Data d2) {
            agree = d1.constant == d2.constant;
        }
        if (!agree) {
            // @constraint 2.5.1/C1 2.5.1/C2
            error(n.span(), "the DEF and REF specifications of " + n.text() + " must agree in type and all attributes"
                    + " (2.5.1)");
        }
    }

    // ================================================================== hooks

    void atDeclaration(Decl d, Scope s) {
        switch (d) {
            case Decl.Table t when hasBody(t.description()) -> directives.noInitialize(t.description().entry().span());
            case Decl.TableType t when hasBody(t.description()) -> directives.noInitialize(t.description().entry().span());
            case Decl.Block b when b.body() != null -> directives.noInitialize(b.span());
            case Decl.BlockType b -> directives.noInitialize(b.span());
            default -> {
            }
        }
    }

    private static boolean hasBody(Decl.TableDescription d) {
        return d.entry() instanceof Decl.OrdinaryEntry o && o.body() != null
                || d.entry() instanceof Decl.SpecifiedEntry e && e.body() != null;
    }

    void atStatement(Stmt st, Scope s) {
    }

    void noteUse(Symbol sym, Name n) {
    }

    void noteCall(Scope s, Symbol.Subroutine callee) {
        Symbol.Subroutine caller = s.subroutine();
        if (caller != null) {
            calls.computeIfAbsent(caller, k -> new LinkedHashSet<>()).add(callee);
        }
    }

    void noteRefBlockPreset(Symbol.Block b) {
    }

    void noteBlockInstance(Symbol.Block b) {
    }

    void deferInline(Decl.Inline d, Scope s) {
        inlines.add(new Deferred<>(d, s));
    }

    void deferStatementName(Symbol.Label l, Scope s) {
        statementNames.add(new Deferred<>(l, s));
    }

    ControlLetter controlLetter(char c) {
        for (ControlLetter l : letters) {
            if (l.letter == c) {
                return l;
            }
        }
        return null;
    }

    void pushLetter(ControlLetter l) {
        letters.push(l);
    }

    void popLetter() {
        letters.pop();
    }

    // ================================================================== final checks

    private void finish() {
        for (Symbol.Subroutine[] p : declarationPairs) {
            Symbol.Subroutine decl = p[0];
            Symbol.Subroutine def = p[1];
            ensureSignature(def);
            String why = declarations.signatureDifference(decl, def);
            if (why != null) {
                // @constraint 3.0/C1 3.0/C2
                error(def.declaration().span(), "the heading of " + def.name() + " differs from its subroutine-declaration:"
                        + " " + why + " (3.0)");
            }
            directives.pair(headings.get(decl), headings.get(def));
        }
        for (Deferred<Symbol.Label> d : statementNames) {
            Symbol.Label l = d.item();
            if (!l.defined && l.role == Symbol.Role.NONE && !l.ref) {
                // @constraint 2.3/C1
                error(l.declaration().span(), "the statement name " + l.name() + " is neither a formal input parameter nor"
                        + " used in a label in the scope of its declaration, nor declared in a REF specification (2.3)");
            }
        }
        for (Deferred<Decl.Inline> d : inlines) {
            for (Name n : d.item().names()) {
                Symbol sym = d.scope().lookup(n.key());
                if (!(sym instanceof Symbol.Subroutine sub)) {
                    error(n.span(), n.text() + (sym == null ? " is not declared" : " is not a subroutine name") + " (3.4)");
                    continue;
                }
                if (sub.role != Symbol.Role.NONE) {
                    // @constraint 3.4/C2
                    error(n.span(), "the formal parameter " + n.text() + " cannot be declared inline (3.4)");
                    continue;
                }
                if (sub.definition == null) {
                    // @constraint 3.4/C1
                    error(n.span(), "the definition of " + n.text() + " is in another module, so it cannot be declared"
                            + " inline (3.4)");
                    continue;
                }
                sub.inline = true;
                if (!sub.definition.body().subroutines().isEmpty()) {
                    error(n.span(), "an inline subroutine may not contain nested subroutine definitions (3.4)");
                }
            }
        }
        for (Deferred<Decl.Inline> d : inlines) {
            for (Name n : d.item().names()) {
                if (d.scope().lookup(n.key()) instanceof Symbol.Subroutine sub && sub.inline
                        && reachesInline(sub, sub, new HashSet<>())) {
                    // @constraint 3.4/C3
                    error(n.span(), "the inline subroutine " + n.text() + " would be invoked inline while it is already"
                            + " being expanded inline (3.4)");
                }
            }
        }
        directives.check();
        overlays.checkOverlaps();
        presetOverlaps.check();
    }

    private boolean reachesInline(Symbol.Subroutine from, Symbol.Subroutine target, Set<Symbol.Subroutine> seen) {
        for (Symbol.Subroutine callee : calls.getOrDefault(from, Set.of())) {
            if (callee == target) {
                return true;
            }
            if (callee.inline && seen.add(callee) && reachesInline(callee, target, seen)) {
                return true;
            }
        }
        return false;
    }
}
