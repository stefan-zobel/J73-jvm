package org.j73.parse;

import java.util.ArrayList;
import java.util.List;

import org.j73.ast.Decl;
import org.j73.ast.Directive;
import org.j73.ast.Module;
import org.j73.ast.Node;
import org.j73.diag.Diagnostics;
import org.j73.lex.Names;
import org.j73.pre.DefineScope;
import org.j73.pre.SourceResolver;
import org.j73.pre.TokenStream;
import org.j73.source.SourceText;
import org.j73.spi.SourceSet;
import org.j73.spi.StartSymbol;

/**
 * Scans and parses the first unit of a {@link SourceSet}. The other units are the files that
 * copy-directives (9.2.1) and compool-directives (9.1) name, and, for a complete program, the
 * procedure modules that are linked with it (9.0).
 */
public final class FrontEnd {

    private final SourceSet sources;
    /** The units that copy-directives or compool-directives have named so far. */
    private final java.util.Set<SourceSet.Unit> named = new java.util.HashSet<>();

    public FrontEnd(SourceSet sources) {
        this.sources = sources;
    }

    /**
     * Parses the first unit as {@code start}. For {@link StartSymbol#MODULE}, every later unit that
     * no directive names and that holds only procedure modules is parsed as well, and its modules
     * are added to the result: a complete program is a main program module together with the
     * procedure modules it uses (9.0), and these may be given as files of their own. A later unit
     * that holds a compool or a main program is left out; {@link #unnamedUnits} reports it.
     */
    public ParseResult parse(StartSymbol start) {
        SourceSet.Unit unit = sources.units().getFirst();
        ParseResult first = parse(new SourceText(unit.name(), unit.text()), start, new DefineScope(), new Diagnostics());
        if (start != StartSymbol.MODULE) {
            return first;
        }
        List<Node> nodes = new ArrayList<>(first.nodes());
        List<Directive> directives = new ArrayList<>(first.directives());
        List<org.j73.diag.Diagnostic> diags = new ArrayList<>(first.diagnostics());
        java.util.Set<SourceSet.Unit> tried = new java.util.HashSet<>();
        for (SourceSet.Unit u = nextUnlinked(tried); u != null; u = nextUnlinked(tried)) {
            tried.add(u);
            java.util.Set<SourceSet.Unit> before = new java.util.HashSet<>(named);
            ParseResult r = parse(new SourceText(u.name(), u.text()), start, new DefineScope(), new Diagnostics());
            // a unit with syntax errors and no other kind of module is linked, so its errors show
            boolean procedures = (!r.nodes().isEmpty() || r.hasErrors())
                    && r.nodes().stream().allMatch(n -> n instanceof Module.Procedures);
            if (procedures) {
                named.add(u);
                nodes.addAll(r.nodes());
                directives.addAll(r.directives());
                diags.addAll(r.diagnostics());
            } else {
                // not part of the program: the files it named are reported as unused, too
                named.retainAll(before);
            }
        }
        return new ParseResult(start, List.copyOf(nodes), List.copyOf(directives), List.copyOf(diags));
    }

    /** The first unit after the first that no directive names and that was not tried yet. */
    private SourceSet.Unit nextUnlinked(java.util.Set<SourceSet.Unit> tried) {
        for (SourceSet.Unit u : unnamedUnits()) {
            if (!tried.contains(u)) {
                return u;
            }
        }
        return null;
    }

    private ParseResult parse(SourceText text, StartSymbol start, DefineScope defines, Diagnostics diags) {
        // The token stream has diagnostics of its own: when the parser makes it read symbols
        // again, it withdraws what it reported about them, but not what the parser reported.
        Diagnostics scanning = new Diagnostics();
        TokenStream stream = new TokenStream(text, scanning, defines, this::file);
        Parser parser = new Parser(stream, diags, defines, d -> compool(d, defines, diags));
        ParseResult r = parser.parse(start);
        List<org.j73.diag.Diagnostic> all = new ArrayList<>(scanning.all());
        all.addAll(r.diagnostics());
        all.sort(java.util.Comparator.comparing((org.j73.diag.Diagnostic d) -> d.span().root().source().name())
                .thenComparingInt(d -> d.span().root().start()));
        scanning.all().forEach(diags::add);
        return new ParseResult(r.start(), r.nodes(), r.directives(), List.copyOf(all));
    }

    /**
     * The text of a file: the unit of that name. Unit names are compared exactly, then without
     * regard to case, then without the extension of the unit's name and without regard to case
     * (the unit {@code limits.jov} for {@code !COMPOOL ('LIMITS')}); a name that no unit has is
     * looked up in the system library.
     */
    private String file(String name) {
        for (SourceSet.Unit u : sources.units()) {
            if (u.name().equals(name)) {
                named.add(u);
                return u.text();
            }
        }
        for (SourceSet.Unit u : sources.units()) {
            if (u.name().equalsIgnoreCase(name)) {
                named.add(u);
                return u.text();
            }
        }
        for (SourceSet.Unit u : sources.units()) {
            int dot = u.name().lastIndexOf('.');
            if (dot > 0 && u.name().substring(0, dot).equalsIgnoreCase(name)) {
                named.add(u);
                return u.text();
            }
        }
        return SystemLibrary.text(name);
    }

    /**
     * The units after the first that no copy-directive or compool-directive has named so far. After
     * {@link #parse}, these are the units that play no part in the module of the first unit.
     */
    public List<SourceSet.Unit> unnamedUnits() {
        List<SourceSet.Unit> out = new ArrayList<>();
        List<SourceSet.Unit> all = sources.units();
        for (int i = 1; i < all.size(); i++) {
            if (!named.contains(all.get(i))) {
                out.add(all.get(i));
            }
        }
        return out;
    }

    /**
     * Makes the define-names of the designated compool known (9.1, 1.3.2): they affect the
     * scanning of the module. The other names of the compool are a matter of semantic analysis.
     */
    private void compool(Directive d, DefineScope defines, Diagnostics diags) {
        // Without the compool its define-names are unknown, which matters only if the module
        // calls one of them; whether the compool-declared names exist is a semantic question.
        if (d.fileName() == null) {
            diags.warning(d.span(), "this implementation has no implicit unnamed compool; its define-names"
                    + " are not known (9.1)");
            return;
        }
        String text = file(d.fileName());
        if (text == null) {
            diags.warning(d.span(), "compool file '" + d.fileName() + "' not found; its define-names are not"
                    + " known (9.1)");
            return;
        }
        DefineScope compoolScope = new DefineScope();
        Diagnostics compoolDiags = new Diagnostics();
        ParseResult r = parse(new SourceText(d.fileName(), text), StartSymbol.MODULE, compoolScope, compoolDiags);
        List<Decl.Define> found = new ArrayList<>();
        for (Node n : r.nodes()) {
            if (n instanceof Module.Compool c) {
                collectDefines(c.declarations(), found);
            } else {
                diags.error(d.span(), "'" + d.fileName() + "' is not a compool module (9.1)");
                return;
            }
        }
        if (compoolDiags.hasErrors()) {
            diags.error(d.span(), "the compool '" + d.fileName() + "' has errors: "
                    + compoolDiags.all().getFirst().toSpi());
        }
        List<String> wanted = d.allNames() ? null : d.names().stream().map(n -> n.key()).toList();
        for (Decl.Define def : found) {
            if (wanted == null || wanted.contains(Names.key(def.name().text()))) {
                List<Character> params = def.parameters().stream()
                        .map(p -> Character.toUpperCase(p.text().charAt(0))).toList();
                // a formal define parameter list has at least one parameter (2.4)
                defines.define(new org.j73.pre.Definition(def.name().text(), params, !params.isEmpty(),
                        def.body(), def.span()));
            }
        }
    }

    private static void collectDefines(List<Decl> decls, List<Decl.Define> out) {
        for (Decl d : decls) {
            if (d instanceof Decl.Define def) {
                out.add(def);
            } else if (d instanceof Decl.Group g) {
                collectDefines(g.declarations(), out);
            }
        }
    }

    /**
     * Scans and parses the unit with this file name as {@code start}, or returns null if the source
     * set has no such unit. Used for the compools that compool-directives name (9.1).
     */
    public ParseResult parseUnit(String name, StartSymbol start) {
        String text = file(name);
        if (text == null) {
            return null;
        }
        return parse(new SourceText(name, text), start, new DefineScope(), new Diagnostics());
    }

    /** A resolver for the units of a source set; for tools. */
    public SourceResolver resolver() {
        return this::file;
    }
}
