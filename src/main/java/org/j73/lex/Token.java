package org.j73.lex;

import org.j73.source.Span;

/**
 * A symbol.
 *
 * @param kind the kind
 * @param text for a name or letter the spelling as written; for a character literal or define
 *     string its contents (character literal: doubled primes undoubled; define string: as written
 *     between the quotation marks); otherwise the symbol as written
 * @param span where it was written
 * @param spaceBefore whether a blank, a line end, a comment, or the boundary of a substituted text
 *     separates it from the preceding symbol. {@code (*} and {@code *)} are recognized from this
 *     (8.5).
 */
public record Token(TokenKind kind, String text, Span span, boolean spaceBefore) {

    /** The name or letter in upper case, cut to the 31 significant characters (8.1, 8.2.1). */
    public String key() {
        return Names.key(text);
    }

    public boolean is(TokenKind k) {
        return kind == k;
    }

    /** Whether this is the letter {@code c} (in either case). */
    public boolean isLetter(char c) {
        return kind == TokenKind.LETTER && Character.toUpperCase(text.charAt(0)) == c;
    }

    /** Whether this is one of the letters in {@code letters}. */
    public boolean isLetterIn(String letters) {
        return kind == TokenKind.LETTER && letters.indexOf(Character.toUpperCase(text.charAt(0))) >= 0;
    }

    /** How the token is shown in messages. */
    public String display() {
        return switch (kind) {
            case NAME, LETTER -> "'" + text + "'";
            case EOF -> "end of text";
            case CHARACTER_LITERAL -> "character literal";
            case DEFINE_STRING -> "define string";
            case TEXT_DIRECTIVE -> "!" + text;
            default -> kind.isReserved() ? kind.name() : "'" + text + "'";
        };
    }

    @Override
    public String toString() {
        return kind + (kind == TokenKind.EOF ? "" : "(" + text + ")") + "@" + span;
    }
}
