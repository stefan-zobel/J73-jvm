package org.j73.sema;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.j73.ast.Decl;
import org.j73.ast.Directive;
import org.j73.ast.Name;
import org.j73.lex.TokenKind;
import org.j73.sema.bound.BFormula;
import org.j73.source.Span;

/**
 * The semantic constraints of directives (1589C 9): where they may stand and what they name. The
 * front end has already checked the general placement (9.0) and that of compool-directives (9.1).
 */
final class Directives {

    /** A region of the source text. */
    record Region(String source, int start, int end) {
        boolean contains(Span s) {
            Span r = s.root();
            return r.source().name().equals(source) && r.start() >= start && r.start() < end;
        }

        static Region of(Span s) {
            Span r = s.root();
            return new Region(r.source().name(), r.start(), r.end());
        }

        static Region between(Span from, Span to) {
            Span f = from.root();
            Span t = to.root();
            return new Region(f.source().name(), f.end(), t.start());
        }
    }

    /** The place between the heading and the body of a subroutine (9.3, 9.6). */
    static final class Heading {
        final Region region;
        final Symbol.Subroutine subroutine;
        final boolean declaration;
        boolean linkage;
        boolean reducible;

        Heading(Region region, Symbol.Subroutine subroutine, boolean declaration) {
            this.region = region;
            this.subroutine = subroutine;
            this.declaration = declaration;
        }
    }

    record ScopeRegion(Region region, Scope scope) {}

    private final Analyzer a;
    private final List<Directive> all = new ArrayList<>();
    private final Set<Directive> claimed = new HashSet<>();
    private final List<ScopeRegion> scopes = new ArrayList<>();
    private final List<Region> statementRegions = new ArrayList<>();
    private final List<Region> excluded = new ArrayList<>();
    private final List<Region> noInitialize = new ArrayList<>();
    private final List<Heading> headings = new ArrayList<>();
    /** Pairs of a subroutine-declaration and the definition of the same subroutine. */
    private final List<Heading[]> pairs = new ArrayList<>();

    Directives(Analyzer analyzer) {
        this.a = analyzer;
    }

    void setDirectives(List<Directive> directives) {
        all.clear();
        all.addAll(directives);
    }

    List<Directive> all() {
        return all;
    }

    // ------------------------------------------------------------------ recording

    void scope(Span span, Scope s) {
        scopes.add(new ScopeRegion(Region.of(span), s));
    }

    /** The statements of a routine start at {@code first} and end with {@code body}; nested subroutines are excluded. */
    void statements(Span first, Span body) {
        Span f = first.root();
        Span b = body.root();
        statementRegions.add(new Region(f.source().name(), f.start(), b.end()));
    }

    void excludeFromStatements(Span s) {
        excluded.add(Region.of(s));
    }

    void noInitialize(Span s) {
        noInitialize.add(Region.of(s));
    }

    Heading heading(Span heading, Span body, Symbol.Subroutine sub, boolean declaration) {
        Heading h = new Heading(Region.between(heading, body), sub, declaration);
        headings.add(h);
        return h;
    }

    void pair(Heading declaration, Heading definition) {
        if (declaration != null && definition != null) {
            pairs.add(new Heading[] {declaration, definition});
        }
    }

    /**
     * Whether an !ORDER directive immediately follows the BEGIN of a block-body-part or
     * ordinary-table-body that spans {@code container} and whose first declaration is the first of
     * {@code body} (9.11).
     */
    boolean orderIn(Span container, List<Decl> body) {
        if (body.isEmpty()) {
            return false;
        }
        Region c = Region.of(container);
        int firstDecl = body.getFirst().span().root().start();
        for (Directive d : all) {
            if (d.word().equals("ORDER") && !claimed.contains(d) && c.contains(d.span())
                    && d.span().root().start() < firstDecl && d.after() != null && d.after().is(TokenKind.BEGIN)) {
                claimed.add(d);
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ checking

    /**
     * Marks the STATIC data objects declared from an initialize-directive to the end of the
     * current namescope, nested namescopes included, as preset to all zero bits (9.10).
     */
    private void initialize(Directive d) {
        Region innermost = null;
        for (ScopeRegion sr : scopes) {
            Region r = sr.region();
            if (r.contains(d.span()) && (innermost == null || r.end() - r.start() < innermost.end() - innermost.start())) {
                innermost = r;
            }
        }
        if (innermost == null) {
            return;
        }
        Span at = d.span().root();
        Region effect = new Region(innermost.source(), at.start(), innermost.end());
        for (ScopeRegion sr : scopes) {
            for (Symbol sym : sr.scope().symbols()) {
                if (sym instanceof Symbol.Data x && x.alloc == Symbol.Alloc.STATIC && !x.formal() && !x.constant
                        && sym.declaration() != null && sym.scope() == sr.scope()
                        && effect.contains(sym.declaration().span())) {
                    x.zeroed = true;
                }
            }
        }
    }

    void check() {
        for (Directive d : all) {
            switch (d.word()) {
                case "ORDER" -> {
                    if (!claimed.contains(d)) {
                        // @constraint 9.11/C2
                        a.error(d.span(), "!ORDER must immediately follow the BEGIN of a block body or ordinary table"
                                + " body (9.11)");
                    }
                }
                case "LINKAGE", "REDUCIBLE" -> headingDirective(d);
                case "INITIALIZE" -> {
                    if (afterStatement(d)) {
                        // @constraint 9.10/C1
                        a.error(d.span(), "!INITIALIZE must not follow a statement (9.10)");
                    } else if (noInitialize.stream().anyMatch(r -> r.contains(d.span()))) {
                        // @constraint 9.10/C1
                        a.error(d.span(), "!INITIALIZE may not appear in a table body, a block body or a"
                                + " subroutine-declaration (9.10)");
                    } else {
                        initialize(d);
                    }
                }
                case "INTERFERENCE" -> {
                    if (afterStatement(d)) {
                        // @constraint 9.5/C1
                        a.error(d.span(), "!INTERFERENCE must not follow a statement (9.5)");
                    }
                    // @constraint 9.5/C2
                    dataNames(d, d.names(), "9.5");
                    Scope s = scopeAt(d);
                    if (s != null) {
                        Symbol left = s.lookup(d.names().getFirst().key());
                        for (Name n : d.names().subList(1, d.names().size())) {
                            a.overlays.interference(left, s.lookup(n.key()));
                        }
                    }
                }
                case "LISTINV", "LISTEXP", "LISTBOTH" -> {
                    if (afterStatement(d)) {
                        // @constraint 9.7.2/C1
                        a.error(d.span(), "!" + d.word() + " must not follow a statement (9.7.2)");
                    }
                }
                case "TRACE" -> trace(d);
                case "BASE", "ISBASE" -> dataNames(d, d.names(), "9.8");
                default -> {
                }
            }
        }
        for (Heading[] p : pairs) {
            if (p[0].linkage != p[1].linkage) {
                // @constraint 9.3/C2
                a.error(p[1].subroutine.declaration().span(), "every declaration and definition of "
                        + p[1].subroutine.name() + " must contain an equivalent !LINKAGE directive if one does (9.3)");
            }
            if (p[0].reducible && !p[1].reducible) {
                // @constraint 9.6/C2
                a.error(p[1].subroutine.declaration().span(), "the function-declaration of " + p[1].subroutine.name()
                        + " contains !REDUCIBLE, so its definition must contain it too (9.6)");
            }
        }
    }

    private void headingDirective(Directive d) {
        boolean linkage = d.word().equals("LINKAGE");
        for (Heading h : headings) {
            if (h.region.contains(d.span())) {
                if (linkage) {
                    h.linkage = true;
                    h.subroutine.linkage = true;
                } else if (!h.subroutine.function) {
                    // @constraint 9.6/C1
                    a.error(d.span(), "!REDUCIBLE may only occur in a function-declaration or function-definition (9.6)");
                } else {
                    h.reducible = true;
                    h.subroutine.reducible = true;
                }
                return;
            }
        }
        if (linkage) {
            // @constraint 9.3/C1
            a.error(d.span(), "!LINKAGE must occur in a subroutine declaration or definition between the heading and the"
                    + " declaration or body (9.3)");
        } else {
            // @constraint 9.6/C1
            a.error(d.span(), "!REDUCIBLE must occur in a function declaration or definition between the heading and"
                    + " the declaration or body (9.6)");
        }
    }

    private boolean afterStatement(Directive d) {
        boolean in = statementRegions.stream().anyMatch(r -> r.contains(d.span()));
        return in && excluded.stream().noneMatch(r -> r.contains(d.span()));
    }

    /** The innermost scope whose text contains the directive. */
    private Scope scopeAt(Directive d) {
        Scope best = null;
        int bestLength = Integer.MAX_VALUE;
        for (ScopeRegion r : scopes) {
            if (r.region().contains(d.span()) && r.region().end() - r.region().start() < bestLength) {
                best = r.scope();
                bestLength = r.region().end() - r.region().start();
            }
        }
        return best;
    }

    /** Whether a name's declaration precedes the directive. */
    private static boolean declaredBefore(Symbol sym, Directive d) {
        if (sym.declaration() == null) {
            return true;
        }
        Span decl = sym.declaration().span().root();
        Span at = d.span().root();
        return !decl.source().name().equals(at.source().name()) || decl.start() < at.start();
    }

    private void dataNames(Directive d, List<Name> names, String section) {
        Scope s = scopeAt(d);
        if (s == null) {
            return;
        }
        for (Name n : names) {
            Symbol sym = s.lookup(n.key());
            if (sym == null || !declaredBefore(sym, d)) {
                // @constraint 9.5/C2
                a.error(n.span(), n.text() + " must be declared before the directive (" + section + ")");
            } else if (!(sym instanceof Symbol.Data)) {
                a.error(n.span(), n.text() + " is " + Declarations.article(sym.kind()) + ", not a data name ("
                        + section + ")");
            }
        }
    }

    private void trace(Directive d) {
        Scope s = scopeAt(d);
        if (s == null) {
            return;
        }
        for (Name n : d.names()) {
            Symbol sym = s.lookup(n.key());
            if (sym instanceof Symbol.Label || sym instanceof Symbol.Subroutine) {
                continue;
            }
            if (sym == null || !declaredBefore(sym, d)) {
                // @constraint 9.4/C1
                a.error(n.span(), n.text() + " must be declared before the !TRACE directive (9.4)");
            }
        }
        if (d.control() != null) {
            BFormula c = a.statements.condition(d.control(), s, "trace control", "9.4");
            // @constraint 9.4/C2
            if (c.type().isError()) {
                return;
            }
        }
    }
}
