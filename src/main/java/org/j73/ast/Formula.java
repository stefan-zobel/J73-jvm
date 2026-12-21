package org.j73.ast;

import java.util.List;

import org.j73.lex.TokenKind;
import org.j73.source.Span;

/**
 * Formulas (1589C 5), data references (6) and conversions (7).
 *
 * <p>The syntax of Section 5 distinguishes integer, floating, fixed, bit, character, status,
 * pointer and table formulas, but which applies depends on the types of the names involved. The
 * parser recognizes the union of these forms; semantic analysis classifies them. Likewise a
 * {@link Ref} {@code X(...)} may be a table entry or table item with a subscript, a function
 * call, a conversion by a type name, or a machine parameter; the parser does not decide.
 */
public sealed interface Formula extends Node {

    /** An {@code <integer-literal>} (8.3.1). */
    record IntegerLiteral(String digits, Span span) implements Formula {}

    /** A {@code <real-literal>} (8.3.1), as written in upper case. */
    record RealLiteral(String text, Span span) implements Formula {}

    /**
     * A {@code <bit-literal>} (8.3.2).
     *
     * @param beadSize 1 to 5
     * @param beads the beads, upper case
     */
    record BitLiteral(int beadSize, String beads, Span span) implements Formula {}

    /** A {@code <boolean-literal>} (8.3.3). */
    record BooleanLiteral(boolean value, Span span) implements Formula {}

    /** A {@code <character-literal>} (8.3.4); doubled primes are undoubled. */
    record CharacterLiteral(String value, Span span) implements Formula {}

    /** The {@code <pointer-literal>} NULL (8.3.5). */
    record NullLiteral(Span span) implements Formula {}

    /**
     * A {@code <status-constant>} {@code V(status)} (2.1.1.6).
     *
     * @param status the {@code <status>}: a name, a letter or a reserved word, as written
     */
    record StatusConstant(String status, Span span) implements Formula {}

    /**
     * A name with an optional parenthesized list and an optional dereference: {@code X},
     * {@code X(I,J)}, {@code F(A,B : C)}, {@code X @ P}, {@code T(I) @ (P)}.
     *
     * @param name the name
     * @param inputs the formulas in the parentheses before a colon; null without parentheses
     * @param outputs the formulas after a colon in the parentheses; null without a colon
     * @param dereference the pointer after {@code @}, or null
     */
    record Ref(Name name, List<Formula> inputs, List<Formula> outputs, Formula dereference, Span span)
            implements Formula {}

    /** A {@code <control-letter>} used as a named constant (4.2, 6.2). */
    record Letter(char letter, Span span) implements Formula {}

    /**
     * A dereference without a name in front: {@code @ P} or {@code @ (formula)}, optionally
     * followed by a subscript for a table entry: {@code @ P(9)} (6.1).
     *
     * @param pointer a {@link Ref} without list for {@code @ name}, otherwise the parenthesized formula
     * @param subscript the indexes after the dereference, or null
     */
    record Dereference(Formula pointer, List<Formula> subscript, Span span) implements Formula {}

    /** A formula in parentheses, kept for the classification of the typed formulas of Section 5. */
    record Parenthesized(Formula inner, Span span) implements Formula {}

    /**
     * A prefix operator: {@code +} or {@code -} (a {@code <sign>}, which may only begin a numeric
     * formula, 5.1) or NOT (5.2).
     */
    record Unary(TokenKind operator, Formula operand, Span span) implements Formula {}

    /**
     * An infix operator: {@code + - * / MOD **}, a relational operator, or AND, OR, XOR, EQV.
     */
    record Binary(TokenKind operator, Formula left, Formula right, Span span) implements Formula {}

    /**
     * An explicit conversion (7.0): {@code (* type *) (formula)}, {@code S(formula)} and the other
     * single-letter conversions, or {@code REP(variable)}. A conversion by a type name is a
     * {@link Ref}.
     *
     * @param type the type description between {@code (*} and {@code *)}, or null
     * @param letter {@code S}, {@code U}, {@code F}, {@code B}, {@code C} or {@code P}; {@code R}
     *     for REP; or a blank when {@code type} is given
     */
    record Conversion(TypeDesc type, char letter, Formula argument, Span span) implements Formula {}

    /**
     * An intrinsic function call (6.3): LOC, NEXT, BIT, BYTE, SHIFTL, SHIFTR, ABS, SGN, BITSIZE,
     * BYTESIZE, WORDSIZE, LBOUND, UBOUND, NWDSEN, FIRST, LAST, NENT. Arguments that are names
     * (a statement name for LOC, a type name for BITSIZE) are {@link Ref}s.
     */
    record Intrinsic(TokenKind function, List<Formula> arguments, Span span) implements Formula {}
}
