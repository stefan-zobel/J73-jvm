package org.j73.lex;

import java.util.Locale;

/** Spelling rules for names (1589C 8.1, 8.2.1). */
public final class Names {

    /** "Only the first 31 characters of a J73 {@code <name>} are used to determine uniqueness." */
    public static final int SIGNIFICANT = 31;

    private Names() {}

    /**
     * The key that identifies a name: lower-case letters are interchangeable with upper-case
     * letters outside character literals and comments (8.1), and characters after the 31st are
     * ignored (8.2.1).
     */
    public static String key(String spelling) {
        String u = spelling.toUpperCase(Locale.ROOT);
        return u.length() > SIGNIFICANT ? u.substring(0, SIGNIFICANT) : u;
    }

    /** A {@code <letter>} (8.1), in either case. */
    public static boolean isLetter(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    }

    /** A {@code <digit>} (8.1). */
    public static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /** A {@code <letter-digit-$-or-prime>} (8.2.1). */
    public static boolean isNamePart(char c) {
        return isLetter(c) || isDigit(c) || c == '$' || c == '\'';
    }
}
