package org.j73.ast;

import java.util.List;

import org.j73.lex.Token;
import org.j73.source.Span;

/**
 * A directive (1589C 9). Directives stand outside the syntax equations; the parser collects them
 * with the symbol they follow, which decides whether they are in a permitted place (9.0).
 *
 * @param word the directive word in upper case, such as {@code COMPOOL}
 * @param fileName the character literal of a compool or copy directive, or null
 * @param names the names of the directive, such as the compool-declared names or trace names
 * @param parenthesized for a compool-directive: which of {@code names} are parenthesized; for
 *     {@code ( [file] )} the list is empty and {@code allNames} is true
 * @param allNames a compool-directive of the form {@code !COMPOOL ( [file] );}
 * @param letter the letter of {@code !SKIP} or {@code !BEGIN}, or a blank
 * @param control the trace-control formula, or null
 * @param number the integer literal of {@code !BASE}, {@code !ISBASE}, {@code !DROP}, or null
 * @param symbols the symbols of a linkage-directive
 * @param after the symbol the directive follows, or null at the start of the text
 */
public record Directive(String word, String fileName, List<Name> names, List<Boolean> parenthesized,
        boolean allNames, char letter, Formula control, String number, List<Token> symbols, Token after,
        Span span) implements Node {}
