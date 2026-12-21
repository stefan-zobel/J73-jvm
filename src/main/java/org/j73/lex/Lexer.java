package org.j73.lex;

import java.util.ArrayList;
import java.util.List;

import org.j73.diag.Diagnostics;
import org.j73.source.SourceText;
import org.j73.source.Span;

/**
 * Divides a text into symbols (1589C 8.2). Define-calls are not handled here; see
 * {@code org.j73.pre.TokenStream}.
 *
 * <p>An input record (8.2) is a line. Only comments, define strings, quoted define parameters,
 * bit literals, and character literals may extend across lines; the line ends inside a bit or
 * character literal are not part of its value.
 */
public final class Lexer {

    private final SourceText source;
    private final String text;
    private final Diagnostics diags;
    private int pos;

    public Lexer(SourceText source, Diagnostics diags) {
        this.source = source;
        this.text = source.text();
        this.diags = diags;
    }

    public SourceText source() {
        return source;
    }

    /** The offset of the next character to read. */
    public int offset() {
        return pos;
    }

    /** Continues reading at {@code offset}. */
    public void reset(int offset) {
        pos = offset;
    }

    private Span span(int start) {
        return new Span(source, start, pos);
    }

    private char at(int i) {
        return i < text.length() ? text.charAt(i) : '\0';
    }

    private boolean atEnd() {
        return pos >= text.length();
    }

    private static boolean isLineEnd(char c) {
        return c == '\n' || c == '\r';
    }

    /**
     * Skips blanks and line ends, and comments if {@code comments}; returns whether anything was
     * skipped.
     */
    private boolean skipSpace(boolean comments, boolean quoteComments) {
        int start = pos;
        while (!atEnd()) {
            char c = text.charAt(pos);
            if (c == ' ' || isLineEnd(c)) {
                pos++;
            } else if (comments && (c == '%' || (c == '"' && quoteComments))) {
                comment(c);
            } else {
                break;
            }
        }
        return pos > start;
    }

    /**
     * A {@code <comment>} (8.4): it ends at the next delimiter of the same kind.
     *
     * @production comment (8.4)
     */
    private void comment(char delimiter) {
        int start = pos;
        pos++;
        int end = text.indexOf(delimiter, pos);
        if (end < 0) {
            pos = text.length();
            diags.error(span(start), "comment is not terminated by " + delimiter + " (8.4)");
        } else {
            pos = end + 1;
        }
    }

    /**
     * Whether only blanks, line ends and {@code %} comments remain. A quotation mark is not taken
     * as the start of a comment: the text is asked where a define-string or a quoted define
     * parameter may follow.
     */
    public boolean onlySpaceLeft() {
        int save = pos;
        int mark = diags.mark();
        skipSpace(true, false);
        boolean result = atEnd();
        pos = save;
        diags.truncate(mark);
        return result;
    }

    /**
     * Whether the next character after blanks, line ends and {@code %} comments is {@code c}.
     * A quotation mark is not taken as the start of a comment. Reads nothing.
     */
    public boolean nextCharIs(char c) {
        int save = pos;
        int mark = diags.mark();
        skipSpace(true, false);
        boolean result = at(pos) == c;
        pos = save;
        diags.truncate(mark);
        return result;
    }

    /**
     * The next symbol; {@code EOF} at the end of the text.
     *
     * @production character (8.1)
     * @production mark (8.1)
     * @production symbol (8.2)
     * @production reserved-word (8.2.2)
     * @production operator (8.2.3)
     * @production arithmetic-operator (8.2.3)
     * @production plus-or-minus (8.2.3)
     * @production multiply-divide-or-mod (8.2.3)
     * @production multiply-or-divide (8.2.3)
     * @production bit-operator (8.2.3)
     * @production logical-operator (8.2.3)
     * @production relational-operator (8.2.3)
     * @production equal-or-not-equal-operator (8.2.3)
     * @production dereference-operator (8.2.3)
     * @production assignment-operator (8.2.3)
     * @production separator (8.2.4)
     * @production literal (8.3)
     * @production boolean-literal (8.3.3)
     * @production pointer-literal (8.3.5)
     */
    public Token next() {
        boolean space = skipSpace(true, true) || pos == 0;
        while (true) {
            if (atEnd()) {
                return new Token(TokenKind.EOF, "", new Span(source, text.length(), text.length()), true);
            }
            char c = text.charAt(pos);
            if (Names.isLetter(c) || c == '$') {
                return word(space);
            }
            if (Names.isDigit(c) || (c == '.' && Names.isDigit(at(pos + 1)))) {
                return number(space);
            }
            if (c == '\'') {
                return characterLiteral(space);
            }
            Token op = operator(space);
            if (op != null) {
                return op;
            }
            // not a character of the language outside literals and comments (8.1)
            int start = pos;
            while (!atEnd() && !isSymbolStart(text.charAt(pos)) && text.charAt(pos) != ' '
                    && !isLineEnd(text.charAt(pos))) {
                pos++;
            }
            if (pos == start) {
                pos++;
            }
            diags.error(span(start), "'" + text.substring(start, pos).replace("\t", "\\t")
                    + "' is not a J73 symbol; such characters may appear only in character literals"
                    + " and comments (8.1)");
            space = skipSpace(true, true) || true;
        }
    }

    private static boolean isSymbolStart(char c) {
        return Names.isLetter(c) || Names.isDigit(c) || "$'\"%+-*/=<>@():,;!.".indexOf(c) >= 0;
    }

    /**
     * A name, a single letter, or a reserved word.
     *
     * @production letter (8.1)
     * @production name (8.2.1)
     * @production letter-or-$ (8.2.1)
     * @production letter-digit-$-or-prime (8.2.1)
     */
    private Token word(boolean space) {
        int start = pos;
        pos++;
        while (!atEnd() && Names.isNamePart(text.charAt(pos))) {
            pos++;
        }
        String spelling = text.substring(start, pos);
        if (spelling.length() == 1) {
            if (spelling.equals("$")) {
                diags.error(span(start), "a name has at least two characters (8.2.1)");
                return new Token(TokenKind.NAME, spelling, span(start), space);
            }
            return new Token(TokenKind.LETTER, spelling, span(start), space);
        }
        TokenKind reserved = TokenKind.reservedWord(spelling.toUpperCase(java.util.Locale.ROOT));
        if (reserved != null) {
            return new Token(reserved, spelling, span(start), space);
        }
        return new Token(TokenKind.NAME, spelling, span(start), space);
    }

    /**
     * A numeric literal, or a bit literal.
     *
     * @production digit (8.1)
     * @production numeric-literal (8.3.1)
     * @production integer-literal (8.3.1)
     * @production number (8.3.1)
     * @production floating-literal (8.3.1)
     * @production real-literal (8.3.1)
     * @production exponent (8.3.1)
     * @production fractional-form (8.3.1)
     * @production fixed-literal (8.3.1)
     */
    private Token number(boolean space) {
        int start = pos;
        // <bit-literal> ::= <bead-size> B ' <bead>... '   (8.3.2)
        int digitsEnd = pos;
        while (Names.isDigit(at(digitsEnd))) {
            digitsEnd++;
        }
        if (digitsEnd > pos && (at(digitsEnd) == 'B' || at(digitsEnd) == 'b') && at(digitsEnd + 1) == '\'') {
            return bitLiteral(start, digitsEnd, space);
        }
        pos = digitsEnd;
        boolean real = false;
        if (at(pos) == '.') {
            real = true;
            pos++;
            while (Names.isDigit(at(pos))) {
                pos++;
            }
        }
        if ((at(pos) == 'E' || at(pos) == 'e')
                && (Names.isDigit(at(pos + 1))
                        || ((at(pos + 1) == '+' || at(pos + 1) == '-') && Names.isDigit(at(pos + 2))))) {
            real = true;
            pos += 2;
            while (Names.isDigit(at(pos))) {
                pos++;
            }
        }
        String t = text.substring(start, pos).toUpperCase(java.util.Locale.ROOT);
        return new Token(real ? TokenKind.REAL_LITERAL : TokenKind.INTEGER_LITERAL, t, span(start), space);
    }

    /**
     * @production bit-literal (8.3.2)
     * @production bead-size (8.3.2)
     * @production bead (8.3.2)
     */
    private Token bitLiteral(int start, int digitsEnd, boolean space) {
        String size = text.substring(start, digitsEnd);
        int beadSize = size.length() == 1 ? size.charAt(0) - '0' : 0;
        pos = digitsEnd + 2;
        StringBuilder beads = new StringBuilder();
        boolean closed = false;
        while (!atEnd()) {
            char c = text.charAt(pos);
            if (c == '\'') {
                pos++;
                closed = true;
                break;
            }
            if (isLineEnd(c)) {
                pos++;
                continue;
            }
            int v = beadValue(c);
            if (v < 0) {
                diags.error(new Span(source, pos, pos + 1), "'" + c + "' is not a bead (8.3.2)");
            } else if (beadSize >= 1 && beadSize <= 5 && v >= 1 << beadSize) {
                diags.error(new Span(source, pos, pos + 1), "bead '" + c + "' does not fit in bead size "
                        + beadSize + " (8.3.2, Table 8-1)");
            }
            beads.append(Character.toUpperCase(c));
            pos++;
        }
        if (beadSize < 1 || beadSize > 5) {
            diags.error(span(start), "the bead size of a bit literal is 1, 2, 3, 4 or 5 (8.3.2)");
        }
        if (!closed) {
            diags.error(span(start), "bit literal is not terminated by ' (8.3.2)");
        } else if (beads.isEmpty()) {
            diags.error(span(start), "a bit literal has at least one bead (8.3.2)");
        }
        return new Token(TokenKind.BIT_LITERAL, size + "B'" + beads + "'", span(start), space);
    }

    /** The value of a {@code <bead>} (Table 8-1), or -1. */
    static int beadValue(char c) {
        char u = Character.toUpperCase(c);
        if (u >= '0' && u <= '9') {
            return u - '0';
        }
        if (u >= 'A' && u <= 'V') {
            return u - 'A' + 10;
        }
        return -1;
    }

    /**
     * @production character-literal (8.3.4)
     */
    private Token characterLiteral(boolean space) {
        int start = pos;
        pos++;
        StringBuilder value = new StringBuilder();
        boolean closed = false;
        while (!atEnd()) {
            char c = text.charAt(pos);
            if (c == '\'') {
                if (at(pos + 1) == '\'') {
                    value.append('\'');
                    pos += 2;
                    continue;
                }
                pos++;
                closed = true;
                break;
            }
            if (isLineEnd(c)) {
                pos++;
                continue;
            }
            value.append(c);
            pos++;
        }
        if (!closed) {
            diags.error(span(start), "character literal is not terminated by ' (8.3.4)");
        } else if (value.isEmpty()) {
            diags.error(span(start), "a character literal contains at least one character (8.3.4)");
        }
        return new Token(TokenKind.CHARACTER_LITERAL, value.toString(), span(start), space);
    }

    private Token operator(boolean space) {
        int start = pos;
        char c = text.charAt(pos);
        TokenKind k = switch (c) {
            case '+' -> TokenKind.PLUS;
            case '-' -> TokenKind.MINUS;
            case '/' -> TokenKind.SLASH;
            case '=' -> TokenKind.EQ;
            case '@' -> TokenKind.AT;
            case '(' -> TokenKind.LPAREN;
            case ')' -> TokenKind.RPAREN;
            case ':' -> TokenKind.COLON;
            case ',' -> TokenKind.COMMA;
            case ';' -> TokenKind.SEMICOLON;
            case '!' -> TokenKind.BANG;
            case '*' -> at(pos + 1) == '*' ? TokenKind.POWER : TokenKind.STAR;
            case '<' -> at(pos + 1) == '=' ? TokenKind.LE : at(pos + 1) == '>' ? TokenKind.NE : TokenKind.LT;
            case '>' -> at(pos + 1) == '=' ? TokenKind.GE : TokenKind.GT;
            default -> null;
        };
        if (k == null) {
            return null;
        }
        pos += switch (k) {
            case POWER, LE, NE, GE -> 2;
            default -> 1;
        };
        return new Token(k, text.substring(start, pos), span(start), space);
    }

    /**
     * Reads the {@code <define-string>} of a define-declaration (2.4): blanks, line ends and
     * {@code %} comments may precede it; a comment delimited by quotation marks may not (8.4).
     * The text between the quotation marks is returned as written ({@code ""} and {@code !!}
     * still doubled); the define-string is terminated by the first undoubled quotation mark.
     *
     * @production define-string (2.4)
     */
    public Token defineString() {
        boolean space = skipSpace(true, false);
        int start = pos;
        if (at(pos) != '"') {
            return null;
        }
        pos++;
        int bodyStart = pos;
        while (!atEnd()) {
            if (text.charAt(pos) == '"') {
                if (at(pos + 1) == '"') {
                    pos += 2;
                    continue;
                }
                String body = text.substring(bodyStart, pos);
                pos++;
                return new Token(TokenKind.DEFINE_STRING, body, span(start), space);
            }
            pos++;
        }
        diags.error(span(start), "define string is not terminated by \" (2.4)");
        return new Token(TokenKind.DEFINE_STRING, text.substring(bodyStart), span(start), space);
    }

    /**
     * Reads the {@code <actual-define-parameter-list>} of a define-call (2.4.1), if the next
     * character after blanks and line ends is a left parenthesis; otherwise reads nothing and
     * returns null.
     *
     * <p>A parameter whose first non-blank character is a quotation mark extends to the next
     * undoubled quotation mark, and {@code ""} in it stands for one quotation mark. Any other
     * parameter extends to the first right parenthesis or comma that is not inside balanced
     * parentheses of the parameter, and all its characters represent themselves.
     *
     * @production actual-define-parameter-list (2.4.1)
     * @production actual-define-parameter (2.4.1)
     */
    public List<String> actualDefineParameters() {
        int save = pos;
        skipSpace(false, false);
        if (at(pos) != '(') {
            pos = save;
            return null;
        }
        int listStart = pos;
        pos++;
        List<String> params = new ArrayList<>();
        while (true) {
            int afterComma = pos;
            while (at(pos) == ' ') {
                pos++;
            }
            if (at(pos) == '"') {
                int start = pos;
                pos++;
                StringBuilder p = new StringBuilder();
                boolean closed = false;
                while (!atEnd()) {
                    char c = text.charAt(pos);
                    if (c == '"') {
                        if (at(pos + 1) == '"') {
                            p.append('"');
                            pos += 2;
                            continue;
                        }
                        pos++;
                        closed = true;
                        break;
                    }
                    p.append(c);
                    pos++;
                }
                if (!closed) {
                    diags.error(span(start), "quoted define parameter is not terminated by \" (2.4.1)");
                    return params;
                }
                params.add(p.toString());
                while (at(pos) == ' ') {
                    pos++;
                }
            } else {
                pos = afterComma;
                int start = pos;
                int depth = 0;
                while (!atEnd()) {
                    char c = text.charAt(pos);
                    if (isLineEnd(c)) {
                        diags.error(span(start), "an unquoted define parameter ends on its line (8.2)");
                        return params;
                    }
                    if (c == '(') {
                        depth++;
                    } else if (c == ')') {
                        if (depth == 0) {
                            break;
                        }
                        depth--;
                    } else if (c == ',' && depth == 0) {
                        break;
                    }
                    pos++;
                }
                String p = text.substring(start, pos);
                // the parameter starts with its first non-blank character
                params.add(p.stripLeading());
            }
            if (at(pos) == ',') {
                pos++;
            } else if (at(pos) == ')') {
                pos++;
                return params;
            } else {
                diags.error(span(listStart), "actual define parameter list is not terminated by ) (2.4.1)");
                return params;
            }
        }
    }
}
