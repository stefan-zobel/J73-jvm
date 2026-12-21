package org.j73.parse;

import static org.j73.lex.TokenKind.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

import org.j73.ast.Decl;
import org.j73.ast.Directive;
import org.j73.ast.Formula;
import org.j73.ast.Module;
import org.j73.ast.Name;
import org.j73.ast.Node;
import org.j73.ast.Preset;
import org.j73.ast.Stmt;
import org.j73.ast.TypeDesc;
import org.j73.diag.Diagnostics;
import org.j73.lex.Token;
import org.j73.lex.TokenKind;
import org.j73.pre.DefineScope;
import org.j73.pre.TokenSource;
import org.j73.source.Span;
import org.j73.spi.StartSymbol;

/**
 * A recursive-descent parser for MIL-STD-1589C.
 *
 * <p>Each method that recognizes a construct names the syntax equations it implements with a
 * {@code @production} tag; {@code GrammarCoverageTest} checks that every equation of the standard
 * is named somewhere. The typed formula equations of Section 5 are recognized as their union (see
 * {@link Formula}).
 *
 * <p>Error recovery: a syntax error is reported and the parser skips to the end of the current
 * declaration or statement (the next semicolon outside nested BEGIN ... END), so that several
 * errors can be reported in one text.
 */
public final class Parser {

    /** Thrown after a syntax error has been reported, to unwind to a recovery point. */
    private static final class SyntaxError extends RuntimeException {
        private static final long serialVersionUID = 1L;

        SyntaxError() {
            super(null, null, false, false);
        }
    }

    /** A symbol in the lookahead and the state of the source before it was read. */
    private record Fetched(Token token, Object snapshot, int directives, Token lastBefore) {}

    private static final Set<TokenKind> DIRECTIVE_PREDECESSORS =
            EnumSet.of(BEGIN, END, START, DEF, REF, ELSE, FALLTHRU, SEMICOLON);

    private static final Set<TokenKind> INTRINSICS = EnumSet.of(LOC, NEXT, BIT, BYTE, SHIFTL, SHIFTR, ABS,
            SGN, BITSIZE, BYTESIZE, WORDSIZE, LBOUND, UBOUND, NWDSEN, FIRST, LAST, NENT);

    private static final Set<TokenKind> DECLARATION_WORDS = EnumSet.of(ITEM, TABLE, CONSTANT, BLOCK, TYPE,
            LABEL, DEFINE, DEF, REF, OVERLAY, INLINE, PROC);

    private static final Set<TokenKind> RELATIONAL = EnumSet.of(EQ, NE, LT, GT, LE, GE);

    private static final Set<TokenKind> LOGICAL = EnumSet.of(AND, OR, XOR, EQV);

    private final TokenSource source;
    private final Diagnostics diags;
    private final DefineScope defines;
    private final Consumer<Directive> compoolHandler;
    private final List<Fetched> lookahead = new ArrayList<>();
    private boolean rawNext;
    private Token previous;
    private Token lastFetched;
    private final List<Directive> directives = new ArrayList<>();
    private final Set<Token> caseColons = Collections.newSetFromMap(new IdentityHashMap<>());

    /**
     * @param source the symbols
     * @param diags where diagnostics go
     * @param defines the define scopes the source uses, or null if it does not expand defines
     * @param compoolHandler called for each compool-directive, or null
     */
    public Parser(TokenSource source, Diagnostics diags, DefineScope defines, Consumer<Directive> compoolHandler) {
        this.source = source;
        this.diags = diags;
        this.defines = defines;
        this.compoolHandler = compoolHandler;
    }

    // ================================================================ entry points

    /** Parses the whole text as {@code start}. */
    public ParseResult parse(StartSymbol start) {
        List<Node> nodes = new ArrayList<>();
        switch (start) {
            case MODULE -> nodes.addAll(completeProgram());
            case DECLARATIONS -> nodes.addAll(declarationsFragment());
            case STATEMENTS -> nodes.addAll(statementsFragment());
            case FORMULA -> {
                enterScope();
                nodes.addAll(leadingDeclarations());
                try {
                    nodes.add(formula());
                    if (!at(EOF)) {
                        throw error(peek(), "end of the formula expected, found " + peek().display());
                    }
                } catch (SyntaxError e) {
                    // reported
                }
            }
            case DIRECTIVE -> {
                if (!at(EOF)) {
                    error(peek(), "directive expected, found " + peek().display());
                }
            }
        }
        checkDirectivePlacement(start);
        return new ParseResult(start, List.copyOf(nodes), List.copyOf(directives), diags.all());
    }

    /**
     * @production complete-program (1.1)
     * @production module (1.1)
     */
    private List<Module> completeProgram() {
        List<Module> modules = new ArrayList<>();
        do {
            Token before = peek();
            try {
                modules.add(module());
            } catch (SyntaxError e) {
                recoverToTerm();
            }
            if (peek() == before) {
                advance();
            }
        } while (!at(EOF));
        return modules;
    }

    /** Declarations, then subroutine definitions, as in a procedure module. */
    private List<Node> declarationsFragment() {
        enterScope();
        List<Node> nodes = new ArrayList<>();
        boolean definitions = false;
        while (!at(EOF)) {
            Token before = peek();
            try {
                Decl d = at(DEF) && peekIs(1, PROC) || at(PROC) ? subroutine(SubroutineMode.EITHER) : declaration();
                if (d instanceof Decl.SubroutineDefinition) {
                    definitions = true;
                } else if (definitions) {
                    diags.error(d.span(), "declarations precede the subroutine definitions (1.2.2)");
                }
                nodes.add(d);
            } catch (SyntaxError e) {
                recover();
            }
            if (peek() == before) {
                error(peek(), "declaration expected, found " + peek().display());
                advance();
            }
        }
        return nodes;
    }

    /** The declarations before the statements or the formula of a fragment. */
    private List<Node> leadingDeclarations() {
        List<Node> nodes = new ArrayList<>();
        while (atDeclaration()) {
            Token before = peek();
            try {
                nodes.add(declaration());
            } catch (SyntaxError e) {
                recover();
            }
            if (peek() == before) {
                advance();
            }
        }
        return nodes;
    }

    private List<Node> statementsFragment() {
        enterScope();
        List<Node> nodes = new ArrayList<>(leadingDeclarations());
        while (!at(EOF)) {
            Token before = peek();
            try {
                nodes.add(statement(labels()));
            } catch (SyntaxError e) {
                recover();
            }
            if (peek() == before) {
                advance();
            }
        }
        return nodes;
    }

    // ================================================================ symbols

    private Token peek() {
        return peek(0);
    }

    private Token peek(int k) {
        while (lookahead.size() <= k) {
            fetch();
        }
        return lookahead.get(k).token();
    }

    private boolean at(TokenKind k) {
        return peek().kind() == k;
    }

    private boolean peekIs(int k, TokenKind kind) {
        return peek(k).kind() == kind;
    }

    private Token advance() {
        peek();
        Token t = lookahead.removeFirst().token();
        previous = t;
        return t;
    }

    private boolean accept(TokenKind k) {
        if (at(k)) {
            advance();
            return true;
        }
        return false;
    }

    private Token expect(TokenKind k, String context) {
        if (at(k)) {
            return advance();
        }
        throw error(peek(), k.display() + " expected " + context + ", found " + peek().display());
    }

    private SyntaxError error(Token at, String message) {
        diags.error(at.span(), message);
        return new SyntaxError();
    }

    private Span from(Token first) {
        return previous == null ? first.span() : first.span().to(previous.span());
    }

    /** Reads the next symbol into the lookahead; directives are collected on the way. */
    private void fetch() {
        while (true) {
            Object snapshot = source.snapshot();
            int directiveCount = directives.size();
            Token lastBefore = lastFetched;
            boolean expand = !rawNext;
            Token t = source.next(expand);
            if (t.is(TEXT_DIRECTIVE)) {
                directives.add(new Directive(t.text(), null, List.of(), List.of(), false, ' ', null, null,
                        List.of(), lastFetched, t.span()));
                continue;
            }
            if (t.is(BANG)) {
                directive(t);
                continue;
            }
            rawNext = false;
            lastFetched = t;
            lookahead.add(new Fetched(t, snapshot, directiveCount, lastBefore));
            return;
        }
    }

    /**
     * Discards the lookahead so that its symbols are read again: after a scope ends, a name in
     * the lookahead may no longer be a define-name, or may be another one.
     */
    private void rescan() {
        if (lookahead.isEmpty()) {
            return;
        }
        Fetched first = lookahead.getFirst();
        source.rewind(first.snapshot());
        while (directives.size() > first.directives()) {
            directives.removeLast();
        }
        lastFetched = first.lastBefore();
        lookahead.clear();
    }

    private void enterScope() {
        if (defines != null) {
            defines.enter();
        }
    }

    private void exitScope() {
        if (defines != null) {
            defines.exit();
            rescan();
        }
    }

    /**
     * Reads a name that is being declared: it is not a define-call there (2.4.1), and it hides
     * a define-name of an enclosing scope (2.4).
     *
     * @production item-name (2.1.1)
     * @production table-name (2.1.2)
     * @production table-item-name (2.1.2.3)
     * @production constant-item-name (2.1.3)
     * @production constant-table-name (2.1.3)
     * @production block-name (2.1.4)
     * @production item-type-name (2.2)
     * @production table-type-name (2.2)
     * @production block-type-name (2.2)
     * @production statement-name (4.0)
     * @production procedure-name (3.1)
     * @production function-name (3.2)
     * @production program-name (1.2.3)
     * @production compool-name (1.2.1)
     * @production input-parameter-name (3.3)
     * @production output-parameter-name (3.3)
     */
    private Name declaredName(String what) {
        if (!lookahead.isEmpty()) {
            rescan();
        }
        rawNext = true;
        Token t = peek();
        rawNext = false;
        if (t.is(NAME)) {
            advance();
            if (defines != null) {
                defines.declareOther(t.text());
            }
            return new Name(t.text(), t.span());
        }
        if (t.is(LETTER)) {
            advance();
            diags.error(t.span(), "a name has at least two characters (8.2.1); a single letter cannot be "
                    + what);
            return new Name(t.text(), t.span());
        }
        if (t.kind().isReserved()) {
            throw error(t, what + " expected, found the reserved word " + t.kind().name()
                    + ", which cannot be used as a name (8.2.2)");
        }
        throw error(t, what + " expected, found " + t.display());
    }

    /** A name that is used, not declared. */
    private Name name(String what) {
        Token t = peek();
        if (t.is(NAME)) {
            advance();
            return new Name(t.text(), t.span());
        }
        if (t.kind().isReserved()) {
            throw error(t, what + " expected, found the reserved word " + t.kind().name()
                    + ", which cannot be used as a name (8.2.2)");
        }
        throw error(t, what + " expected, found " + t.display());
    }

    // ================================================================ recovery

    /** Skips to the end of the current declaration or statement. */
    private void recover() {
        int depth = 0;
        while (true) {
            Token t = peek();
            switch (t.kind()) {
                case EOF, TERM -> {
                    return;
                }
                case BEGIN -> {
                    depth++;
                    advance();
                }
                case END -> {
                    if (depth == 0) {
                        return;
                    }
                    depth--;
                    advance();
                }
                case SEMICOLON -> {
                    advance();
                    if (depth == 0) {
                        return;
                    }
                }
                default -> advance();
            }
        }
    }

    private void recoverToTerm() {
        while (!at(EOF) && !at(TERM)) {
            advance();
        }
        accept(TERM);
    }

    // ================================================================ modules (1.2)

    /**
     * @production compool-module (1.2.1)
     * @production procedure-module (1.2.2)
     * @production main-program-module (1.2.3)
     * @production non-nested-subroutine (1.2.2)
     */
    private Module module() {
        Token start = expect(START, "at the beginning of a module (1.2)");
        enterScope();
        try {
            if (accept(COMPOOL)) {
                Name name = declaredName("compool-name");
                expect(SEMICOLON, "after the compool-name (1.2.1)");
                List<Decl> decls = new ArrayList<>();
                while (!at(TERM) && !at(EOF)) {
                    Token before = peek();
                    try {
                        Decl d = declaration();
                        checkCompoolDeclaration(d);
                        decls.add(d);
                    } catch (SyntaxError e) {
                        recover();
                    }
                    if (peek() == before) {
                        error(peek(), "compool-declaration or TERM expected, found " + peek().display());
                        advance();
                    }
                }
                expect(TERM, "at the end of the compool module (1.2.1)");
                return new Module.Compool(name, decls, from(start));
            }
            List<Decl> decls = new ArrayList<>();
            List<Decl.SubroutineDefinition> subs = new ArrayList<>();
            while (!at(TERM) && !at(EOF) && !at(PROGRAM)) {
                Token before = peek();
                try {
                    if (at(PROC) || (at(DEF) && peekIs(1, PROC))) {
                        Decl d = subroutine(SubroutineMode.EITHER);
                        if (d instanceof Decl.SubroutineDefinition def) {
                            subs.add(def);
                        } else if (!subs.isEmpty()) {
                            diags.error(d.span(), "declarations precede the subroutine definitions of a module (1.2.2)");
                            decls.add(d);
                        } else {
                            decls.add(d);
                        }
                    } else {
                        Decl d = declaration();
                        if (!subs.isEmpty()) {
                            diags.error(d.span(), "declarations precede the subroutine definitions of a module (1.2.2)");
                        }
                        decls.add(d);
                    }
                } catch (SyntaxError e) {
                    recover();
                }
                if (peek() == before) {
                    error(peek(), "declaration, subroutine definition or TERM expected, found " + peek().display());
                    advance();
                }
            }
            if (at(PROGRAM)) {
                Token program = advance();
                if (!subs.isEmpty()) {
                    diags.error(program.span(), "in a main program module, subroutine definitions follow the"
                            + " program-body (1.2.3)");
                }
                Name name = declaredName("program-name");
                expect(SEMICOLON, "after the program-name (1.2.3)");
                enterScope();
                Decl.Body body;
                try {
                    body = body("program-body (1.2.3)");
                } finally {
                    exitScope();
                }
                List<Decl.SubroutineDefinition> after = new ArrayList<>();
                while (!at(TERM) && !at(EOF)) {
                    Token before = peek();
                    try {
                        if (at(PROC) || (at(DEF) && peekIs(1, PROC))) {
                            Decl d = subroutine(SubroutineMode.DEFINITION);
                            if (d instanceof Decl.SubroutineDefinition def) {
                                after.add(def);
                            }
                        } else {
                            throw error(peek(), "subroutine definition or TERM expected after the program-body"
                                    + " (1.2.3), found " + peek().display());
                        }
                    } catch (SyntaxError e) {
                        recover();
                    }
                    if (peek() == before) {
                        advance();
                    }
                }
                expect(TERM, "at the end of the main program module (1.2.3)");
                return new Module.MainProgram(decls, name, body, after, from(start));
            }
            expect(TERM, "at the end of the procedure module (1.2.2)");
            return new Module.Procedures(decls, subs, from(start));
        } finally {
            exitScope();
        }
    }

    /**
     * @production compool-declaration (2.0)
     */
    private void checkCompoolDeclaration(Decl d) {
        boolean ok = switch (d) {
            case Decl.External e -> true;
            case Decl.Item i -> i.constant();
            case Decl.Table t -> t.constant();
            case Decl.ItemType t -> true;
            case Decl.TableType t -> true;
            case Decl.BlockType t -> true;
            case Decl.Define x -> true;
            case Decl.Overlay o -> true;
            case Decl.Null n -> true;
            case Decl.Group g -> {
                g.declarations().forEach(this::checkCompoolDeclaration);
                yield true;
            }
            default -> false;
        };
        if (!ok) {
            diags.error(d.span(), "not a compool-declaration: a compool module contains only external,"
                    + " constant, type, define, overlay and null declarations (2.0)");
        }
    }

    // ================================================================ declarations (2)

    /** Whether the next symbols begin a declaration (and not a statement). */
    private boolean atDeclaration() {
        if (DECLARATION_WORDS.contains(peek().kind()) || at(SEMICOLON)) {
            return true;
        }
        if (at(BEGIN)) {
            int k = 0;
            while (peekIs(k, BEGIN)) {
                k++;
            }
            Token t = peek(k);
            return DECLARATION_WORDS.contains(t.kind()) || (k == 1 && t.is(END));
        }
        return false;
    }

    /**
     * @production declaration (2.0)
     * @production data-declaration (2.1)
     * @production type-declaration (2.2)
     * @production subroutine-declaration (3.0)
     */
    private Decl declaration() {
        Token t = peek();
        return switch (t.kind()) {
            case ITEM -> itemDeclaration(false, advance());
            case TABLE -> tableDeclaration(false, advance());
            case CONSTANT -> constantDeclaration();
            case BLOCK -> blockDeclaration();
            case TYPE -> typeDeclaration();
            case LABEL -> statementNameDeclaration();
            case DEFINE -> defineDeclaration();
            case DEF, REF -> externalDeclaration();
            case OVERLAY -> overlayDeclaration();
            case INLINE -> inlineDeclaration();
            case PROC -> subroutine(SubroutineMode.DECLARATION);
            case SEMICOLON, BEGIN -> nullOrGroup();
            default -> throw error(t, "declaration expected, found " + t.display());
        };
    }

    /**
     * @production null-declaration (2.7)
     */
    private Decl nullOrGroup() {
        Token first = peek();
        if (accept(SEMICOLON)) {
            return new Decl.Null(first.span());
        }
        expect(BEGIN, "");
        if (accept(END)) {
            return new Decl.Null(from(first));
        }
        List<Decl> decls = new ArrayList<>();
        while (!at(END) && !at(EOF) && !at(TERM)) {
            Token before = peek();
            try {
                decls.add(declaration());
            } catch (SyntaxError e) {
                recover();
            }
            if (peek() == before) {
                error(peek(), "declaration or END expected, found " + peek().display());
                advance();
            }
        }
        expect(END, "at the end of the declarations (2.0)");
        return new Decl.Group(decls, from(first));
    }

    /**
     * @production item-declaration (2.1.1)
     * @production item-preset (2.1.6)
     * @production item-preset-value (2.1.6)
     * @production allocation-specifier (2.1.5)
     */
    private Decl.Item itemDeclaration(boolean constant, Token first) {
        Name name = declaredName(constant ? "constant-item-name" : "item-name");
        boolean isStatic = !constant && accept(STATIC);
        TypeDesc type = itemType(TypeContext.ITEM);
        Formula preset = null;
        if (accept(EQ)) {
            preset = formula();
        } else if (constant) {
            throw error(peek(), "a constant item declaration has an item-preset (2.1.3), found " + peek().display());
        }
        expect(SEMICOLON, "at the end of the item declaration (2.1.1)");
        return new Decl.Item(constant, name, isStatic, type, preset, from(first));
    }

    /**
     * @production constant-declaration (2.1.3)
     */
    private Decl constantDeclaration() {
        Token first = advance();
        if (at(ITEM)) {
            advance();
            return itemDeclaration(true, first);
        }
        if (at(TABLE)) {
            advance();
            return tableDeclaration(true, first);
        }
        throw error(peek(), "ITEM or TABLE expected after CONSTANT (2.1.3), found " + peek().display());
    }

    /**
     * @production table-declaration (2.1.2)
     * @production table-description (2.1.2)
     */
    private Decl.Table tableDeclaration(boolean constant, Token first) {
        Name name = declaredName(constant ? "constant-table-name" : "table-name");
        boolean isStatic = !constant && accept(STATIC);
        List<Decl.Dimension> dims = at(LPAREN) ? dimensionList() : List.of();
        Decl.TableDescription desc = tableDescription(false);
        return new Decl.Table(constant, name, isStatic, dims, desc, from(first));
    }

    /**
     * @production dimension-list (2.1.2.1)
     * @production dimension (2.1.2.1)
     * @production lower-bound-option (2.1.2.1)
     * @production lower-bound (2.1.2.1)
     * @production upper-bound (2.1.2.1)
     */
    private List<Decl.Dimension> dimensionList() {
        expect(LPAREN, "");
        List<Decl.Dimension> dims = new ArrayList<>();
        do {
            Token first = peek();
            if (at(STAR) && (peekIs(1, COMMA) || peekIs(1, RPAREN))) {
                advance();
                dims.add(new Decl.Dimension(null, null, first.span()));
                continue;
            }
            Formula a = numericFormula();
            if (accept(COLON)) {
                Formula b = numericFormula();
                dims.add(new Decl.Dimension(a, b, from(first)));
            } else {
                dims.add(new Decl.Dimension(null, a, from(first)));
            }
        } while (accept(COMMA));
        expect(RPAREN, "at the end of the dimension list (2.1.2.1)");
        return dims;
    }

    /**
     * The part of a table declaration after the dimension list, or of a table type declaration
     * after its dimension list.
     *
     * @production structure-specifier (2.1.2.2)
     * @production bits-per-entry (2.1.2.2)
     * @production like-option (2.2)
     * @production entry-specifier (2.1.2)
     * @production table-type-specifier (2.2)
     */
    private Decl.TableDescription tableDescription(boolean typeDeclaration) {
        Token first = peek();
        Decl.Structure structure = null;
        if (at(PARALLEL)) {
            advance();
            structure = new Decl.Structure(true, null, first.span());
        } else if (peek().isLetter('T') && !peekIs(1, LPAREN)) {
            Token t = advance();
            Formula bits = null;
            if (bitsPerEntryFollows()) {
                bits = numericFormula();
            }
            structure = new Decl.Structure(false, bits, from(t));
        }
        Name like = null;
        if (typeDeclaration && accept(LIKE)) {
            like = name("table-type-name after LIKE (2.2)");
        }
        Decl.Entry entry = entrySpecifier();
        return new Decl.TableDescription(structure, like, entry, from(first));
    }

    /**
     * Whether a {@code <bits-per-entry>} follows {@code T}. A name there may also be the type
     * name of the entry; it is taken as the bits-per-entry if an entry specifier still follows it
     * or if it is followed by a semicolon and a table body.
     */
    private boolean bitsPerEntryFollows() {
        Token t = peek();
        if (!startsFormula(t) || startsEntry(t, peek(1))) {
            return false;
        }
        if (!t.is(NAME)) {
            return true;
        }
        Token n = peek(1);
        if (startsEntry(n, peek(2)) && !n.is(SEMICOLON) && !n.is(EQ)) {
            return true;
        }
        return n.is(SEMICOLON) && (peekIs(2, ITEM) || peekIs(2, BEGIN));
    }

    /** Whether {@code t} (followed by {@code n}) begins an entry specifier or a type. */
    private boolean startsEntry(Token t, Token n) {
        if (t.is(LETTER)) {
            return t.isLetterIn("WVNMDSUFABCP") && !n.is(LPAREN);
        }
        return t.is(STATUS) || t.is(SEMICOLON) || t.is(EQ);
    }

    /**
     * @production ordinary-entry-specifier (2.1.2.3)
     * @production packing-specifier (2.1.2.3)
     * @production ordinary-table-body (2.1.2.3)
     * @production ordinary-table-options (2.1.2.3)
     * @production specified-entry-specifier (2.1.2.4)
     * @production words-per-entry (2.1.2.4)
     * @production entry-size (2.1.2.4)
     * @production specified-item-description (2.1.2.4)
     * @production specified-table-body (2.1.2.4)
     * @production specified-table-options (2.1.2.4)
     * @production table-preset (2.1.6)
     */
    private Decl.Entry entrySpecifier() {
        Token first = peek();
        if ((first.isLetter('W') || first.isLetter('V')) && !peekIs(1, LPAREN)) {
            boolean variable = advance().isLetter('V');
            Formula size = null;
            if (!variable && wordsPerEntrySizeFollows()) {
                size = numericFormula();
            }
            if (at(EQ) || at(SEMICOLON)) {
                Preset preset = accept(EQ) ? presetList(false) : null;
                expect(SEMICOLON, "after the specified entry specifier (2.1.2.4)");
                List<Decl> body = tableBody(true);
                return new Decl.SpecifiedEntry(variable, size, null, null, preset, body, from(first));
            }
            TypeDesc type = itemType(TypeContext.TABLE_ITEM);
            Decl.Location loc = location();
            Preset preset = accept(EQ) ? presetList(false) : null;
            expect(SEMICOLON, "after the specified entry specifier (2.1.2.4)");
            return new Decl.SpecifiedEntry(variable, size, type, loc, preset, null, from(first));
        }
        char packing = packing();
        if (at(EQ) || at(SEMICOLON)) {
            Preset preset = accept(EQ) ? presetList(false) : null;
            expect(SEMICOLON, "after the entry specifier (2.1.2.3)");
            List<Decl> body = tableBody(false);
            return new Decl.OrdinaryEntry(packing, null, preset, body, from(first));
        }
        TypeDesc type = itemType(TypeContext.ITEM);
        Preset preset = accept(EQ) ? presetList(false) : null;
        expect(SEMICOLON, "after the entry specifier (2.1.2.3)");
        return new Decl.OrdinaryEntry(packing, type, preset, null, from(first));
    }

    /** Whether the size of {@code W} follows: a formula, but not a type and not a type name before POS. */
    private boolean wordsPerEntrySizeFollows() {
        Token t = peek();
        if (!startsFormula(t) || startsEntry(t, peek(1))) {
            return false;
        }
        return !(t.is(NAME) && peekIs(1, POS));
    }

    private char packing() {
        if (peek().isLetterIn("NMD") && !peekIs(1, LPAREN)) {
            return Character.toUpperCase(advance().text().charAt(0));
        }
        return ' ';
    }

    /**
     * A table body: one table item declaration, or BEGIN ... END with table item declarations
     * and null declarations.
     */
    private List<Decl> tableBody(boolean specified) {
        List<Decl> items = new ArrayList<>();
        if (at(ITEM)) {
            items.add(tableItem(specified));
            return items;
        }
        if (!at(BEGIN)) {
            throw error(peek(), "table body expected: ITEM or BEGIN (2.1.2.3), found " + peek().display());
        }
        advance();
        while (!at(END) && !at(EOF) && !at(TERM)) {
            Token before = peek();
            try {
                if (at(ITEM)) {
                    items.add(tableItem(specified));
                } else if (at(SEMICOLON) || (at(BEGIN) && peekIs(1, END))) {
                    items.add(nullOrGroup());
                } else {
                    throw error(peek(), "table item declaration or END expected (2.1.2.3), found "
                            + peek().display());
                }
            } catch (SyntaxError e) {
                recover();
            }
            if (peek() == before) {
                advance();
            }
        }
        if (items.isEmpty()) {
            error(peek(), "a table body declares at least one item (2.1.2.3)");
        }
        expect(END, "at the end of the table body (2.1.2.3)");
        return items;
    }

    /**
     * @production ordinary-table-item-declaration (2.1.2.3)
     * @production specified-table-item-declaration (2.1.2.4)
     */
    private Decl.TableItem tableItem(boolean specified) {
        Token first = expect(ITEM, "");
        Name name = declaredName("table-item-name");
        TypeDesc type = itemType(specified ? TypeContext.TABLE_ITEM : TypeContext.ORDINARY_TABLE_ITEM);
        char packing = ' ';
        Decl.Location loc = null;
        if (specified) {
            loc = location();
        } else {
            packing = packing();
        }
        Preset preset = accept(EQ) ? presetList(false) : null;
        expect(SEMICOLON, "at the end of the table item declaration (2.1.2.3)");
        return new Decl.TableItem(name, type, packing, loc, preset, from(first));
    }

    /**
     * @production location-specifier (2.1.2.4)
     * @production starting-bit (2.1.2.4)
     * @production starting-word (2.1.2.4)
     */
    private Decl.Location location() {
        Token first = expect(POS, "before the location of a specified table item (2.1.2.4)");
        expect(LPAREN, "after POS (2.1.2.4)");
        Formula bit = null;
        if (at(STAR) && peekIs(1, COMMA)) {
            advance();
        } else {
            bit = numericFormula();
        }
        expect(COMMA, "between the starting bit and the starting word (2.1.2.4)");
        Formula word = numericFormula();
        expect(RPAREN, "after the location specifier (2.1.2.4)");
        return new Decl.Location(bit, word, from(first));
    }

    /**
     * A table or block preset list.
     *
     * @production table-preset-list (2.1.6)
     * @production default-preset-sublist (2.1.6)
     * @production specified-preset-sublist (2.1.6)
     * @production preset-index-specifier (2.1.6)
     * @production constant-index (2.1.6)
     * @production preset-values-option (2.1.6)
     * @production repetition-count (2.1.6)
     * @production block-preset (2.1.6)
     * @production block-preset-list (2.1.6)
     * @production block-preset-values-option (2.1.6)
     */
    private Preset presetList(boolean block) {
        Token first = peek();
        List<Preset.Option> options = presetOptions(block);
        return new Preset(options, from(first));
    }

    private List<Preset.Option> presetOptions(boolean block) {
        List<Preset.Option> options = new ArrayList<>();
        do {
            options.add(presetOption(block));
        } while (accept(COMMA));
        return options;
    }

    private Preset.Option presetOption(boolean block) {
        Token first = peek();
        if (at(POS)) {
            advance();
            expect(LPAREN, "after POS (2.1.6)");
            List<Formula> indexes = new ArrayList<>();
            do {
                indexes.add(numericFormula());
            } while (accept(COMMA));
            expect(RPAREN, "after the preset indexes (2.1.6)");
            expect(COLON, "after the preset index specifier (2.1.6)");
            Preset.Option o = presetOption(block);
            return new Preset.Positioned(indexes, o, from(first));
        }
        if (at(COMMA) || at(SEMICOLON) || at(RPAREN)) {
            return new Preset.Omitted(first.span());
        }
        if (block && at(LPAREN) && !conversionBracketAhead()) {
            advance();
            List<Preset.Option> inner = presetOptions(true);
            expect(RPAREN, "after the nested preset list (2.1.6)");
            return new Preset.Nested(inner, from(first));
        }
        Formula f = formula();
        if (at(LPAREN)) {
            advance();
            List<Preset.Option> inner = presetOptions(block);
            expect(RPAREN, "after the repeated preset values (2.1.6)");
            return new Preset.Repetition(f, inner, from(first));
        }
        return new Preset.Value(f, from(first));
    }

    /**
     * @production block-declaration (2.1.4)
     * @production block-body-part (2.1.4)
     * @production block-body-options (2.1.4)
     */
    private Decl blockDeclaration() {
        Token first = advance();
        Name name = declaredName("block-name");
        boolean isStatic = accept(STATIC);
        if (accept(SEMICOLON)) {
            List<Decl> body = blockBodyPart();
            return new Decl.Block(name, isStatic, body, null, null, from(first));
        }
        Name typeName = name("block-type-name or ';' (2.1.4)");
        Preset preset = accept(EQ) ? presetList(true) : null;
        expect(SEMICOLON, "at the end of the block declaration (2.1.4)");
        return new Decl.Block(name, isStatic, null, typeName, preset, from(first));
    }

    private List<Decl> blockBodyPart() {
        if (at(SEMICOLON)) {
            Token t = advance();
            return List.of(new Decl.Null(t.span()));
        }
        if (at(BEGIN)) {
            Token first = advance();
            if (at(END)) {
                advance();
                return List.of(new Decl.Null(from(first)));
            }
            List<Decl> decls = new ArrayList<>();
            while (!at(END) && !at(EOF) && !at(TERM)) {
                Token before = peek();
                try {
                    Decl d = declaration();
                    if (!(d instanceof Decl.Item || d instanceof Decl.Table || d instanceof Decl.Block
                            || d instanceof Decl.Overlay || d instanceof Decl.Null)) {
                        diags.error(d.span(), "a block contains only data, overlay and null declarations (2.1.4)");
                    }
                    decls.add(d);
                } catch (SyntaxError e) {
                    recover();
                }
                if (peek() == before) {
                    advance();
                }
            }
            expect(END, "at the end of the block body (2.1.4)");
            return decls;
        }
        Decl d = declaration();
        if (!(d instanceof Decl.Item || d instanceof Decl.Table || d instanceof Decl.Block)) {
            diags.error(d.span(), "the body of a block is a data declaration, a null declaration, or BEGIN ... END"
                    + " (2.1.4)");
        }
        return List.of(d);
    }

    /**
     * @production item-type-declaration (2.2)
     * @production table-type-declaration (2.2)
     * @production block-type-declaration (2.2)
     */
    private Decl typeDeclaration() {
        Token first = advance();
        Name name = declaredName("type name");
        if (accept(TABLE)) {
            List<Decl.Dimension> dims = at(LPAREN) ? dimensionList() : List.of();
            Decl.TableDescription desc = tableDescription(true);
            return new Decl.TableType(name, dims, desc, null, from(first));
        }
        if (accept(BLOCK)) {
            List<Decl> body = blockBodyPart();
            return new Decl.BlockType(name, body, from(first));
        }
        TypeDesc type = itemType(TypeContext.ITEM);
        expect(SEMICOLON, "at the end of the type declaration (2.2)");
        return new Decl.ItemType(name, type, from(first));
    }

    /**
     * @production statement-name-declaration (2.3)
     */
    private Decl statementNameDeclaration() {
        Token first = advance();
        List<Name> names = new ArrayList<>();
        do {
            names.add(declaredName("statement-name"));
        } while (accept(COMMA));
        expect(SEMICOLON, "at the end of the statement name declaration (2.3)");
        return new Decl.StatementNames(names, from(first));
    }

    /**
     * The symbols of a define-declaration as the token stream passes them on; it has already
     * recorded the definition.
     *
     * @production define-declaration (2.4)
     * @production definition-part (2.4)
     * @production formal-define-parameter-list (2.4)
     * @production formal-define-parameter (2.4)
     * @production define-name (2.4)
     */
    private Decl defineDeclaration() {
        Token first = advance();
        Token n = advance();
        if (!n.is(NAME) && !n.is(LETTER)) {
            throw new SyntaxError(); // reported by the token stream
        }
        List<Name> params = new ArrayList<>();
        if (accept(LPAREN)) {
            do {
                Token p = advance();
                if (!p.is(LETTER)) {
                    throw new SyntaxError();
                }
                params.add(new Name(p.text(), p.span()));
            } while (accept(COMMA));
            if (!accept(RPAREN)) {
                throw new SyntaxError();
            }
        }
        if (!at(DEFINE_STRING)) {
            throw new SyntaxError();
        }
        String body = advance().text();
        expect(SEMICOLON, "at the end of the define declaration (2.4)");
        return new Decl.Define(new Name(n.text(), n.span()), params, body, from(first));
    }

    /**
     * @production external-declaration (2.5)
     * @production def-specification (2.5.1)
     * @production simple-def (2.5.1)
     * @production compound-def (2.5.1)
     * @production def-specification-choice (2.5.1)
     * @production def-block-instantiation (2.5.1)
     * @production ref-specification (2.5.2)
     * @production simple-ref (2.5.2)
     * @production compound-ref (2.5.2)
     * @production ref-specification-choice (2.5.2)
     */
    private Decl externalDeclaration() {
        Token first = advance();
        boolean def = first.is(DEF);
        List<Decl> choices = new ArrayList<>();
        if (at(BEGIN) && !peekIs(1, END)) {
            advance();
            while (!at(END) && !at(EOF) && !at(TERM)) {
                Token before = peek();
                try {
                    choices.add(externalChoice(def));
                } catch (SyntaxError e) {
                    recover();
                }
                if (peek() == before) {
                    advance();
                }
            }
            expect(END, "at the end of the compound " + (def ? "DEF" : "REF") + " (2.5)");
            return new Decl.External(def, true, choices, from(first));
        }
        choices.add(externalChoice(def));
        return new Decl.External(def, false, choices, from(first));
    }

    private Decl externalChoice(boolean def) {
        Token t = peek();
        switch (t.kind()) {
            case SEMICOLON:
                return nullOrGroup();
            case BEGIN:
                if (peekIs(1, END)) {
                    return nullOrGroup();
                }
                break;
            case ITEM:
                return itemDeclaration(false, advance());
            case TABLE:
                return tableDeclaration(false, advance());
            case CONSTANT:
                return constantDeclaration();
            case BLOCK:
                if (def && peekIs(1, INSTANCE)) {
                    advance();
                    advance();
                    Name n = name("block-name (2.5.1)");
                    expect(SEMICOLON, "after BLOCK INSTANCE name (2.5.1)");
                    return new Decl.BlockInstance(n, from(t));
                }
                return blockDeclaration();
            case LABEL:
                return statementNameDeclaration();
            case PROC:
                if (!def) {
                    return subroutine(SubroutineMode.DECLARATION);
                }
                break;
            default:
                break;
        }
        throw error(t, (def ? "a DEF specification declares data, a block instance or statement names (2.5.1)"
                : "a REF specification declares data, subroutines or statement names (2.5.2)")
                + "; found " + t.display());
    }

    /**
     * @production overlay-declaration (2.6)
     * @production absolute-address (2.6)
     * @production overlay-address (2.6)
     * @production overlay-expression (2.6)
     * @production overlay-string (2.6)
     * @production overlay-element (2.6)
     * @production spacer (2.6)
     * @production data-name (2.6)
     */
    private Decl overlayDeclaration() {
        Token first = advance();
        Formula address = null;
        if (accept(POS)) {
            expect(LPAREN, "after POS (2.6)");
            address = numericFormula();
            expect(RPAREN, "after the overlay address (2.6)");
            expect(COLON, "after the absolute address (2.6)");
        }
        List<List<Decl.OverlayElement>> expr = overlayExpression();
        expect(SEMICOLON, "at the end of the overlay declaration (2.6)");
        return new Decl.Overlay(address, expr, from(first));
    }

    private List<List<Decl.OverlayElement>> overlayExpression() {
        List<List<Decl.OverlayElement>> strings = new ArrayList<>();
        do {
            List<Decl.OverlayElement> s = new ArrayList<>();
            do {
                Token t = peek();
                if (t.isLetter('W')) {
                    advance();
                    s.add(new Decl.Spacer(numericFormula(), from(t)));
                } else if (t.is(LPAREN)) {
                    advance();
                    List<List<Decl.OverlayElement>> inner = overlayExpression();
                    expect(RPAREN, "after the nested overlay expression (2.6)");
                    s.add(new Decl.OverlayGroup(inner, from(t)));
                } else {
                    Name n = name("data name, spacer or '(' in the overlay expression (2.6)");
                    s.add(new Decl.OverlayName(n, n.span()));
                }
            } while (accept(COMMA));
            strings.add(s);
        } while (accept(COLON));
        return strings;
    }

    /**
     * @production inline-declaration (3.4)
     * @production subroutine-name (3.3)
     */
    private Decl inlineDeclaration() {
        Token first = advance();
        List<Name> names = new ArrayList<>();
        do {
            names.add(name("subroutine name (3.4)"));
        } while (accept(COMMA));
        expect(SEMICOLON, "at the end of the inline declaration (3.4)");
        return new Decl.Inline(names, from(first));
    }

    // ================================================================ item types (2.1.1)

    /** Where an item type description stands; decides what may follow it. */
    private enum TypeContext {
        /** Followed by a preset, a semicolon, or {@code *)}. */
        ITEM,
        /** In an ordinary table item declaration: a packing specifier may follow. */
        ORDINARY_TABLE_ITEM,
        /** In a specified entry or table item: POS follows. */
        TABLE_ITEM
    }

    /**
     * @production item-type-description (2.1.1)
     * @production integer-type-description (2.1.1.1)
     * @production integer-item-description (2.1.1.1)
     * @production integer-size (2.1.1.1)
     * @production integer-type-name (2.1.1.1)
     * @production floating-type-description (2.1.1.2)
     * @production floating-item-description (2.1.1.2)
     * @production round-or-truncate (2.1.1.2)
     * @production precision (2.1.1.2)
     * @production floating-type-name (2.1.1.2)
     * @production fixed-type-description (2.1.1.3)
     * @production fixed-item-description (2.1.1.3)
     * @production scale-specifier (2.1.1.3)
     * @production fraction-specifier (2.1.1.3)
     * @production fixed-type-name (2.1.1.3)
     * @production bit-type-description (2.1.1.4)
     * @production bit-item-description (2.1.1.4)
     * @production bit-size (2.1.1.4)
     * @production bit-type-name (2.1.1.4)
     * @production character-type-description (2.1.1.5)
     * @production character-item-description (2.1.1.5)
     * @production character-size (2.1.1.5)
     * @production character-type-name (2.1.1.5)
     * @production status-type-description (2.1.1.6)
     * @production status-type-name (2.1.1.6)
     * @production pointer-type-description (2.1.1.7)
     * @production pointer-item-description (2.1.1.7)
     * @production pointer-type-name (2.1.1.7)
     * @production type-name (2.1.1.7)
     */
    private TypeDesc itemType(TypeContext ctx) {
        Token t = peek();
        if (t.is(STATUS)) {
            return statusType();
        }
        if (t.is(NAME)) {
            advance();
            Name n = new Name(t.text(), t.span());
            return new TypeDesc.TypeName(n, t.span());
        }
        if (!t.is(LETTER) || !t.isLetterIn("SUFABCP")) {
            throw error(t, "item type description expected: S, U, F, A, B, C, P, STATUS or a type name (2.1.1),"
                    + " found " + t.display());
        }
        advance();
        char letter = Character.toUpperCase(t.text().charAt(0));
        switch (letter) {
            case 'S', 'U' -> {
                char r = roundOrTruncate();
                Formula size = sizeFollows(ctx) ? numericFormula() : null;
                return new TypeDesc.IntegerType(letter == 'S', r, size, from(t));
            }
            case 'F' -> {
                char r = roundOrTruncate();
                Formula precision = sizeFollows(ctx) ? numericFormula() : null;
                return new TypeDesc.FloatingType(r, precision, from(t));
            }
            case 'A' -> {
                char r = roundOrTruncate();
                if (!startsFormula(peek())) {
                    throw error(peek(), "a fixed type description has a scale specifier (2.1.1.3), found "
                            + peek().display());
                }
                Formula scale = numericFormula();
                Formula fraction = accept(COMMA) ? numericFormula() : null;
                return new TypeDesc.FixedType(r, scale, fraction, from(t));
            }
            case 'B' -> {
                Formula size = sizeFollows(ctx) ? numericFormula() : null;
                return new TypeDesc.BitType(size, from(t));
            }
            case 'C' -> {
                Formula size = sizeFollows(ctx) ? numericFormula() : null;
                return new TypeDesc.CharacterType(size, from(t));
            }
            default -> {
                Name typeName = null;
                if (at(NAME)) {
                    Token n = advance();
                    typeName = new Name(n.text(), n.span());
                }
                return new TypeDesc.PointerType(typeName, from(t));
            }
        }
    }

    /** {@code , R}, {@code , T} or {@code , Z} (2.1.1.2), or a blank. */
    private char roundOrTruncate() {
        if (at(COMMA) && peek(1).isLetterIn("RTZ")) {
            advance();
            return Character.toUpperCase(advance().text().charAt(0));
        }
        return ' ';
    }

    /** Whether a size, precision or the like follows a type letter. */
    private boolean sizeFollows(TypeContext ctx) {
        Token t = peek();
        if (!startsFormula(t)) {
            return false;
        }
        if (ctx == TypeContext.ORDINARY_TABLE_ITEM && t.isLetterIn("NMD") && !peekIs(1, LPAREN)) {
            return false;
        }
        return true;
    }

    /**
     * @production status-item-description (2.1.1.6)
     * @production status-list (2.1.1.6)
     * @production default-sublist (2.1.1.6)
     * @production specified-sublist (2.1.1.6)
     * @production status-list-index (2.1.1.6)
     * @production status-size (2.1.1.6)
     */
    private TypeDesc statusType() {
        Token first = advance();
        Formula size = null;
        if (!at(LPAREN)) {
            if (at(NAME) && peekIs(1, LPAREN)) {
                // the status list follows the name: it is no parameter list
                Token n = advance();
                size = new Formula.Ref(new Name(n.text(), n.span()), null, null, null, n.span());
            } else {
                size = numericFormula();
            }
        }
        expect(LPAREN, "before the status list (2.1.1.6)");
        List<TypeDesc.StatusSublist> sublists = new ArrayList<>();
        Formula index = null;
        List<Formula.StatusConstant> constants = new ArrayList<>();
        Token sublistStart = peek();
        do {
            Token t = peek();
            if (!(t.isLetter('V') && peekIs(1, LPAREN))) {
                if (!constants.isEmpty() || index != null) {
                    sublists.add(new TypeDesc.StatusSublist(index, constants, from(sublistStart)));
                }
                sublistStart = peek();
                index = numericFormula();
                constants = new ArrayList<>();
            }
            constants.add(statusConstant());
        } while (accept(COMMA));
        sublists.add(new TypeDesc.StatusSublist(index, constants, from(sublistStart)));
        expect(RPAREN, "at the end of the status list (2.1.1.6)");
        return new TypeDesc.StatusType(size, sublists, from(first));
    }

    /**
     * @production status-constant (2.1.1.6)
     * @production status (2.1.1.6)
     */
    private Formula.StatusConstant statusConstant() {
        Token v = peek();
        if (!v.isLetter('V')) {
            throw error(v, "status constant V(...) expected (2.1.1.6), found " + v.display());
        }
        advance();
        expect(LPAREN, "after V (2.1.1.6)");
        Token s = peek();
        if (!(s.is(NAME) || s.is(LETTER) || s.kind().isReserved())) {
            throw error(s, "a status is a name, a letter or a reserved word (2.1.1.6), found " + s.display());
        }
        advance();
        expect(RPAREN, "after the status (2.1.1.6)");
        return new Formula.StatusConstant(s.text().toUpperCase(Locale.ROOT), from(v));
    }

    // ================================================================ subroutines (3)

    private enum SubroutineMode {
        DECLARATION, DEFINITION, EITHER
    }

    /**
     * A subroutine declaration or definition: which one it is shows after the heading. A
     * subroutine-body contains at least one non-null statement (3.1); a subroutine-declaration
     * has a declaration there.
     *
     * @production subroutine-definition (3.0)
     * @production procedure-declaration (3.1)
     * @production procedure-definition (3.1)
     * @production procedure-heading (3.1)
     * @production subroutine-attribute (3.1)
     * @production procedure-body (3.1)
     * @production function-declaration (3.2)
     * @production function-definition (3.2)
     * @production function-heading (3.2)
     * @production function-body (3.2)
     */
    private Decl subroutine(SubroutineMode mode) {
        Token first = peek();
        boolean def = accept(DEF);
        Token proc = expect(PROC, "");
        Name name = declaredName("subroutine name");
        enterScope();
        try {
            String attribute = null;
            if (at(REC) || at(RENT)) {
                attribute = advance().kind().name();
            }
            List<Decl.Parameter> inputs = List.of();
            List<Decl.Parameter> outputs = List.of();
            if (at(LPAREN)) {
                List<List<Decl.Parameter>> params = formalParameterList();
                inputs = params.get(0);
                outputs = params.get(1);
            }
            TypeDesc result = null;
            if (!at(SEMICOLON)) {
                result = itemType(TypeContext.ITEM);
            }
            Decl.Heading heading = new Decl.Heading(name, attribute, inputs, outputs, result, from(proc));
            expect(SEMICOLON, "after the subroutine heading (3.1, 3.2)");
            Decl result2;
            if (at(BEGIN) && !atDeclaration()) {
                Decl.Body body = body("subroutine-body (3.1)");
                result2 = new Decl.SubroutineDefinition(def, heading, body, from(first));
            } else if (at(BEGIN)) {
                Decl.Body body = body("subroutine-body (3.1)");
                if (body.statements().isEmpty()) {
                    if (!body.subroutines().isEmpty() || !body.labels().isEmpty()) {
                        diags.error(body.span(), "a subroutine-body contains at least one statement (3.1)");
                    }
                    result2 = new Decl.SubroutineDeclaration(heading,
                            new Decl.Group(body.declarations(), body.span()), from(first));
                } else {
                    result2 = new Decl.SubroutineDefinition(def, heading, body, from(first));
                }
            } else if (atDeclaration()) {
                Decl params = declaration();
                result2 = new Decl.SubroutineDeclaration(heading, params, from(first));
            } else {
                Decl.Body body = body("subroutine-body (3.1)");
                result2 = new Decl.SubroutineDefinition(def, heading, body, from(first));
            }
            if (result2 instanceof Decl.SubroutineDefinition d) {
                if (mode == SubroutineMode.DECLARATION) {
                    diags.error(d.span(), "a subroutine declaration is expected here, which contains no"
                            + " statements (3.0)");
                }
                if (d.body().statements().stream().allMatch(s -> s instanceof Stmt.Null)) {
                    diags.error(d.body().span(), "a subroutine-body contains at least one non-null statement (3.1)");
                }
            } else {
                if (def) {
                    diags.error(first.span(), "DEF precedes only subroutine definitions (1.2.2)");
                }
                if (mode == SubroutineMode.DEFINITION) {
                    diags.error(result2.span(), "a subroutine definition is expected here; its body contains"
                            + " at least one statement (3.1)");
                }
            }
            return result2;
        } finally {
            exitScope();
        }
    }

    /**
     * @production formal-parameter-list (3.3)
     * @production formal-input-parameter (3.3)
     * @production formal-output-parameter (3.3)
     * @production parameter-binding (3.3)
     */
    private List<List<Decl.Parameter>> formalParameterList() {
        expect(LPAREN, "");
        List<Decl.Parameter> inputs = new ArrayList<>();
        List<Decl.Parameter> outputs = new ArrayList<>();
        if (!at(COLON) && !at(RPAREN)) {
            do {
                inputs.add(formalParameter());
            } while (accept(COMMA));
        }
        if (accept(COLON)) {
            do {
                outputs.add(formalParameter());
            } while (accept(COMMA));
        }
        expect(RPAREN, "at the end of the formal parameter list (3.3)");
        return List.of(inputs, outputs);
    }

    private Decl.Parameter formalParameter() {
        Token first = peek();
        String binding = null;
        if (at(BYVAL) || at(BYREF) || at(BYRES)) {
            binding = advance().kind().name();
        }
        Name n = declaredName("formal parameter name");
        return new Decl.Parameter(binding, n, from(first));
    }

    /**
     * A subroutine-body or program-body.
     *
     * @production subroutine-body (3.1)
     * @production program-body (1.2.3)
     */
    private Decl.Body body(String what) {
        Token first = peek();
        if (!at(BEGIN)) {
            Stmt s = statement(labels());
            return new Decl.Body(false, List.of(), List.of(s), List.of(), List.of(), from(first));
        }
        // BEGIN [declaration...] statement... [subroutine-definition...] [label...] END
        advance();
        List<Decl> decls = new ArrayList<>();
        List<Decl.SubroutineDefinition> subs = new ArrayList<>();
        while (atDeclaration() && subs.isEmpty()) {
            Token before = peek();
            try {
                if (at(PROC)) {
                    // a subroutine-declaration, or a nested definition without statements before it
                    Decl d = subroutine(SubroutineMode.EITHER);
                    if (d instanceof Decl.SubroutineDefinition def) {
                        subs.add(def);
                    } else {
                        decls.add(d);
                    }
                } else {
                    decls.add(declaration());
                }
            } catch (SyntaxError e) {
                recover();
            }
            if (peek() == before) {
                advance();
            }
        }
        List<Stmt> stmts = new ArrayList<>();
        List<Name> labels = List.of();
        while (subs.isEmpty() && !at(END) && !at(EOF) && !at(TERM) && !at(PROC)) {
            Token before = peek();
            try {
                List<Name> ls = labels();
                if (at(END) || at(PROC)) {
                    labels = ls;
                    break;
                }
                stmts.add(statement(ls));
            } catch (SyntaxError e) {
                recover();
            }
            if (peek() == before) {
                advance();
            }
        }
        if (!subs.isEmpty()) {
            diags.error(subs.getFirst().span(), "nested subroutine definitions follow the statements of the"
                    + " body (3.1)");
        }
        while (at(PROC)) {
            if (!labels.isEmpty()) {
                diags.error(labels.getFirst().span(), "labels before END follow the subroutine definitions (3.1)");
            }
            Token before = peek();
            try {
                Decl d = subroutine(SubroutineMode.DEFINITION);
                if (d instanceof Decl.SubroutineDefinition def) {
                    subs.add(def);
                }
            } catch (SyntaxError e) {
                recover();
            }
            if (peek() == before) {
                advance();
            }
            labels = labels();
        }
        expect(END, "at the end of the " + what);
        return new Decl.Body(true, decls, stmts, subs, labels, from(first));
    }

    // ================================================================ statements (4)

    /**
     * Labels: names followed by a colon.
     *
     * @production label (4.0)
     */
    private List<Name> labels() {
        List<Name> labels = new ArrayList<>();
        while (at(NAME) && peekIs(1, COLON)) {
            Token n = advance();
            advance();
            labels.add(new Name(n.text(), n.span()));
        }
        if (at(LETTER) && peekIs(1, COLON)) {
            throw error(peek(), "a statement name has at least two characters (8.2.1)");
        }
        return labels;
    }

    /**
     * @production statement (4.0)
     * @production simple-statement (4.0)
     * @production null-statement (4.0)
     * @production compound-statement (4.0)
     * @production controlled-statement (4.2)
     * @production conditional-statement (4.3)
     * @production return-statement (4.6)
     * @production goto-statement (4.7)
     * @production exit-statement (4.8)
     * @production stop-statement (4.9)
     * @production abort-statement (4.10)
     */
    private Stmt statement(List<Name> labels) {
        Token t = peek();
        return switch (t.kind()) {
            case SEMICOLON -> {
                advance();
                yield new Stmt.Null(labels, List.of(), t.span());
            }
            case BEGIN -> compound(labels);
            case IF -> ifStatement(labels);
            case WHILE, FOR -> loop(labels);
            case CASE -> caseStatement(labels);
            case RETURN -> {
                advance();
                expect(SEMICOLON, "after RETURN (4.6)");
                yield new Stmt.Return(labels, from(t));
            }
            case GOTO -> {
                advance();
                Name target = name("statement name after GOTO (4.7)");
                expect(SEMICOLON, "after the GOTO statement (4.7)");
                yield new Stmt.Goto(labels, target, from(t));
            }
            case EXIT -> {
                advance();
                expect(SEMICOLON, "after EXIT (4.8)");
                yield new Stmt.Exit(labels, from(t));
            }
            case STOP -> {
                advance();
                Formula code = at(SEMICOLON) ? null : numericFormula();
                expect(SEMICOLON, "after the STOP statement (4.9)");
                yield new Stmt.Stop(labels, code, from(t));
            }
            case ABORT -> {
                advance();
                expect(SEMICOLON, "after ABORT (4.10)");
                yield new Stmt.Abort(labels, from(t));
            }
            case NAME, AT, BIT, BYTE, REP -> assignmentOrCall(labels);
            default -> {
                if (DECLARATION_WORDS.contains(t.kind())) {
                    throw error(t, "statement expected, found " + t.display()
                            + "; declarations precede the statements (3.1, 1.2.3)");
                }
                throw error(t, "statement expected, found " + t.display());
            }
        };
    }

    private Stmt compound(List<Name> labels) {
        Token first = advance();
        List<Stmt> stmts = new ArrayList<>();
        List<Name> endLabels = List.of();
        while (!at(END) && !at(EOF) && !at(TERM)) {
            Token before = peek();
            try {
                List<Name> ls = labels();
                if (at(END)) {
                    endLabels = ls;
                    break;
                }
                stmts.add(statement(ls));
            } catch (SyntaxError e) {
                recover();
            }
            if (peek() == before) {
                advance();
            }
        }
        expect(END, "at the end of the compound statement (4.0)");
        if (stmts.isEmpty()) {
            return new Stmt.Null(labels, endLabels, from(first));
        }
        return new Stmt.Compound(labels, stmts, endLabels, from(first));
    }

    /**
     * @production assignment-statement (4.1)
     * @production variable-list (4.1)
     * @production procedure-call-statement (4.5)
     * @production user-defined-procedure-call (4.5)
     * @production machine-specific-procedure-call (4.5)
     * @production actual-parameter-list (4.5)
     * @production actual-input-parameter (4.5)
     * @production actual-output-parameter (4.5)
     * @production abort-phrase (4.5)
     */
    private Stmt assignmentOrCall(List<Name> labels) {
        Token first = peek();
        Formula target = variable();
        if (at(COMMA) || at(EQ)) {
            List<Formula> targets = new ArrayList<>();
            targets.add(target);
            while (accept(COMMA)) {
                targets.add(variable());
            }
            expect(EQ, "in the assignment statement (4.1)");
            Formula value = formula();
            expect(SEMICOLON, "at the end of the assignment statement (4.1)");
            return new Stmt.Assignment(labels, targets, value, from(first));
        }
        if (target instanceof Formula.Ref r && r.dereference() == null) {
            Name abort = null;
            if (accept(ABORT)) {
                abort = name("statement name after ABORT (4.5)");
            }
            expect(SEMICOLON, "at the end of the procedure call (4.5)");
            return new Stmt.Call(labels, r.name(), r.inputs(), r.outputs(), abort, from(first));
        }
        throw error(peek(), "'=' expected in the assignment statement (4.1), found " + peek().display());
    }

    /**
     * A target of an assignment.
     *
     * @production variable (6.1)
     */
    private Formula variable() {
        Token t = peek();
        return switch (t.kind()) {
            case NAME -> ref();
            case AT -> dereference();
            case BIT, BYTE -> intrinsic();
            case REP -> repConversion();
            default -> throw error(t, "variable expected (6.1), found " + t.display());
        };
    }

    /**
     * @production if-statement (4.3)
     * @production else-clause (4.3)
     */
    private Stmt ifStatement(List<Name> labels) {
        Token first = advance();
        Formula cond = formula();
        expect(SEMICOLON, "after the condition of the IF statement (4.3)");
        Stmt then = statement(labels());
        Stmt otherwise = null;
        if (accept(ELSE)) {
            otherwise = statement(labels());
        }
        return new Stmt.If(labels, cond, then, otherwise, from(first));
    }

    /**
     * @production loop-statement (4.2)
     * @production loop-type (4.2)
     * @production while-clause (4.2)
     * @production for-clause (4.2)
     * @production control-item (4.2)
     * @production control-variable (4.2)
     * @production control-letter (4.2)
     * @production control-clause (4.2)
     * @production initial-value (4.2)
     * @production continuation (4.2)
     * @production by-or-then-phrase (4.2)
     * @production by-phrase (4.2)
     * @production by-formula (4.2)
     * @production then-phrase (4.2)
     * @production while-phrase (4.2)
     */
    private Stmt loop(List<Name> labels) {
        Token first = advance();
        if (first.is(WHILE)) {
            Formula cond = formula();
            expect(SEMICOLON, "after the condition of the WHILE clause (4.2)");
            Stmt body = statement(labels());
            return new Stmt.While(labels, cond, body, from(first));
        }
        Token c = peek();
        if (!c.is(NAME) && !c.is(LETTER)) {
            throw error(c, "control item expected after FOR: a name or a letter (4.2), found " + c.display());
        }
        advance();
        Name control = new Name(c.text(), c.span());
        expect(COLON, "after the control item (4.2)");
        Formula initial = formula();
        Formula by = null;
        Formula then = null;
        Formula whilePhrase = null;
        boolean byOrThen = false;
        boolean seenWhile = false;
        while (at(BY) || at(THEN) || at(WHILE)) {
            Token p = advance();
            if (p.is(WHILE)) {
                if (seenWhile) {
                    throw error(p, "a control clause has at most one WHILE phrase (4.2)");
                }
                seenWhile = true;
                whilePhrase = formula();
            } else {
                if (byOrThen) {
                    throw error(p, "a control clause has at most one BY or THEN phrase (4.2)");
                }
                byOrThen = true;
                if (p.is(BY)) {
                    by = formula();
                } else {
                    then = formula();
                }
            }
        }
        expect(SEMICOLON, "at the end of the FOR clause (4.2)");
        Stmt body = statement(labels());
        return new Stmt.For(labels, control, initial, by, then, whilePhrase, body, from(first));
    }

    /**
     * @production case-statement (4.4)
     * @production case-selector-formula (4.4)
     * @production case-body (4.4)
     * @production case-alternative (4.4)
     * @production default-option (4.4)
     * @production case-index-group (4.4)
     * @production case-index (4.4)
     */
    private Stmt caseStatement(List<Name> labels) {
        Token first = advance();
        Formula selector = formula();
        expect(SEMICOLON, "after the case selector (4.4)");
        expect(BEGIN, "before the case body (4.4)");
        List<Stmt.Alternative> alternatives = new ArrayList<>();
        while (at(LPAREN)) {
            Token start = advance();
            List<Stmt.CaseIndex> indexes = new ArrayList<>();
            if (accept(DEFAULT)) {
                expect(RPAREN, "after DEFAULT (4.4)");
            } else {
                do {
                    Token f = peek();
                    Formula lower = formula();
                    Formula upper = accept(COLON) ? formula() : null;
                    indexes.add(new Stmt.CaseIndex(lower, upper, from(f)));
                } while (accept(COMMA));
                expect(RPAREN, "after the case indexes (4.4)");
            }
            caseColons.add(expect(COLON, "after the case index group (4.4)"));
            Stmt body = statement(labels());
            boolean fallthru = accept(FALLTHRU);
            alternatives.add(new Stmt.Alternative(indexes, body, fallthru, from(start)));
        }
        if (alternatives.isEmpty()) {
            throw error(peek(), "a case body has at least one case alternative (4.4), found " + peek().display());
        }
        List<Name> endLabels = labels();
        expect(END, "at the end of the case statement (4.4)");
        return new Stmt.Case(labels, selector, alternatives, endLabels, from(first));
    }

    // ================================================================ formulas (5)

    /** Whether {@code t} can begin a formula. */
    private boolean startsFormula(Token t) {
        return switch (t.kind()) {
            case INTEGER_LITERAL, REAL_LITERAL, BIT_LITERAL, CHARACTER_LITERAL, TRUE, FALSE, NULL, NAME, LETTER,
                    LPAREN, PLUS, MINUS, AT, NOT, REP -> true;
            default -> INTRINSICS.contains(t.kind());
        };
    }

    /**
     * A formula of any type.
     *
     * @production formula (5.0)
     * @production compile-time-formula (5.0)
     * @production bit-formula (5.2)
     * @production logical-continuation (5.2)
     * @production and-continuation (5.2)
     * @production or-continuation (5.2)
     * @production xor-continuation (5.2)
     * @production eqv-continuation (5.2)
     * @production compile-time-bit-formula (5.2)
     * @production boolean-formula (5.2.2)
     * @production character-formula (5.3)
     * @production compile-time-character-formula (5.3)
     * @production status-formula (5.4)
     * @production compile-time-status-formula (5.4)
     * @production pointer-formula (5.5)
     * @production compile-time-pointer-formula (5.5)
     * @production table-formula (5.6)
     */
    public Formula formula() {
        Token first = peek();
        if (accept(NOT)) {
            Formula operand = logicalOperand();
            if (LOGICAL.contains(peek().kind())) {
                throw error(peek(), "NOT applies to one logical operand; parentheses are needed before "
                        + peek().kind().name() + " (5.2)");
            }
            return new Formula.Unary(NOT, operand, from(first));
        }
        Formula left = logicalOperand();
        if (LOGICAL.contains(peek().kind())) {
            TokenKind op = peek().kind();
            while (at(op)) {
                advance();
                Formula right = logicalOperand();
                left = new Formula.Binary(op, left, right, from(first));
            }
            if (LOGICAL.contains(peek().kind())) {
                throw error(peek(), op.name() + " and " + peek().kind().name()
                        + " cannot be combined without parentheses (5.2)");
            }
        }
        return left;
    }

    /**
     * @production logical-operand (5.2)
     * @production relational-expression (5.2.1)
     */
    private Formula logicalOperand() {
        Token first = peek();
        Formula left = numericFormula();
        if (RELATIONAL.contains(peek().kind())) {
            TokenKind op = advance().kind();
            Formula right = numericFormula();
            left = new Formula.Binary(op, left, right, from(first));
            if (RELATIONAL.contains(peek().kind())) {
                throw error(peek(), "relational expressions cannot be chained; use AND (5.2.1)");
            }
        }
        return left;
    }

    /**
     * A numeric formula; a sign may only stand at its beginning (5.1).
     *
     * @production numeric-formula (5.1)
     * @production compile-time-numeric-formula (5.1)
     * @production integer-formula (5.1.1)
     * @production compile-time-integer-formula (5.1.1)
     * @production floating-formula (5.1.2)
     * @production compile-time-floating-formula (5.1.2)
     * @production fixed-formula (5.1.3)
     * @production compile-time-fixed-formula (5.1.3)
     * @production sign (8.3.1)
     */
    private Formula numericFormula() {
        Token first = peek();
        Formula left;
        if (at(PLUS) || at(MINUS)) {
            TokenKind sign = advance().kind();
            left = new Formula.Unary(sign, term(), from(first));
        } else {
            left = term();
        }
        while (at(PLUS) || at(MINUS)) {
            TokenKind op = advance().kind();
            Formula right = term();
            left = new Formula.Binary(op, left, right, from(first));
        }
        return left;
    }

    /**
     * @production integer-term (5.1.1)
     * @production floating-term (5.1.2)
     * @production fixed-term (5.1.3)
     */
    private Formula term() {
        Token first = peek();
        Formula left = factor();
        while ((at(STAR) && !closesConversion()) || at(SLASH) || at(MOD)) {
            TokenKind op = advance().kind();
            Formula right = factor();
            left = new Formula.Binary(op, left, right, from(first));
        }
        return left;
    }

    /** Whether the next symbols are {@code *)}. */
    private boolean closesConversion() {
        return at(STAR) && peekIs(1, RPAREN) && !peek(1).spaceBefore();
    }

    /** Whether the next symbols are {@code (*}. */
    private boolean conversionBracketAhead() {
        return at(LPAREN) && peekIs(1, STAR) && !peek(1).spaceBefore();
    }

    /**
     * @production integer-factor (5.1.1)
     * @production floating-factor (5.1.2)
     * @production fixed-factor (5.1.3)
     */
    private Formula factor() {
        Token first = peek();
        Formula left = primary();
        while (at(POWER)) {
            advance();
            Formula right = primary();
            left = new Formula.Binary(POWER, left, right, from(first));
        }
        return left;
    }

    /**
     * @production integer-primary (5.1.1)
     * @production integer-variable (5.1.1)
     * @production named-integer-constant (5.1.1)
     * @production integer-function-call (5.1.1)
     * @production floating-primary (5.1.2)
     * @production floating-variable (5.1.2)
     * @production named-floating-constant (5.1.2)
     * @production floating-function-call (5.1.2)
     * @production fixed-variable (5.1.3)
     * @production named-fixed-constant (5.1.3)
     * @production fixed-function-call (5.1.3)
     * @production bit-primary (5.2)
     * @production bit-variable (5.2)
     * @production named-bit-constant (5.2)
     * @production bit-function-call (5.2)
     * @production character-variable (5.3)
     * @production named-character-constant (5.3)
     * @production character-function-call (5.3)
     * @production status-variable (5.4)
     * @production named-status-constant (5.4)
     * @production status-function-call (5.4)
     * @production pointer-variable (5.5)
     * @production named-pointer-constant (5.5)
     * @production pointer-function-call (5.5)
     * @production table-variable (5.6)
     * @production named-table-constant (5.6)
     */
    private Formula primary() {
        Token t = peek();
        switch (t.kind()) {
            case INTEGER_LITERAL -> {
                advance();
                return new Formula.IntegerLiteral(t.text(), t.span());
            }
            case REAL_LITERAL -> {
                advance();
                return new Formula.RealLiteral(t.text(), t.span());
            }
            case BIT_LITERAL -> {
                advance();
                String s = t.text();
                int q = s.indexOf('\'');
                int size = q == 2 ? s.charAt(0) - '0' : 0;
                return new Formula.BitLiteral(size, s.substring(q + 1, s.length() - 1), t.span());
            }
            case CHARACTER_LITERAL -> {
                advance();
                return new Formula.CharacterLiteral(t.text(), t.span());
            }
            case TRUE, FALSE -> {
                advance();
                return new Formula.BooleanLiteral(t.is(TRUE), t.span());
            }
            case NULL -> {
                advance();
                return new Formula.NullLiteral(t.span());
            }
            case LPAREN -> {
                if (conversionBracketAhead()) {
                    return typeConversion();
                }
                advance();
                if (at(STAR)) {
                    throw error(peek(), "'(*' is written without a blank (8.5)");
                }
                Formula inner = formula();
                expect(RPAREN, "to close the parenthesized formula");
                return new Formula.Parenthesized(inner, from(t));
            }
            case AT -> {
                return dereference();
            }
            case NAME -> {
                return ref();
            }
            case LETTER -> {
                return letterPrimary();
            }
            case REP -> {
                return repConversion();
            }
            case PLUS, MINUS -> throw error(t, "a sign may only begin a formula or a parenthesized formula (5.1)");
            case NOT -> throw error(t, "NOT may only begin a formula or a parenthesized formula (5.2)");
            default -> {
                if (INTRINSICS.contains(t.kind())) {
                    return intrinsic();
                }
                if (t.kind().isFutureReserved()) {
                    throw error(t, t.kind().name() + " is reserved for future extensions and has no meaning in"
                            + " J73 (8.2.2)");
                }
                throw error(t, "formula expected, found " + t.display());
            }
        }
    }

    /**
     * A single letter in a formula: a status constant {@code V(...)}, a conversion
     * {@code S(...)}, {@code U(...)}, {@code F(...)}, {@code B(...)}, {@code C(...)},
     * {@code P(...)}, or a control letter.
     *
     * @production bit-conversion (7.0)
     * @production bit-type-conversion (7.0)
     * @production integer-conversion (7.0)
     * @production floating-conversion (7.0)
     * @production character-conversion (7.0)
     * @production pointer-conversion (7.0)
     */
    private Formula letterPrimary() {
        Token t = peek();
        if (t.isLetter('V') && peekIs(1, LPAREN)) {
            return statusConstant();
        }
        if (t.isLetterIn("SUFBCP") && peekIs(1, LPAREN)) {
            advance();
            char letter = Character.toUpperCase(t.text().charAt(0));
            expect(LPAREN, "");
            Formula arg = formula();
            expect(RPAREN, "after the converted formula (7.0)");
            return new Formula.Conversion(null, letter, arg, from(t));
        }
        advance();
        return new Formula.Letter(Character.toUpperCase(t.text().charAt(0)), t.span());
    }

    /**
     * {@code (* type-description *) ( formula )}.
     *
     * @production fixed-conversion (7.0)
     * @production status-conversion (7.0)
     * @production table-conversion (7.0)
     */
    private Formula typeConversion() {
        Token first = advance();
        advance(); // *
        TypeDesc type = itemType(TypeContext.ITEM);
        if (!closesConversion()) {
            throw error(peek(), "'*)' expected after the type of the conversion (7.0), found " + peek().display());
        }
        advance();
        advance();
        expect(LPAREN, "before the converted formula (7.0)");
        Formula arg = formula();
        expect(RPAREN, "after the converted formula (7.0)");
        return new Formula.Conversion(type, ' ', arg, from(first));
    }

    /**
     * @production rep-conversion (7.0)
     * @production rep-function-variable (6.1)
     */
    private Formula repConversion() {
        Token first = advance();
        expect(LPAREN, "after REP (7.0)");
        Formula arg = formula();
        expect(RPAREN, "after the argument of REP (7.0)");
        return new Formula.Conversion(null, 'R', arg, from(first));
    }

    /**
     * A name with optional list and dereference.
     *
     * @production named-variable (6.1)
     * @production item (6.1)
     * @production table (6.1)
     * @production table-item (6.1)
     * @production table-entry (6.1)
     * @production block-item (6.1)
     * @production block-table (6.1)
     * @production block-table-item (6.1)
     * @production block-table-entry (6.1)
     * @production block-dereference (6.1)
     * @production item-dereference (6.1)
     * @production table-dereference (6.1)
     * @production subscript (6.1)
     * @production index (6.1)
     * @production block-reference (6.1)
     * @production named-constant (6.2)
     * @production constant-table-item-name (6.2)
     * @production function-call (6.3)
     * @production user-defined-function-call (6.3)
     * @production machine-specific-function-call (6.3)
     * @production integer-machine-parameter (1.4)
     * @production floating-machine-parameter (1.4)
     * @production fixed-machine-parameter (1.4)
     */
    private Formula ref() {
        Token first = peek();
        Name n = name("name");
        List<Formula> inputs = null;
        List<Formula> outputs = null;
        if (at(LPAREN) && !conversionBracketAhead()) {
            advance();
            inputs = new ArrayList<>();
            if (!at(COLON) && !at(RPAREN)) {
                do {
                    inputs.add(argument());
                } while (accept(COMMA));
            }
            if (accept(COLON)) {
                outputs = new ArrayList<>();
                do {
                    Formula out = argument();
                    if (!isVariable(out)) {
                        diags.error(out.span(), "an actual output parameter is a variable or a block reference"
                                + " (4.5)");
                    }
                    outputs.add(out);
                } while (accept(COMMA));
            }
            expect(RPAREN, "at the end of the parenthesized list after " + n.text());
        }
        Formula deref = null;
        if (at(AT)) {
            deref = pointerAfterAt();
        }
        return new Formula.Ref(n, inputs, outputs, deref, from(first));
    }

    /**
     * Whether a formula has the form of a {@code <variable>} or {@code <block-reference>} (6.1):
     * a name with optional subscript and dereference, a dereference, or a BIT, BYTE or REP
     * function variable.
     */
    private static boolean isVariable(Formula f) {
        return switch (f) {
            case Formula.Ref r -> true;
            case Formula.Dereference d -> true;
            case Formula.Intrinsic i -> i.function() == BIT || i.function() == BYTE;
            case Formula.Conversion c -> c.letter() == 'R';
            default -> false;
        };
    }

    /** An actual parameter or index: a formula, or a block reference {@code @ ptr}. */
    private Formula argument() {
        return formula();
    }

    /**
     * {@code @ name} or {@code @ ( formula )}.
     *
     * @production dereference (6.1)
     * @production pointer-item-name (6.1)
     */
    private Formula pointerAfterAt() {
        Token at = expect(AT, "");
        if (at(LPAREN)) {
            advance();
            Formula p = formula();
            expect(RPAREN, "after the pointer formula of the dereference (6.1)");
            return new Formula.Parenthesized(p, from(at));
        }
        Name n = name("pointer item name or '(' after '@' (6.1)");
        return new Formula.Ref(n, null, null, null, n.span());
    }

    private Formula dereference() {
        Token first = peek();
        Formula p = pointerAfterAt();
        List<Formula> subscript = null;
        if (at(LPAREN) && !conversionBracketAhead()) {
            advance();
            subscript = new ArrayList<>();
            do {
                subscript.add(formula());
            } while (accept(COMMA));
            expect(RPAREN, "after the subscript (6.1)");
        }
        return new Formula.Dereference(p, subscript, from(first));
    }

    /**
     * @production intrinsic-function-call (6.3)
     * @production loc-function (6.3.1)
     * @production loc-argument (6.3.1)
     * @production next-function (6.3.2)
     * @production next-argument (6.3.2)
     * @production increment-amount (6.3.2)
     * @production bit-function (6.3.3)
     * @production fbit (6.3.3)
     * @production nbit (6.3.3)
     * @production bit-function-variable (6.1)
     * @production byte-function (6.3.4)
     * @production fbyte (6.3.4)
     * @production nbyte (6.3.4)
     * @production byte-function-variable (6.1)
     * @production shift-function (6.3.5)
     * @production shift-direction (6.3.5)
     * @production shift-count (6.3.5)
     * @production abs-function (6.3.6)
     * @production sign-function (6.3.7)
     * @production size-function (6.3.8)
     * @production size-type (6.3.8)
     * @production size-argument (6.3.8)
     * @production bounds-function (6.3.9)
     * @production which-bound (6.3.9)
     * @production bounds-argument (6.3.9)
     * @production dimension-number (6.3.9)
     * @production nwdsen-function (6.3.10)
     * @production nwdsen-argument (6.3.10)
     * @production status-inverse-function (6.3.11)
     * @production status-inverse-argument (6.3.11)
     * @production nent-function (6.3.12)
     * @production nent-argument (6.3.12)
     */
    private Formula intrinsic() {
        Token f = advance();
        int arity = switch (f.kind()) {
            case NEXT, SHIFTL, SHIFTR, LBOUND, UBOUND -> 2;
            case BIT, BYTE -> 3;
            default -> 1;
        };
        expect(LPAREN, "after " + f.kind().name() + " (6.3)");
        List<Formula> args = new ArrayList<>();
        do {
            args.add(f.is(LOC) && at(AT) ? dereference() : formula());
        } while (accept(COMMA));
        expect(RPAREN, "after the arguments of " + f.kind().name() + " (6.3)");
        if (args.size() != arity) {
            diags.error(from(f), f.kind().name() + " takes " + arity + " argument" + (arity == 1 ? "" : "s")
                    + ", not " + args.size() + " (6.3)");
        }
        return new Formula.Intrinsic(f.kind(), args, from(f));
    }

    // ================================================================ directives (9)

    /**
     * Reads a directive after its {@code !}: the symbols up to the semicolon are parsed by a
     * separate parser.
     *
     * @production directive (9.0)
     */
    private void directive(Token bang) {
        Token word = source.next(false);
        List<Token> body = new ArrayList<>();
        Token t;
        while (true) {
            t = source.next(true);
            if (t.is(SEMICOLON) || t.is(EOF)) {
                break;
            }
            body.add(t);
        }
        Span span = bang.span().to(t.span());
        if (t.is(EOF)) {
            diags.error(bang.span(), "directive is not terminated by ';' (9.0)");
        }
        String w = word.text().toUpperCase(Locale.ROOT);
        if (!(word.is(NAME) || word.kind().isReserved())) {
            diags.error(word.span(), "directive word expected after '!' (9.0), found " + word.display());
            return;
        }
        Parser sub = new Parser(new ListTokenSource(body, t), diags, null, null);
        Directive d = sub.directiveBody(w, word, span, lastFetched);
        if (d != null) {
            directives.add(d);
            if (d.word().equals("COMPOOL") && compoolHandler != null) {
                compoolHandler.accept(d);
            }
        }
    }

    /**
     * @production compool-directive (9.1)
     * @production compool-directive-list (9.1)
     * @production compool-declared-name (9.1)
     * @production compool-file-name (9.1)
     * @production linkage-directive (9.3)
     * @production trace-directive (9.4)
     * @production trace-control (9.4)
     * @production interference-directive (9.5)
     * @production interference-control (9.5)
     * @production reducible-directive (9.6)
     * @production nolist-directive (9.7.1)
     * @production list-directive (9.7.1)
     * @production eject-directive (9.7.1)
     * @production listinv-directive (9.7.2)
     * @production listexp-directive (9.7.2)
     * @production listboth-directive (9.7.2)
     * @production base-directive (9.8)
     * @production isbase-directive (9.8)
     * @production drop-directive (9.8)
     * @production leftright-directive (9.9)
     * @production rearrange-directive (9.9)
     * @production initialize-directive (9.10)
     * @production order-directive (9.11)
     */
    private Directive directiveBody(String w, Token word, Span span, Token after) {
        try {
            Directive d = switch (w) {
                case "COMPOOL" -> {
                    String file = null;
                    List<Name> names = new ArrayList<>();
                    List<Boolean> paren = new ArrayList<>();
                    boolean all = false;
                    if (at(LPAREN) && (peekIs(1, CHARACTER_LITERAL) || peekIs(1, RPAREN))) {
                        advance();
                        if (at(CHARACTER_LITERAL)) {
                            file = advance().text();
                        }
                        expect(RPAREN, "after the compool file name (9.1)");
                        all = true;
                    } else if (!at(EOF)) {
                        if (at(CHARACTER_LITERAL)) {
                            file = advance().text();
                        }
                        do {
                            if (accept(LPAREN)) {
                                names.add(name("compool-declared name (9.1)"));
                                paren.add(true);
                                expect(RPAREN, "after the parenthesized compool-declared name (9.1)");
                            } else {
                                names.add(name("compool-declared name (9.1)"));
                                paren.add(false);
                            }
                        } while (accept(COMMA));
                    } else {
                        all = true;
                    }
                    yield new Directive(w, file, names, paren, all, ' ', null, null, List.of(), after, span);
                }
                case "LINKAGE" -> {
                    List<Token> symbols = new ArrayList<>();
                    while (!at(EOF)) {
                        symbols.add(advance());
                    }
                    if (symbols.isEmpty()) {
                        throw error(peek(), "!LINKAGE has at least one symbol (9.3)");
                    }
                    yield new Directive(w, null, List.of(), List.of(), false, ' ', null, null, symbols, after, span);
                }
                case "TRACE" -> {
                    Formula control = null;
                    if (accept(LPAREN)) {
                        control = formula();
                        expect(RPAREN, "after the trace control (9.4)");
                    }
                    List<Name> names = new ArrayList<>();
                    do {
                        names.add(name("name to trace (9.4)"));
                    } while (accept(COMMA));
                    yield new Directive(w, null, names, List.of(), false, ' ', control, null, List.of(), after, span);
                }
                case "INTERFERENCE" -> {
                    List<Name> names = new ArrayList<>();
                    names.add(name("data name (9.5)"));
                    expect(COLON, "in the interference control (9.5)");
                    do {
                        names.add(name("data name (9.5)"));
                    } while (accept(COMMA));
                    yield new Directive(w, null, names, List.of(), false, ' ', null, null, List.of(), after, span);
                }
                case "BASE", "ISBASE" -> {
                    Name n = name("data name (9.8)");
                    Token num = expect(INTEGER_LITERAL, "after the data name (9.8)");
                    yield new Directive(w, null, List.of(n), List.of(), false, ' ', null, num.text(), List.of(),
                            after, span);
                }
                case "DROP" -> {
                    Token num = expect(INTEGER_LITERAL, "after !DROP (9.8)");
                    yield new Directive(w, null, List.of(), List.of(), false, ' ', null, num.text(), List.of(),
                            after, span);
                }
                case "REDUCIBLE", "NOLIST", "LIST", "EJECT", "LISTINV", "LISTEXP", "LISTBOTH", "LEFTRIGHT",
                        "REARRANGE", "INITIALIZE", "ORDER" ->
                    new Directive(w, null, List.of(), List.of(), false, ' ', null, null, List.of(), after, span);
                default -> throw error(word, "unknown directive !" + w + " (9.0)");
            };
            if (!at(EOF)) {
                throw error(peek(), "';' expected at the end of !" + w + " (9), found " + peek().display());
            }
            return d;
        } catch (SyntaxError e) {
            return null;
        }
    }

    /**
     * Directives may appear immediately after BEGIN, END, START, DEF, REF, ELSE, FALLTHRU and
     * semicolons, and after the colon of a case index group or default option (9.0). A
     * compool-directive must follow START or another compool-directive (9.1).
     */
    private void checkDirectivePlacement(StartSymbol start) {
        for (int i = 0; i < directives.size(); i++) {
            Directive d = directives.get(i);
            Token after = d.after();
            boolean ok;
            if (after == null) {
                ok = start != StartSymbol.MODULE;
            } else {
                ok = DIRECTIVE_PREDECESSORS.contains(after.kind())
                        || (after.is(COLON) && caseColons.contains(after));
            }
            if (!ok) {
                diags.error(d.span(), "a directive may appear only after BEGIN, END, START, DEF, REF, ELSE,"
                        + " FALLTHRU or ';', or after the colon of a case index group (9.0)"
                        + (after == null ? "" : "; this one follows " + after.display()));
            }
            if (d.word().equals("COMPOOL") && after != null) {
                boolean compoolOk = after.is(START);
                for (int j = i - 1; compoolOk && j >= 0 && directives.get(j).after() == after; j--) {
                    compoolOk = directives.get(j).word().equals("COMPOOL");
                }
                if (!compoolOk) {
                    diags.error(d.span(), "a compool-directive must follow START or another compool-directive (9.1)");
                }
            }
        }
    }
}
