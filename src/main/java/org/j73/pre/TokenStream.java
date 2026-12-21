package org.j73.pre;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.j73.diag.Diagnostics;
import org.j73.lex.Lexer;
import org.j73.lex.Names;
import org.j73.lex.Token;
import org.j73.lex.TokenKind;
import org.j73.source.Origin;
import org.j73.source.SourceText;
import org.j73.source.Span;

/**
 * The symbols of a source unit after define-calls (1589C 2.4.1) and the text directives
 * {@code !COPY}, {@code !SKIP}, {@code !BEGIN} and {@code !END} (9.2) have been carried out.
 *
 * <p>The text is read through a stack of frames: the source unit at the bottom, then the
 * expansions of define-calls and the contents of copied files. A define-declaration is recorded
 * as soon as its symbols are read, so that it applies to the text that follows it; its symbols
 * are still passed on to the parser. The parser tells the {@link DefineScope} where scopes begin
 * and end and which names it declares.
 *
 * <p>A text directive is replaced by one {@link TokenKind#TEXT_DIRECTIVE} symbol, so that the
 * parser can check where it stands (9.0). The other directives are passed on as a {@link
 * TokenKind#BANG} followed by their symbols; their directive word is never expanded.
 */
public final class TokenStream implements TokenSource {

    private static final Set<String> TEXT_DIRECTIVES = Set.of("COPY", "SKIP", "BEGIN", "END");

    /** A text being read: the source unit, an expansion, or a copied file. */
    private static final class Frame {
        final Lexer lexer;
        final Definition definition;

        Frame(Lexer lexer, Definition definition) {
            this.lexer = lexer;
            this.definition = definition;
        }
    }

    private record FrameState(Frame frame, int offset) {}

    private record State(List<FrameState> frames, List<Token> pending, int diagnostics, boolean crossed,
            List<Token> openBegins, Set<Character> skipLetters, boolean skipAll) {}

    private final Diagnostics diags;
    private final DefineScope defines;
    private final SourceResolver resolver;
    private final Deque<Frame> frames = new ArrayDeque<>();
    private final Deque<Token> pending = new ArrayDeque<>();
    private boolean crossed;
    private final Deque<Token> openBegins = new ArrayDeque<>();
    private final Set<Character> skipLetters = new HashSet<>();
    private boolean skipAll;

    public TokenStream(SourceText unit, Diagnostics diags, DefineScope defines, SourceResolver resolver) {
        this.diags = diags;
        this.defines = defines;
        this.resolver = resolver;
        frames.push(new Frame(new Lexer(unit, diags), null));
    }

    public DefineScope defines() {
        return defines;
    }

    @Override
    public Object snapshot() {
        List<FrameState> fs = new ArrayList<>();
        for (Frame f : frames) {
            fs.add(new FrameState(f, f.lexer.offset()));
        }
        return new State(fs, List.copyOf(pending), diags.mark(), crossed, List.copyOf(openBegins),
                Set.copyOf(skipLetters), skipAll);
    }

    @Override
    public void rewind(Object snapshot) {
        State s = (State) snapshot;
        frames.clear();
        for (FrameState f : s.frames()) {
            f.frame().lexer.reset(f.offset());
            frames.addLast(f.frame());
        }
        pending.clear();
        pending.addAll(s.pending());
        diags.truncate(s.diagnostics());
        crossed = s.crossed();
        openBegins.clear();
        openBegins.addAll(s.openBegins());
        skipLetters.clear();
        skipLetters.addAll(s.skipLetters());
        skipAll = s.skipAll();
    }

    /** The next symbol, read from the frames, without define and directive processing. */
    private Token raw() {
        while (true) {
            Frame f = frames.peek();
            Token t = f.lexer.next();
            if (t.kind() != TokenKind.EOF || frames.size() == 1) {
                if (crossed) {
                    crossed = false;
                    t = new Token(t.kind(), t.text(), t.span(), true);
                }
                return t;
            }
            frames.pop();
            crossed = true;
        }
    }

    @Override
    public Token next(boolean expand) {
        if (!pending.isEmpty()) {
            return pending.poll();
        }
        while (true) {
            Token t = raw();
            switch (t.kind()) {
                case EOF -> {
                    for (Token b : openBegins) {
                        diags.error(b.span(), "!BEGIN without a matching !END in the module (9.2.2)");
                    }
                    openBegins.clear();
                    return t;
                }
                case DEFINE -> {
                    defineDeclaration(t);
                    return pending.poll();
                }
                case BANG -> {
                    Token directive = directive(t);
                    if (directive != null) {
                        return directive;
                    }
                }
                case NAME -> {
                    if (expand && expand(t)) {
                        continue;
                    }
                    return t;
                }
                default -> {
                    return t;
                }
            }
        }
    }

    // ---------------------------------------------------------------- define-declarations (2.4)

    /**
     * Reads a define-declaration after its DEFINE, records it, and queues its symbols: DEFINE,
     * the define-name, the formal parameter list, the define-string, and the semicolon.
     */
    private void defineDeclaration(Token define) {
        pending.add(define);
        Token name = raw();
        pending.add(name);
        if (name.kind() != TokenKind.NAME) {
            if (name.kind() == TokenKind.LETTER) {
                diags.error(name.span(), "a define-name has at least two characters (2.4, 8.2.1)");
            } else {
                diags.error(name.span(), "define-name expected after DEFINE (2.4), found " + name.display());
                return;
            }
        }
        List<Character> params = new ArrayList<>();
        boolean hasList = false;
        Lexer lx = currentLexer();
        if (lx.nextCharIs('(')) {
            hasList = true;
            pending.add(lx.next());
            while (true) {
                Token p = lx.next();
                pending.add(p);
                if (p.kind() != TokenKind.LETTER) {
                    diags.error(p.span(), "a formal define parameter is a single letter (2.4), found "
                            + p.display());
                    return;
                }
                char c = Character.toUpperCase(p.text().charAt(0));
                if (params.contains(c)) {
                    diags.error(p.span(), "the letter " + c
                            + " appears twice in the formal define parameter list (2.4)");
                }
                params.add(c);
                Token sep = lx.next();
                pending.add(sep);
                if (sep.kind() == TokenKind.RPAREN) {
                    break;
                }
                if (sep.kind() != TokenKind.COMMA) {
                    diags.error(sep.span(), "',' or ')' expected in the formal define parameter list (2.4)");
                    return;
                }
            }
        }
        lx = currentLexer();
        Token body = lx.defineString();
        if (body == null) {
            Token found = lx.next();
            diags.error(found.span(), "define-string expected (2.4), found " + found.display());
            pending.add(found);
            return;
        }
        pending.add(body);
        Token semi = raw();
        pending.add(semi);
        Span span = define.span().to(semi.span());
        Definition d = new Definition(name.text(), params, hasList, body.text(), span);
        defines.define(d);
    }

    // ---------------------------------------------------------------- define-calls (2.4.1)

    /**
     * Replaces a define-call by its expansion; returns false if {@code name} is no define-name.
     *
     * @production define-call (2.4.1)
     */
    private boolean expand(Token name) {
        Definition d = defines.lookup(name.text());
        if (d == null) {
            return false;
        }
        for (Frame f : frames) {
            if (f.definition == d) {
                diags.error(name.span(), "circular define-declarations: " + d.name()
                        + " is called within its own expansion (2.4)");
                return false;
            }
        }
        List<String> actuals = List.of();
        Span site = name.span();
        if (d.hasParameterList()) {
            List<String> a = actualParameters();
            if (a == null) {
                diags.error(name.span(), "the define-call " + d.name()
                        + " needs an actual define parameter list (2.4.1)");
            } else {
                actuals = a;
                Lexer lx = frames.peek().lexer;
                if (lx.source() == name.span().source()) {
                    site = new Span(lx.source(), name.span().start(), lx.offset());
                }
            }
            if (actuals.size() > d.parameters().size()) {
                diags.error(site, "the define-call " + d.name() + " has " + actuals.size()
                        + " actual parameters, more than its " + d.parameters().size()
                        + " formal parameters (2.4.1)");
            }
        }
        String text = substitute(d, actuals, site);
        SourceText expansion = new SourceText(d.name(), text, new Origin(Origin.Kind.DEFINE, d.name(), site));
        frames.push(new Frame(new Lexer(expansion, diags), d));
        return true;
    }

    /**
     * Reads the actual parameter list after a define-name. When the name ends the text of an
     * expansion, the list follows in the enclosing text (2.4.1: scanning continues "as if the
     * symbols found in the define-string had occurred in the original text").
     */
    private List<String> actualParameters() {
        return currentLexer().actualDefineParameters();
    }

    /**
     * The lexer of the innermost frame that has text left: an expansion that has only blanks
     * left is finished, and the text continues in the enclosing frame.
     */
    private Lexer currentLexer() {
        while (frames.size() > 1 && frames.peek().lexer.onlySpaceLeft()) {
            frames.pop();
            crossed = true;
        }
        return frames.peek().lexer;
    }

    /**
     * The define-string with the actual parameters substituted for {@code !}-references to the
     * formal parameters; {@code !!} and {@code ""} stand for one character (2.4).
     */
    private String substitute(Definition d, List<String> actuals, Span site) {
        String body = d.body();
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '"' && i + 1 < body.length() && body.charAt(i + 1) == '"') {
                out.append('"');
                i++;
            } else if (c == '!') {
                char n = i + 1 < body.length() ? body.charAt(i + 1) : '\0';
                if (n == '!') {
                    out.append('!');
                    i++;
                } else if (Names.isLetter(n) && d.parameters().contains(Character.toUpperCase(n))) {
                    int index = d.parameters().indexOf(Character.toUpperCase(n));
                    // a missing actual parameter is a null string (2.4.1)
                    out.append(index < actuals.size() ? actuals.get(index) : "");
                    i++;
                } else {
                    diags.error(site, "the define-string of " + d.name() + " contains '!" + (n == '\0' ? "" : n)
                            + "', which is neither '!!' nor a reference to a formal define parameter (2.4)");
                    out.append(c);
                }
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    // ---------------------------------------------------------------- text directives (9.2)

    /**
     * Handles the directive that starts with {@code bang}: carries out a text directive and
     * returns its TEXT_DIRECTIVE symbol, or queues the directive word after the BANG and returns
     * the BANG.
     *
     * @production copy-directive (9.2.1)
     * @production skip-directive (9.2.2)
     * @production begin-directive (9.2.2)
     * @production end-directive (9.2.2)
     */
    private Token directive(Token bang) {
        Token word = raw();
        String w = word.text().toUpperCase(Locale.ROOT);
        if (!(word.kind() == TokenKind.NAME || word.kind().isReserved()) || !TEXT_DIRECTIVES.contains(w)) {
            pending.add(word);
            return bang;
        }
        Span span = bang.span().to(word.span());
        Token result = new Token(TokenKind.TEXT_DIRECTIVE, w, span, bang.spaceBefore());
        switch (w) {
            case "COPY" -> {
                Token file = raw();
                Token semi = file.kind() == TokenKind.CHARACTER_LITERAL ? raw() : file;
                if (file.kind() != TokenKind.CHARACTER_LITERAL) {
                    diags.error(file.span(), "!COPY needs a character literal naming the file (9.2.1)");
                    pushBack(semi);
                    return result;
                }
                if (!semi.is(TokenKind.SEMICOLON)) {
                    diags.error(semi.span(), "';' expected after the file name of !COPY (9.2.1)");
                    pushBack(semi);
                }
                copy(file, span.to(file.span()));
            }
            case "SKIP" -> {
                Character letter = optionalLetterAndSemicolon("!SKIP");
                if (letter == null) {
                    skipAll = true;
                } else {
                    skipLetters.add(letter);
                }
            }
            case "BEGIN" -> {
                Character letter = optionalLetterAndSemicolon("!BEGIN");
                boolean active = skipAll || (letter != null && skipLetters.contains(letter));
                if (active) {
                    suppress(span);
                } else {
                    openBegins.push(result);
                }
            }
            case "END" -> {
                Token semi = raw();
                if (!semi.is(TokenKind.SEMICOLON)) {
                    diags.error(semi.span(), "';' expected after !END (9.2.2)");
                    pushBack(semi);
                }
                if (openBegins.isEmpty()) {
                    diags.error(span, "!END without a matching !BEGIN (9.2.2)");
                } else {
                    openBegins.pop();
                }
            }
            default -> throw new IllegalStateException(w);
        }
        return result;
    }

    private void pushBack(Token t) {
        if (!t.is(TokenKind.EOF)) {
            pending.addFirst(t);
        }
    }

    private Character optionalLetterAndSemicolon(String directive) {
        Token t = raw();
        Character letter = null;
        if (t.kind() == TokenKind.LETTER) {
            letter = Character.toUpperCase(t.text().charAt(0));
            t = raw();
        }
        if (!t.is(TokenKind.SEMICOLON)) {
            diags.error(t.span(), "';' expected after " + directive + " (9.2.2), found " + t.display());
            pushBack(t);
        }
        return letter;
    }

    /**
     * Skips the text after an active {@code !BEGIN} up to its {@code !END}. Only symbols are
     * recognized there; nested {@code !BEGIN}/{@code !END} pairs are counted (9.2.2). Errors in
     * the suppressed text are not reported (1.3.1).
     */
    private void suppress(Span begin) {
        diags.mute();
        int depth = 0;
        try {
            while (true) {
                Token t = raw();
                if (t.is(TokenKind.EOF)) {
                    diags.unmute();
                    diags.error(begin, "!BEGIN without a matching !END in the module (9.2.2)");
                    diags.mute();
                    return;
                }
                if (!t.is(TokenKind.BANG)) {
                    continue;
                }
                Token w = raw();
                if (w.is(TokenKind.BEGIN)) {
                    depth++;
                } else if (w.is(TokenKind.END)) {
                    if (depth == 0) {
                        Token semi = raw();
                        if (!semi.is(TokenKind.SEMICOLON)) {
                            pushBack(semi);
                        }
                        return;
                    }
                    depth--;
                }
            }
        } finally {
            diags.unmute();
        }
    }

    /** Substitutes the contents of a file for a copy-directive (9.2.1). */
    private void copy(Token file, Span site) {
        String name = file.text();
        for (Frame f : frames) {
            Origin o = f.lexer.source().origin();
            if (o != null && o.kind() == Origin.Kind.COPY && o.name().equals(name)) {
                diags.error(site, "!COPY '" + name + "' copies itself");
                return;
            }
        }
        String text = resolver.resolve(name);
        if (text == null) {
            diags.error(site, "no file '" + name + "' to copy (9.2.1)");
            return;
        }
        SourceText copied = new SourceText(name, text, new Origin(Origin.Kind.COPY, name, site));
        frames.push(new Frame(new Lexer(copied, diags), null));
        crossed = true;
    }
}
