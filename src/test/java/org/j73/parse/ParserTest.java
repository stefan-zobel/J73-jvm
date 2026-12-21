package org.j73.parse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.Collectors;

import org.j73.ast.Decl;
import org.j73.ast.Formula;
import org.j73.ast.Module;
import org.j73.ast.Node;
import org.j73.ast.Stmt;
import org.j73.ast.TypeDesc;
import org.j73.diag.Diagnostic;
import org.j73.spi.SourceSet;
import org.j73.spi.StartSymbol;
import org.junit.jupiter.api.Test;

/** The syntax of MIL-STD-1589C Sections 1 to 6 and 9. */
class ParserTest {

    private static ParseResult parse(StartSymbol start, String text, SourceSet.Unit... more) {
        List<SourceSet.Unit> units = new java.util.ArrayList<>();
        units.add(new SourceSet.Unit("t.jov", text));
        units.addAll(List.of(more));
        return new FrontEnd(new SourceSet(units)).parse(start);
    }

    private static ParseResult ok(StartSymbol start, String text, SourceSet.Unit... more) {
        ParseResult r = parse(start, text, more);
        assertFalse(r.hasErrors(), () -> text + "\n" + r.diagnostics());
        return r;
    }

    private static List<Integer> errorLines(StartSymbol start, String text) {
        ParseResult r = parse(start, text);
        return r.diagnostics().stream().filter(d -> d.severity() == org.j73.spi.Diagnostic.Severity.ERROR)
                .map(d -> d.toSpi().line()).distinct().toList();
    }

    private static boolean rejects(StartSymbol start, String text) {
        return parse(start, text).hasErrors();
    }

    /** A formula in fully parenthesized infix form. */
    private static String infix(Formula f) {
        return switch (f) {
            case Formula.Binary b -> "(" + infix(b.left()) + " " + b.operator().name() + " " + infix(b.right()) + ")";
            case Formula.Unary u -> "(" + u.operator().name() + " " + infix(u.operand()) + ")";
            case Formula.Parenthesized p -> infix(p.inner());
            case Formula.IntegerLiteral i -> i.digits();
            case Formula.Ref r -> r.name().text() + (r.inputs() == null ? "" : "("
                    + r.inputs().stream().map(ParserTest::infix).collect(Collectors.joining(","))
                    + (r.outputs() == null ? "" : ":" + r.outputs().stream().map(ParserTest::infix)
                            .collect(Collectors.joining(",")))
                    + ")") + (r.dereference() == null ? "" : "@" + infix(r.dereference()));
            case Formula.Letter l -> String.valueOf(l.letter());
            case Formula.Conversion c -> "CONV[" + (c.type() == null ? String.valueOf(c.letter())
                    : c.type().getClass().getSimpleName()) + "](" + infix(c.argument()) + ")";
            case Formula.StatusConstant s -> "V(" + s.status() + ")";
            case Formula.Dereference d -> "@" + infix(d.pointer()) + (d.subscript() == null ? "" : "("
                    + d.subscript().stream().map(ParserTest::infix).collect(Collectors.joining(",")) + ")");
            case Formula.Intrinsic i -> i.function().name() + "("
                    + i.arguments().stream().map(ParserTest::infix).collect(Collectors.joining(",")) + ")";
            default -> f.getClass().getSimpleName();
        };
    }

    private static String formula(String text) {
        ParseResult r = ok(StartSymbol.FORMULA, text);
        return infix((Formula) r.nodes().getLast());
    }

    // ---------------------------------------------------------------- formulas (5)

    @Test
    void precedence() {
        assertEquals("(A PLUS (B STAR (C POWER D)))", formula("A + B * C ** D"));
        assertEquals("((A POWER B) POWER C)", formula("A ** B ** C"));
        assertEquals("(MINUS (A POWER 2))", formula("-A ** 2"));
        assertEquals("((A MINUS B) MINUS C)", formula("A - B - C"));
        assertEquals("((A MOD B) SLASH C)", formula("A MOD B / C"));
        assertEquals("(((A PLUS 1) LT B) AND (C EQ D))", formula("A + 1 < B AND C = D"));
        assertEquals("(NOT (A EQ B))", formula("NOT A = B"));
        assertEquals("((A OR B) OR C)", formula("A OR B OR C"));
    }

    @Test
    void signsOnlyBeginAFormula() {
        // 5.1: <integer-formula> ::= [<sign>] <integer-term> | ...
        assertTrue(rejects(StartSymbol.FORMULA, "A * -B"));
        assertTrue(rejects(StartSymbol.FORMULA, "A + -B"));
        assertTrue(rejects(StartSymbol.FORMULA, "A ** -2"));
        assertEquals("(A STAR (MINUS B))", formula("A * (-B)"));
        assertEquals("(A LT (MINUS B))", formula("A < -B"));
    }

    @Test
    void logicalOperatorsAreNotMixed() {
        // 5.2: <logical-continuation> repeats one operator; NOT takes one logical operand
        assertTrue(rejects(StartSymbol.FORMULA, "A AND B OR C"));
        assertTrue(rejects(StartSymbol.FORMULA, "NOT A AND B"));
        assertTrue(rejects(StartSymbol.FORMULA, "A < B < C"));
        assertEquals("((A AND B) OR C)", formula("(A AND B) OR C"));
    }

    @Test
    void conversions() {
        assertEquals("CONV[IntegerType](X)", formula("(* S 5 *)(X)"));
        assertEquals("CONV[FloatingType](X)", formula("(*F 24*) (X)"));
        assertEquals("CONV[S](X)", formula("S(X)"));
        assertEquals("CONV[R](TT)", formula("REP(TT)"));
        assertEquals("CONV[TypeName](X)", formula("(* MYTYPE *)(X)"));
        // 8.5: "(*" is one symbol only without a blank
        assertTrue(rejects(StartSymbol.FORMULA, "( * S *)(X)"));
    }

    @Test
    void dataReferences() {
        assertEquals("TT(I,J)", formula("TT(I,J)"));
        assertEquals("XX@PP", formula("XX @ PP"));
        assertEquals("TT(I)@PP", formula("TT(I) @ PP"));
        assertEquals("@PP", formula("@ PP"));
        assertEquals("@PPTR(9)", formula("@PPTR(9)"));
        assertEquals("FF(AA,BB:CC)", formula("FF(AA,BB : CC)"));
        assertEquals("V(RED)", formula("V(RED)"));
        assertEquals("V(IF)", formula("V(IF)"));
        assertEquals("I", formula("I"));
        assertEquals("LOC(XX)", formula("LOC(XX)"));
        assertEquals("NEXT(PP,1)", formula("NEXT(PP,1)"));
        assertTrue(rejects(StartSymbol.FORMULA, "BIT(XX,1)"));
        assertTrue(rejects(StartSymbol.FORMULA, "T(I)"), "a letter has no subscript");
    }

    @Test
    void literals() {
        ParseResult r = ok(StartSymbol.FORMULA, "4B'7F'");
        Formula.BitLiteral b = assertInstanceOf(Formula.BitLiteral.class, r.nodes().getFirst());
        assertEquals(4, b.beadSize());
        assertEquals("7F", b.beads());
        ok(StartSymbol.FORMULA, "'IT''S'");
        ok(StartSymbol.FORMULA, "NULL");
        ok(StartSymbol.FORMULA, "TRUE");
    }

    // ---------------------------------------------------------------- declarations (2)

    @Test
    void itemDeclarations() {
        ParseResult r = ok(StartSymbol.DECLARATIONS, """
                ITEM COUNT U 10 = 0;
                ITEM RR F,R 24 = -0.1;
                ITEM LIMIT A 15,-5;
                ITEM FLAG B;
                ITEM NAME C 6 = 'ABC';
                ITEM PTR P TYPENAME;
                ITEM SIZE STATIC S;
                CONSTANT ITEM CC F,R 24 = 2.5;
                ITEM COLOR STATUS (V(RED), V(GREEN), 5 V(BLUE), V(WHITE));
                """);
        Decl.Item count = assertInstanceOf(Decl.Item.class, r.nodes().getFirst());
        TypeDesc.IntegerType t = assertInstanceOf(TypeDesc.IntegerType.class, count.type());
        assertInstanceOf(Formula.IntegerLiteral.class, t.size(), "the preset is not part of the size");
        Decl.Item rr = (Decl.Item) r.nodes().get(1);
        assertEquals('R', ((TypeDesc.FloatingType) rr.type()).rounding());
        Decl.Item color = (Decl.Item) r.nodes().getLast();
        TypeDesc.StatusType st = (TypeDesc.StatusType) color.type();
        assertEquals(2, st.sublists().size());
        assertEquals(null, st.sublists().get(0).index());
        assertEquals(2, st.sublists().get(1).constants().size());
    }

    @Test
    void itemDeclarationErrors() {
        assertTrue(rejects(StartSymbol.DECLARATIONS, "ITEM 2BETA S;"));
        assertTrue(rejects(StartSymbol.DECLARATIONS, "ITEM STOCK NUMBER S;"));
        assertTrue(rejects(StartSymbol.DECLARATIONS, "ITEM NO.NUM S = 13;"));
        assertTrue(rejects(StartSymbol.DECLARATIONS, "CONSTANT ITEM NAMES;"));
        assertTrue(rejects(StartSymbol.DECLARATIONS, "ITEM V S;"), "a single letter is no name");
        assertTrue(rejects(StartSymbol.DECLARATIONS, "ITEM Q A 15 D 8;"), "jovialc dialect");
        assertTrue(rejects(StartSymbol.DECLARATIONS, "ITEM FIRST S;"), "reserved word");
    }

    @Test
    void tableDeclarations() {
        ok(StartSymbol.DECLARATIONS, """
                TABLE STOCKS STATIC (1:10);
                    BEGIN
                    ITEM NAME C 6;
                    ITEM QUOTE C 3;
                    END
                CONSTANT TABLE THRESHOLDS(1:10);
                    ITEM LEVEL U = 2,12,26,45,99,200,315,500,1000,10000;
                TABLE SCHOOLSYSTEM(1:100);
                    ITEM CLASS'SIZE U = 50(1,0);
                TABLE AA (*) S 5;
                TABLE GRID (V(RED):V(BLUE), 0:9) T 16 U 5 = POS(1,2): 3, , 4;
                TABLE PACKED(9) T; BEGIN ITEM A1 U 3 N; ITEM B1 B 2 M; END
                TABLE SPEC(9) W 2; BEGIN ITEM S1 U 5 POS(0,0); ITEM S2 B 3 POS(*,1); END
                TABLE ONE(9) W 1 U 5 POS(0,0);
                TABLE PAR(9) PARALLEL; BEGIN ITEM P1 U; ITEM P2 U; END
                """);
        ParseResult r = ok(StartSymbol.DECLARATIONS, "TABLE AA (*) S 5;");
        Decl.Table t = (Decl.Table) r.nodes().getFirst();
        assertEquals(null, t.dimensions().getFirst().upper(), "the * dimension");
    }

    @Test
    void blocksTypesAndOtherDeclarations() {
        ok(StartSymbol.DECLARATIONS, """
                BLOCK GROUP1; BEGIN ITEM A1 U; TABLE T1(3); ITEM B1 S; END
                BLOCK GROUP2 STATIC BTYPE = 1, (2, 3);
                TYPE MODIFIER F 20;
                TYPE ARRAY TABLE (20,20); ITEM POINT U;
                TYPE LIKER TABLE LIKE ARRAY W 1 U POS(0,0);
                TYPE OUTPARS BLOCK BEGIN ITEM DISTANCE U; ITEM SPEED U; END
                LABEL L1, L2;
                DEF ITEM EXT1 U;
                REF BEGIN ITEM EXT2 U; PROC EXTP(A1); ITEM A1 U; END
                DEF BLOCK INSTANCE GROUP1;
                OVERLAY POS(3310): A1, W 2, (B1 : C1);
                INLINE P1, P2;
                BEGIN ITEM INNER U; END
                ;
                BEGIN END
                """);
    }

    @Test
    void defineDeclarationsReachTheParser() {
        ParseResult r = ok(StartSymbol.DECLARATIONS, "DEFINE SIZE \"10\"; ITEM COUNT U SIZE;");
        assertInstanceOf(Decl.Define.class, r.nodes().getFirst());
    }

    @Test
    void aDeclaredNameIsNoDefineCall() {
        // 2.4.1: a define-call must not be used as the name being declared; 2.4: a define-name
        // may be redeclared in an inner scope
        ParseResult r = ok(StartSymbol.MODULE, """
                START
                DEFINE NM "XYZ";
                PROC P1;
                  BEGIN
                  ITEM NM U;
                  NM = 1;
                  END
                TERM
                """);
        Module.Procedures m = (Module.Procedures) r.nodes().getFirst();
        Decl.SubroutineDefinition p = m.subroutines().getFirst();
        assertEquals("NM", ((Decl.Item) p.body().declarations().getFirst()).name().text());
        Stmt.Assignment a = (Stmt.Assignment) p.body().statements().getFirst();
        assertEquals("NM", infix(a.targets().getFirst()));
    }

    @Test
    void theDefineIsVisibleAgainAfterTheInnerScope() {
        ParseResult r = ok(StartSymbol.MODULE, """
                START
                DEFINE NM "XYZ";
                PROC P1;
                  BEGIN
                  ITEM NM U;
                  NM = 1;
                  END
                PROC P2;
                  NM = 2;
                TERM
                """);
        Module.Procedures m = (Module.Procedures) r.nodes().getFirst();
        Stmt.Assignment a = (Stmt.Assignment) m.subroutines().get(1).body().statements().getFirst();
        assertEquals("XYZ", infix(a.targets().getFirst()));
    }

    // ---------------------------------------------------------------- statements (4)

    @Test
    void statements() {
        ok(StartSymbol.STATEMENTS, """
                SPEED3 = 20;
                AA, BB = 0;
                L1: L2: COUNT = COUNT + 1;
                IF INDIC = V(RED);
                   COUNT1 = COUNT1 + 1;
                ELSE
                   BEGIN
                   COUNT2 = COUNT2 + 1;
                   MASK = FLAGS AND MONITOR;
                   END
                FOR I:1 BY 1 WHILE I <= 100;
                   COMPUTE(COUNT(I));
                FOR J:1 WHILE J < 10 BY 2;
                   ;
                FOR XX:0 THEN XX * 2 WHILE XX < 100;
                   COMPUTE(XX : RESULT) ABORT FAILED;
                WHILE X1 > 0;
                   X1 = X1 - 1;
                CASE CODE;
                   BEGIN
                   (DEFAULT): ;
                   (0): ACTION1;
                   (1:25, 30): ACTION2; FALLTHRU
                   (26:1000): ACTION3;
                   L3:
                   END
                BIT(MASK, 0, 1) = TRUE;
                @PTR = 5;
                BEGIN L4: END
                GOTO L1;
                EXIT;
                STOP 3;
                STOP;
                ABORT;
                RETURN;
                """);
    }

    @Test
    void statementErrors() {
        assertTrue(rejects(StartSymbol.STATEMENTS, "FOR I:1 BY 1 BY 2; X1 = 1;"));
        assertTrue(rejects(StartSymbol.STATEMENTS, "FOR I : 1 TO 10; X1 = 1;"), "CHOL TO");
        assertTrue(rejects(StartSymbol.STATEMENTS, "X1 := 1;"), "jovialc assignment");
        assertTrue(rejects(StartSymbol.STATEMENTS, "IF X1 > = 1; X1 = 1;"), "blank inside >=");
        assertTrue(rejects(StartSymbol.STATEMENTS, "X1 = 1; ITEM Y1 U;"), "declaration after statement");
    }

    @Test
    void severalErrorsAreReportedWithTheirLines() {
        assertEquals(List.of(1, 3), errorLines(StartSymbol.STATEMENTS, """
                X1 = = 1;
                Y1 = 2;
                Z1 = 3 +;
                """));
    }

    // ---------------------------------------------------------------- subroutines and modules (1, 3)

    @Test
    void subroutineDeclarationOrDefinition() {
        ParseResult r = ok(StartSymbol.DECLARATIONS, """
                PROC RETRIEVE(CODE:VALUE);
                   BEGIN
                   ITEM CODE U;
                   ITEM VALUE F;
                   END
                PROC RETRIEVE2(CODE:VALUE);
                   BEGIN
                   ITEM CODE U;
                   ITEM VALUE F;
                   VALUE = -99999.;
                   END
                PROC FUNC1 REC (BYVAL XX) S 15;
                   FUNC1 = XX;
                """);
        assertInstanceOf(Decl.SubroutineDeclaration.class, r.nodes().get(0));
        assertInstanceOf(Decl.SubroutineDefinition.class, r.nodes().get(1));
        Decl.SubroutineDefinition f = (Decl.SubroutineDefinition) r.nodes().get(2);
        assertEquals("REC", f.heading().attribute());
        assertInstanceOf(TypeDesc.IntegerType.class, f.heading().resultType());
    }

    @Test
    void modules() {
        ParseResult r = ok(StartSymbol.MODULE, """
                START COMPOOL POOL;
                  DEF ITEM SHARED U;
                  CONSTANT ITEM LIMIT U = 10;
                  TYPE COUNTER U 10;
                  DEFINE SIZE "10";
                TERM
                START
                  ITEM LOCAL U;
                  DEF PROC P1;
                    BEGIN
                    LOCAL = 1;
                    END
                TERM
                START
                  ITEM GLOBAL U;
                  PROGRAM MAIN;
                    BEGIN
                    ITEM X1 U;
                    X1 = 1;
                    P2;
                    PROC P2;
                      RETURN;
                    END
                  PROC P3;
                    STOP;
                TERM
                """);
        assertInstanceOf(Module.Compool.class, r.nodes().get(0));
        assertInstanceOf(Module.Procedures.class, r.nodes().get(1));
        Module.MainProgram mp = assertInstanceOf(Module.MainProgram.class, r.nodes().get(2));
        assertEquals(1, mp.body().subroutines().size());
        assertEquals(1, mp.subroutines().size());
    }

    @Test
    void moduleErrors() {
        assertTrue(rejects(StartSymbol.MODULE, "START COMPOOL POOL; ITEM PLAIN U; TERM"),
                "a compool declares no plain items");
        assertTrue(rejects(StartSymbol.MODULE, "START PROGRAM MAIN; X1 = 1;"), "TERM missing");
        assertTrue(rejects(StartSymbol.MODULE, "START T04; X1 := 1; TERM"), "jovialc dialect");
    }

    // ---------------------------------------------------------------- directives (9)

    @Test
    void directivePlacement() {
        ok(StartSymbol.DECLARATIONS, "ITEM X1 U; !LIST; ITEM Y1 U;");
        ok(StartSymbol.STATEMENTS, "CASE X1; BEGIN (1): !TRACE X1; X1 = 2; END");
        assertTrue(rejects(StartSymbol.DECLARATIONS, "ITEM X1 !LIST; U;"));
        ok(StartSymbol.MODULE, "START !COMPOOL ('POOL'); !COMPOOL 'POOL' A1, (B1); ITEM X1 U; TERM",
                new SourceSet.Unit("POOL", "START COMPOOL POOL; DEF ITEM A1 U; TERM"));
        assertTrue(rejects(StartSymbol.MODULE, "START ITEM X1 U; !COMPOOL ('POOL'); TERM",
                new SourceSet.Unit("POOL", "START COMPOOL POOL; TERM")));
        assertTrue(rejects(StartSymbol.DECLARATIONS, "!UNKNOWN;"));
    }

    private static boolean rejects(StartSymbol start, String text, SourceSet.Unit unit) {
        return parse(start, text, unit).hasErrors();
    }

    @Test
    void directiveForms() {
        ParseResult r = ok(StartSymbol.DIRECTIVE, """
                !TRACE (X1 > 0) X1, Y1;
                !INTERFERENCE AA : BB, CC;
                !BASE AA 3;
                !ISBASE AA 4;
                !DROP 3;
                !LINKAGE FORTRAN;
                !REDUCIBLE; !NOLIST; !LIST; !EJECT; !LISTINV; !LISTEXP; !LISTBOTH;
                !LEFTRIGHT; !REARRANGE; !INITIALIZE; !ORDER;
                """);
        assertEquals(17, r.directives().size());
    }

    @Test
    void compoolDefinesAreImported() {
        ParseResult r = ok(StartSymbol.MODULE, """
                START !COMPOOL 'POOL' SIZE;
                ITEM COUNT U SIZE;
                TERM
                """, new SourceSet.Unit("POOL", "START COMPOOL POOL; DEFINE SIZE \"10\"; TERM"));
        Module.Procedures m = (Module.Procedures) r.nodes().getFirst();
        Decl.Item count = (Decl.Item) m.declarations().getFirst();
        assertInstanceOf(Formula.IntegerLiteral.class, ((TypeDesc.IntegerType) count.type()).size());
    }

    @Test
    void aMissingCompoolIsAWarning() {
        ParseResult r = parse(StartSymbol.MODULE, "START !COMPOOL ('NONE'); ITEM X1 U; TERM");
        assertFalse(r.hasErrors());
        assertTrue(r.diagnostics().stream().map(Diagnostic::message).anyMatch(m -> m.contains("NONE")));
    }

    @Test
    void everyNodeHasASpan() {
        ParseResult r = ok(StartSymbol.STATEMENTS, "X1 = Y1 + 1;");
        for (Node n : r.nodes()) {
            assertTrue(n.span().text().startsWith("X1"));
        }
    }
}
