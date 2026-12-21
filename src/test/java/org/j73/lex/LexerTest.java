package org.j73.lex;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.j73.diag.Diagnostics;
import org.j73.source.SourceText;
import org.junit.jupiter.api.Test;

/** The lexical rules of MIL-STD-1589C Section 8. */
class LexerTest {

    private record Scan(List<Token> tokens, Diagnostics diags) {
        String kinds() {
            return String.join(" ", tokens.stream().map(t -> t.kind().name()).toList());
        }

        String texts() {
            return String.join(" ", tokens.stream().map(Token::text).toList());
        }
    }

    private static Scan scan(String text) {
        Diagnostics d = new Diagnostics();
        Lexer lx = new Lexer(new SourceText("t", text), d);
        List<Token> tokens = new ArrayList<>();
        for (Token t = lx.next(); !t.is(TokenKind.EOF); t = lx.next()) {
            tokens.add(t);
        }
        return new Scan(tokens, d);
    }

    @Test
    void namesAndReservedWords() {
        Scan s = scan("TRI'SIDE $SUM X1 begin Begin");
        assertEquals("NAME NAME NAME BEGIN BEGIN", s.kinds());
        assertEquals("TRI'SIDE $SUM X1 begin Begin", s.texts());
        assertFalse(s.diags().hasErrors());
    }

    @Test
    void lowerCaseLettersAreInterchangeableInNames() {
        // 8.1: "XX, Xx, xX, and xx denote the same name"
        Scan s = scan("XX Xx xX xx");
        assertEquals(1, s.tokens().stream().map(Token::key).distinct().count());
    }

    @Test
    void only31CharactersAreSignificant() {
        String a = "A".repeat(31) + "X";
        String b = "A".repeat(31) + "Y";
        Scan s = scan(a + " " + b);
        assertEquals(s.tokens().get(0).key(), s.tokens().get(1).key());
        assertEquals(a, s.tokens().get(0).text());
    }

    @Test
    void aSingleLetterIsNoName() {
        assertEquals("LETTER LETTER", scan("I v").kinds());
        Scan dollar = scan("$");
        assertTrue(dollar.diags().hasErrors());
    }

    @Test
    void numericLiterals() {
        Scan s = scan("123 1.5 1. .5 1E5 1.5E-3 2e+3");
        assertEquals("INTEGER_LITERAL REAL_LITERAL REAL_LITERAL REAL_LITERAL REAL_LITERAL REAL_LITERAL REAL_LITERAL",
                s.kinds());
        assertEquals("123 1.5 1. .5 1E5 1.5E-3 2E+3", s.texts());
    }

    @Test
    void aDigitStartsNoName() {
        // "ITEM 2BETA S;" is rejected by the parser: 2 and BETA are two symbols
        assertEquals("INTEGER_LITERAL NAME", scan("2BETA").kinds());
    }

    @Test
    void bitLiterals() {
        Scan s = scan("1B'0101' 4B'7F' 5B'V' 3b'7'");
        assertEquals("BIT_LITERAL BIT_LITERAL BIT_LITERAL BIT_LITERAL", s.kinds());
        assertEquals("1B'0101' 4B'7F' 5B'V' 3B'7'", s.texts());
        assertFalse(s.diags().hasErrors());
    }

    @Test
    void beadsMustFitTheBeadSize() {
        assertTrue(scan("2B'4'").diags().hasErrors());
        assertTrue(scan("1B'2'").diags().hasErrors());
        assertTrue(scan("6B'1'").diags().hasErrors());
        assertTrue(scan("4B'G'").diags().hasErrors());
    }

    @Test
    void characterLiterals() {
        Scan s = scan("'IT''S' '''' 'Press HALT'");
        assertEquals("CHARACTER_LITERAL CHARACTER_LITERAL CHARACTER_LITERAL", s.kinds());
        assertEquals(List.of("IT'S", "'", "Press HALT"), s.tokens().stream().map(Token::text).toList());
    }

    @Test
    void characterLiteralAcrossLines() {
        // 8.2: character literals may extend across input records; the line end is no character
        Scan s = scan("'AB\nCD'");
        assertEquals("ABCD", s.tokens().getFirst().text());
        assertFalse(s.diags().hasErrors());
    }

    @Test
    void emptyAndUnterminatedCharacterLiterals() {
        assertTrue(scan("''").diags().hasErrors());
        assertTrue(scan("'ABC").diags().hasErrors());
    }

    @Test
    void comments() {
        Scan s = scan("A1 \"comment\" B1 % another\n comment % C1");
        assertEquals("A1 B1 C1", s.texts());
        assertTrue(s.tokens().get(1).spaceBefore());
        assertTrue(scan("\"open").diags().hasErrors());
    }

    @Test
    void operators() {
        Scan s = scan("+ - * / ** = <> < > <= >= @ ( ) : , ; !");
        assertEquals("PLUS MINUS STAR SLASH POWER EQ NE LT GT LE GE AT LPAREN RPAREN COLON COMMA SEMICOLON BANG",
                s.kinds());
    }

    @Test
    void blanksSeparateSymbols() {
        // 8.5: blanks cannot appear within symbols
        assertEquals("GT EQ", scan("> =").kinds());
        assertEquals("STAR STAR", scan("* *").kinds());
    }

    @Test
    void conversionBracketsAreTwoAdjacentSymbols() {
        // 8.5: whether "(*" is one or two symbols is decided by the context
        Scan s = scan("(*S*)");
        assertEquals("LPAREN STAR LETTER STAR RPAREN", s.kinds());
        assertFalse(s.tokens().get(1).spaceBefore());
        assertFalse(s.tokens().get(4).spaceBefore());
        assertTrue(scan("( *").tokens().get(1).spaceBefore());
    }

    @Test
    void charactersOutsideTheLanguage() {
        assertTrue(scan("A1 # B1").diags().hasErrors());
        assertTrue(scan("A1\tB1").diags().hasErrors());
        assertFalse(scan("'#\t' \"#\"").diags().hasErrors());
    }

    @Test
    void lowerCaseLettersStayInCharacterLiterals() {
        assertEquals("Press HALT", scan("'Press HALT'").tokens().getFirst().text());
    }

    @Test
    void futureReservedWords() {
        Token t = scan("CONDITION").tokens().getFirst();
        assertEquals(TokenKind.CONDITION, t.kind());
        assertTrue(t.kind().isFutureReserved());
    }
}
