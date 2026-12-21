package org.j73.pre;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.j73.diag.Diagnostics;
import org.j73.lex.Token;
import org.j73.lex.TokenKind;
import org.j73.source.SourceText;
import org.junit.jupiter.api.Test;

/** Define-calls (MIL-STD-1589C 2.4.1) and text directives (9.2) in the token stream. */
class DefineTest {

    private record Run(List<Token> tokens, Diagnostics diags, DefineScope scope) {
        /** The texts of the symbols after the define-declarations. */
        String after(String marker) {
            List<String> texts = tokens.stream().map(Token::text).toList();
            int i = texts.indexOf(marker);
            return String.join(" ", texts.subList(i + 1, texts.size()));
        }

        String all() {
            return String.join(" ", tokens.stream().map(Token::text).toList());
        }
    }

    private static Run run(String text, Map<String, String> files) {
        Diagnostics d = new Diagnostics();
        DefineScope scope = new DefineScope();
        TokenStream ts = new TokenStream(new SourceText("t", text), d, scope, files::get);
        List<Token> tokens = new ArrayList<>();
        for (Token t = ts.next(true); !t.is(TokenKind.EOF); t = ts.next(true)) {
            tokens.add(t);
        }
        return new Run(tokens, d, scope);
    }

    private static Run run(String text) {
        return run(text, Map.of());
    }

    @Test
    void standardExampleFooBar() {
        // 2.4.1: "the final result is BAZ GOODBYE HELLO"
        Run r = run("""
                DEFINE FOO(A) "BAZ !AFAZ !A";
                DEFINE BAR "HELLO";
                DEFINE BARFAZ "GOODBYE";
                DEFINE HELLOFAZ "NOT USED";
                MARK FOO(BAR)
                """);
        assertEquals("BAZ GOODBYE HELLO", r.after("MARK"));
        assertFalse(r.diags().hasErrors());
    }

    @Test
    void standardExampleMakedef() {
        // 2.4.1: MAKEDEF(NEW, HELLO); results in DEFINE NEW "HELLO"; but NEW is a reserved word
        // (8.2.2, "NEW*"), so the resulting define-declaration is illegal. With another name:
        Run r = run("""
                DEFINE MAKEDEF(N, S) "DEFINE !N \"\"!S\"\"\";
                MAKEDEF(NEWER, HELLO);
                MARK NEWER
                """);
        assertEquals("HELLO", r.after("MARK"));
        assertFalse(r.diags().hasErrors());
        Run printed = run("""
                DEFINE MAKEDEF(N, S) "DEFINE !N \"\"!S\"\"\";
                MAKEDEF(NEW, HELLO);
                """);
        assertTrue(printed.diags().hasErrors());
    }

    @Test
    void theDefineStringIsRescanned() {
        Run r = run("DEFINE TWO \"ONE + ONE\"; DEFINE ONE \"1\"; MARK TWO");
        assertEquals("1 + 1", r.after("MARK"));
    }

    @Test
    void circularDefinitions() {
        assertTrue(run("DEFINE AA \"BB\"; DEFINE BB \"AA\"; AA").diags().hasErrors());
        assertTrue(run("DEFINE CIRC \"EXAMPLE: CIRC\"; CIRC").diags().hasErrors());
    }

    @Test
    void parameterRules() {
        // a missing actual parameter is a null string
        assertEquals("X1", run("DEFINE D2(X,Y) \"!X !Y\"; MARK D2(X1)").after("MARK"));
        // nested parentheses belong to the parameter
        assertEquals("FF ( 1 , 2 )", run("DEFINE PP(X) \"!X\"; MARK PP(FF(1,2))").after("MARK"));
        // a quoted parameter may contain commas
        assertEquals("1 , 2", run("DEFINE PP(X) \"!X\"; MARK PP(\"1,2\")").after("MARK"));
        // !! and "" stand for one character
        assertEquals("!", run("DEFINE BB \"!!\"; MARK BB").after("MARK"));
    }

    @Test
    void parameterErrors() {
        assertTrue(run("DEFINE PP(X) \"!X\"; PP").diags().hasErrors(), "list omitted");
        assertTrue(run("DEFINE PP(X) \"!X\"; PP(1,2)").diags().hasErrors(), "too many parameters");
        assertTrue(run("DEFINE PP(X,X) \"!X\";").diags().hasErrors(), "letter twice");
        assertTrue(run("DEFINE PP(XY) \"!X\";").diags().hasErrors(), "parameter is not a letter");
        assertTrue(run("DEFINE A \"1\";").diags().hasErrors(), "single-letter define-name");
    }

    @Test
    void theParameterListMayFollowInTheEnclosingText() {
        Run r = run("DEFINE FF(X) \"<!X>\"; DEFINE GG \"FF\"; MARK GG(QQ)");
        assertEquals("< QQ >", r.after("MARK"));
    }

    @Test
    void defineNamesAreCaseInsensitive() {
        assertEquals("BAR", run("define foo \"BAR\"; MARK Foo").after("MARK"));
    }

    @Test
    void lowerCaseLettersInExpandedLiteralsAreDistinct() {
        Token lit = run("DEFINE MSG \"'Hello'\"; MSG").tokens().getLast();
        assertEquals("Hello", lit.text());
    }

    @Test
    void noExpansionInCommentsAndLiterals() {
        Run r = run("DEFINE XX \"1\"; MARK 'XX' \"XX\" XX");
        assertEquals("XX 1", r.after("MARK"));
    }

    @Test
    void innerDeclarationsHideOuterDefines() {
        Diagnostics d = new Diagnostics();
        DefineScope scope = new DefineScope();
        TokenStream ts = new TokenStream(new SourceText("t", "DEFINE XX \"1\"; XX XX XX"), d, scope, n -> null);
        for (int i = 0; i < 4; i++) {
            ts.next(true); // the define-declaration
        }
        assertEquals("1", ts.next(true).text());
        scope.enter();
        scope.declareOther("XX");
        assertEquals("XX", ts.next(true).text());
        scope.exit();
        assertEquals("1", ts.next(true).text());
    }

    @Test
    void expansionsReportTheCallSite() {
        Run r = run("DEFINE BAD \"'open\";\n\nBAD");
        assertTrue(r.diags().hasErrors());
        var diag = r.diags().all().getFirst();
        assertEquals(3, diag.toSpi().line());
        assertTrue(diag.toSpi().message().contains("expansion of BAD"), diag.toSpi().message());
    }

    @Test
    void skipBeginEnd() {
        Run r = run("!SKIP; !BEGIN; ## not J73 !END; AFTER");
        assertEquals("SKIP BEGIN AFTER", r.all());
        assertFalse(r.diags().hasErrors());
    }

    @Test
    void nestedPairsInSuppressedText() {
        Run r = run("!SKIP; !BEGIN; A1 !BEGIN X; A2 !END; A3 !END; AFTER");
        assertEquals("SKIP BEGIN AFTER", r.all());
    }

    @Test
    void lettersSelectThePairs() {
        Run r = run("!SKIP A; !BEGIN B; KEPT !END; !BEGIN A; DROPPED !END; AFTER");
        assertEquals("SKIP BEGIN KEPT END BEGIN AFTER", r.all());
        assertFalse(r.diags().hasErrors());
    }

    @Test
    void unpairedDirectives() {
        assertTrue(run("!END;").diags().hasErrors());
        assertTrue(run("!BEGIN; A1").diags().hasErrors());
    }

    @Test
    void copy() {
        Run r = run("A1 !COPY 'INC'; A3", Map.of("INC", "A2"));
        assertEquals("A1 COPY A2 A3", r.all());
        assertTrue(run("!COPY 'NONE';").diags().hasErrors());
    }

    @Test
    void otherDirectivesPassThrough() {
        Run r = run("!LIST;");
        assertEquals("! LIST ;", r.all());
        assertEquals(TokenKind.BANG, r.tokens().getFirst().kind());
    }
}
