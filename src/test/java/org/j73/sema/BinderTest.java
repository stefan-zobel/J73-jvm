package org.j73.sema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import org.j73.engine.InterpEngine;
import org.j73.parse.FrontEnd;
import org.j73.parse.ParseResult;
import org.j73.sema.bound.BFormula;
import org.j73.sema.bound.BStmt;
import org.j73.spi.SourceSet;
import org.j73.spi.StartSymbol;
import org.j73.testing.TestData;
import org.junit.jupiter.api.Test;

/** The bound tree: names resolved, types and compile-time values determined. */
class BinderTest {

    private static Analysis analyze(StartSymbol start, String text) throws IOException {
        FrontEnd front = new FrontEnd(SourceSet.of("t.jov", text));
        ParseResult r = front.parse(start);
        assertFalse(r.hasErrors(), () -> r.diagnostics().toString());
        Analysis a = InterpEngine.analyze(front, r, TestData.profile("j73-32"));
        assertFalse(a.hasErrors(), () -> a.diagnostics().toString());
        return a;
    }

    private static BFormula source(Analysis a, int statement) {
        return ((BStmt.Assign) a.fragment().statements().get(statement)).source();
    }

    @Test
    void nameWithListIsResolvedByItsDeclaration() throws IOException {
        Analysis a = analyze(StartSymbol.STATEMENTS, """
                TABLE TT(9) U 8;
                TYPE MM S 8;
                ITEM XX S 8;
                PROC FF(AA) S 8;
                  ITEM AA S 8;
                XX = TT(2);
                XX = FF(2);
                XX = MM(TT(1));
                """);
        assertInstanceOf(BFormula.TableRef.class, unwrap(source(a, 0)));
        assertInstanceOf(BFormula.Call.class, unwrap(source(a, 1)));
        BFormula conv = unwrap(source(a, 2));
        assertInstanceOf(BFormula.Convert.class, conv);
        assertEquals("S 8", conv.type().toString());
    }

    private static BFormula unwrap(BFormula b) {
        return b instanceof BFormula.Implicit i ? i.operand() : b;
    }

    @Test
    void constantsAreKnownAtCompileTime() throws IOException {
        Analysis a = analyze(StartSymbol.DECLARATIONS, """
                CONSTANT ITEM NN S = 2;
                ITEM AA U NN * 3;
                TABLE TT(NN : NN + 4) B 2;
                """);
        Symbol.Item aa = (Symbol.Item) a.scope().lookup("AA");
        assertEquals("U 6", aa.type.toString());
        Symbol.Table tt = (Symbol.Table) a.scope().lookup("TT");
        assertEquals(5, tt.shape.entries());
        assertEquals("2:6", tt.shape.dims.getFirst().toString());
    }

    @Test
    void statusConstantsTakeTheTypeOfTheContext() throws IOException {
        Analysis a = analyze(StartSymbol.STATEMENTS, """
                TYPE S1 STATUS (V(RED), V(GREEN));
                TYPE S2 STATUS (V(RED), V(BLUE));
                ITEM I1 S1;
                ITEM I2 S2;
                I1 = V(RED);
                I2 = V(RED);
                """);
        Symbol.Item i1 = (Symbol.Item) a.scope().lookup("I1");
        Symbol.Item i2 = (Symbol.Item) a.scope().lookup("I2");
        assertSame(i1.type, source(a, 0).type());
        assertSame(i2.type, source(a, 1).type());
        assertEquals(new Value.Status("RED", 0), source(a, 0).value());
    }

    @Test
    void realLiteralsTakeTheTypeOfTheContext() throws IOException {
        Analysis a = analyze(StartSymbol.STATEMENTS, """
                ITEM XX A 6, 4;
                ITEM FF F 10;
                XX = 1.3;
                FF = FF * 0.5 + 1.0;
                """);
        assertEquals("A 6,4", source(a, 0).type().toString());
        // 1.3 is truncated with respect to the implemented precision of A 6,4: IMPLFIXEDPRECISION is
        // 31 in j73-32, so 25 fraction bits remain (2.1.1.3)
        assertEquals(new Value.Real(Machine.roundFixed(new java.math.BigDecimal("1.3"), 25, 'T')), source(a, 0).value());
        assertEquals("F 10", source(a, 1).type().toString());
    }

    @Test
    void labelsAndJumpsAreBound() throws IOException {
        Analysis a = analyze(StartSymbol.STATEMENTS, """
                ITEM AA U;
                GOTO LL;
                AA = 1;
                LL: AA = 2;
                """);
        BStmt.Goto g = (BStmt.Goto) a.fragment().statements().get(0);
        BStmt.Assign target = (BStmt.Assign) a.fragment().statements().get(2);
        assertSame(target.labels().getFirst(), g.target());
    }

    @Test
    void tableLayout() throws IOException {
        Analysis a = analyze(StartSymbol.DECLARATIONS, """
                TABLE TRACK (1 : 100) D;
                  BEGIN
                  !ORDER;
                  ITEM DISTANCE U 5;
                  ITEM STATBIT B 3;
                  ITEM ANGLE S 4;
                  END
                """);
        Symbol.Table t = (Symbol.Table) a.scope().lookup("TRACK");
        assertTrue(t.shape.order);
        assertEquals(1, t.shape.wordsPerEntry);
        Symbol.TableItem angle = (Symbol.TableItem) a.scope().lookup("ANGLE");
        assertEquals(0, angle.word);
        assertEquals(8, angle.bit);
        assertEquals(5, angle.bits);
    }

    @Test
    void blockWithOverlay() throws IOException {
        Analysis a = analyze(StartSymbol.DECLARATIONS, """
                BLOCK BB;
                  BEGIN
                  ITEM AA U;
                  ITEM CC U;
                  TABLE TT(3) U;
                  OVERLAY AA : TT;
                  END
                """);
        Symbol.Block bb = (Symbol.Block) a.scope().lookup("BB");
        // CC takes one word; AA (one word) and TT (four words) overlay each other (2.6)
        assertEquals(5, bb.shape.words);
    }
}
