package org.j73.lex;

import java.util.HashMap;
import java.util.Map;

/**
 * The kinds of symbols (1589C 8.2). Reserved words (8.2.2) have one kind each; the words that
 * 8.2.2 marks with an asterisk are reserved but have no meaning in J73.
 */
public enum TokenKind {
    // names and letters (8.1, 8.2.1)
    /** A {@code <name>}: at least two characters. */
    NAME,
    /** A single {@code <letter>}, which is not a name. */
    LETTER,

    // literals (8.3)
    INTEGER_LITERAL,
    REAL_LITERAL,
    BIT_LITERAL,
    CHARACTER_LITERAL,
    /** The {@code <define-string>} of a define-declaration (2.4). */
    DEFINE_STRING,

    // operators and separators (8.2.3, 8.2.4)
    PLUS("+"), MINUS("-"), STAR("*"), SLASH("/"), POWER("**"),
    EQ("="), NE("<>"), LT("<"), GT(">"), LE("<="), GE(">="),
    AT("@"), LPAREN("("), RPAREN(")"), COLON(":"), COMMA(","), SEMICOLON(";"), BANG("!"),

    /**
     * A text directive ({@code !COPY}, {@code !SKIP}, {@code !BEGIN}, {@code !END}) that the
     * token stream has already carried out; its text is the directive word.
     */
    TEXT_DIRECTIVE,
    EOF("end of text"),

    // reserved words (8.2.2)
    ABORT(true, false), ABS(true, false), AND(true, false), BEGIN(true, false), BIT(true, false),
    BITSIZE(true, false), BLOCK(true, false), BY(true, false), BYREF(true, false),
    BYRES(true, false), BYTE(true, false), BYTESIZE(true, false), BYVAL(true, false),
    CASE(true, false), COMPOOL(true, false), CONDITION(true, true),
    CONSTANT(true, false), DEF(true, false), DEFAULT(true, false), DEFINE(true, false),
    ELSE(true, false), ENCAPSULATION(true, true), END(true, false), EQV(true, false),
    EXIT(true, false), EXPORTS(true, true), FALLTHRU(true, false), FALSE(true, false),
    FIRST(true, false), FOR(true, false), FREE(true, true), GOTO(true, false),
    HANDLER(true, true), IF(true, false), IN(true, true), INLINE(true, false),
    INSTANCE(true, false), INTERRUPT(true, true), ITEM(true, false),
    LABEL(true, false), LAST(true, false), LBOUND(true, false), LIKE(true, false),
    LOC(true, false), MOD(true, false), NENT(true, false), NEW(true, true),
    NEXT(true, false), NOT(true, false), NULL(true, false),
    NWDSEN(true, false), OR(true, false), OVERLAY(true, false), PARALLEL(true, false),
    POS(true, false), PROC(true, false), PROGRAM(true, false), PROTECTED(true, true),
    READONLY(true, true), REC(true, false), REF(true, false), REGISTER(true, true),
    RENT(true, false), REP(true, false), RETURN(true, false), SGN(true, false),
    SHIFTL(true, false), SHIFTR(true, false), SIGNAL(true, true),
    START(true, false), STATIC(true, false), STATUS(true, false), STOP(true, false),
    TABLE(true, false), TERM(true, false), THEN(true, false), TO(true, true),
    TRUE(true, false), TYPE(true, false), UBOUND(true, false), UPDATE(true, true),
    WHILE(true, false), WITH(true, true), WORDSIZE(true, false),
    WRITEONLY(true, true), XOR(true, false), ZONE(true, true);

    private static final Map<String, TokenKind> WORDS = new HashMap<>();

    static {
        for (TokenKind k : values()) {
            if (k.reserved) {
                WORDS.put(k.name(), k);
            }
        }
    }

    private final String spelling;
    private final boolean reserved;
    private final boolean future;

    TokenKind() {
        this(null);
    }

    TokenKind(String spelling) {
        this.spelling = spelling;
        this.reserved = false;
        this.future = false;
    }

    TokenKind(boolean reserved, boolean future) {
        this.spelling = null;
        this.reserved = reserved;
        this.future = future;
    }

    /** The reserved word with this upper-case spelling, or null. */
    public static TokenKind reservedWord(String upper) {
        return WORDS.get(upper);
    }

    public boolean isReserved() {
        return reserved;
    }

    /** A word that 8.2.2 reserves "for future extensions" and that has no meaning in J73. */
    public boolean isFutureReserved() {
        return future;
    }

    /** How the kind is shown in messages. */
    public String display() {
        if (reserved) {
            return name();
        }
        if (spelling != null) {
            return spelling.equals("end of text") ? spelling : "'" + spelling + "'";
        }
        return switch (this) {
            case NAME -> "name";
            case LETTER -> "letter";
            case INTEGER_LITERAL -> "integer literal";
            case REAL_LITERAL -> "real literal";
            case BIT_LITERAL -> "bit literal";
            case CHARACTER_LITERAL -> "character literal";
            case DEFINE_STRING -> "define string";
            case TEXT_DIRECTIVE -> "directive";
            default -> name();
        };
    }
}
