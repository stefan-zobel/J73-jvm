package org.j73.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import org.j73.engine.InterpEngine;
import org.j73.spi.RunResult;
import org.j73.spi.SourceSet;
import org.j73.testing.TestData;
import org.junit.jupiter.api.Test;

/** Programs that exercise the execution of statements, subroutines and storage. */
class InterpreterTest {

    private static RunResult run(String profile, String body) throws IOException {
        String text = "START !COMPOOL ('J73IO');\nPROGRAM TEST;\nBEGIN\n" + body + "\nEND\nTERM\n";
        return new InterpEngine().run(SourceSet.of("t.jov", text), "", List.of(), TestData.profile(profile),
                Duration.ofSeconds(20));
    }

    private static void expect(String body, String stdout) throws IOException {
        for (String profile : List.of("j73-32", "mil1750a")) {
            RunResult r = run(profile, body);
            assertEquals(RunResult.Outcome.COMPLETED, r.outcome(), profile + ": " + r.diagnostics() + r.stderr());
            assertEquals("", r.stderr(), profile);
            assertEquals(stdout, r.stdout(), profile);
        }
    }

    @Test
    void recursionWithAutomaticData() throws IOException {
        expect("""
                PUTI(SYSOUT, FACT(10), 0); ENDREC(SYSOUT);
                PROC FACT REC (NN) S 31;
                  BEGIN
                  ITEM NN S 15;
                  ITEM LOCAL S 31;
                  IF NN <= 1;
                    FACT = 1;
                  ELSE
                    BEGIN
                    LOCAL = NN;
                    FACT = LOCAL * FACT(NN - 1);
                    END
                  END
                """, "3628800\n");
    }

    @Test
    void parameterBindings() throws IOException {
        // BYREF sees the change of the global at once; value-result copies back on return (3.3)
        expect("""
                ITEM GG S 15 = 1;
                ITEM RR S 15;
                BYREFP(GG); PUTI(SYSOUT, RR, 0); ENDREC(SYSOUT);
                GG = 1;
                VALRES(: GG); PUTI(SYSOUT, GG, 0); PUTI(SYSOUT, RR, 4); ENDREC(SYSOUT);
                PROC BYREFP(BYREF XX);
                  BEGIN
                  ITEM XX S 15;
                  GG = 5;
                  RR = XX;
                  END
                PROC VALRES(: YY);
                  BEGIN
                  ITEM YY S 15;
                  YY = 7;
                  RR = GG;
                  END
                """, "5\n7   1\n");
    }

    @Test
    void abortPhraseAndStop() throws IOException {
        expect("""
                ITEM NN S 15 = 0;
                DEEP(3) ABORT CAUGHT;
                PUTA(SYSOUT, 'not reached', 0); ENDREC(SYSOUT);
                CAUGHT: PUTA(SYSOUT, 'caught', 0); PUTI(SYSOUT, NN, 2); ENDREC(SYSOUT);
                PROC DEEP REC (KK);
                  BEGIN
                  ITEM KK S 15;
                  NN = NN + 1;
                  IF KK = 0;
                    ABORT;
                  DEEP(KK - 1);
                  END
                """, "caught 4\n");
        RunResult r = run("j73-32", "STOP 3;");
        assertEquals(3, r.exitStatus());
        RunResult a = run("j73-32", "ABORT;");
        assertEquals(1, a.exitStatus());
        assertTrue(a.stderr().contains("4.10"), a.stderr());
    }

    @Test
    void formalStatementNamesAndSubroutines() throws IOException {
        expect("""
                ITEM SUM S 31 = 0;
                APPLY(TWICE, 21);
                PUTI(SYSOUT, SUM, 0); ENDREC(SYSOUT);
                JUMPER(OUT);
                PUTA(SYSOUT, 'not reached', 0); ENDREC(SYSOUT);
                OUT: PUTA(SYSOUT, 'out', 0); ENDREC(SYSOUT);
                PROC APPLY(FF, VV);
                  BEGIN
                  ITEM VV S 15;
                  PROC FF(AA);
                    ITEM AA S 15;
                  FF(VV);
                  END
                PROC TWICE(AA);
                  BEGIN
                  ITEM AA S 15;
                  SUM = SUM + 2 * AA;
                  END
                PROC JUMPER(LL);
                  BEGIN
                  LABEL LL;
                  GOTO LL;
                  END
                """, "42\nout\n");
    }

    @Test
    void nestedSubroutinesSeeEnclosingData() throws IOException {
        expect("""
                PUTI(SYSOUT, OUTER(5), 0); ENDREC(SYSOUT);
                PROC OUTER(NN) S 15;
                  BEGIN
                  ITEM NN S 15;
                  ITEM ACC S 15;
                  ACC = 0;
                  FOR I : 1 BY 1 WHILE I <= NN;
                    ADD(I);
                  OUTER = ACC;
                  PROC ADD(VV);
                    BEGIN
                    ITEM VV S 15;
                    ACC = ACC + VV;
                    END
                  END
                """, "15\n");
    }

    @Test
    void byrefOutputThroughTemporary() throws IOException {
        // a substring cannot be passed by reference: BYREF passes it through a temporary (3.3)
        expect("""
                ITEM HAY C 12 = 'straw needle';
                OOZE(: BYTE(HAY, 6, 6));
                PUTA(SYSOUT, HAY, 0); ENDREC(SYSOUT);
                PROC OOZE(: BYREF NN);
                  BEGIN
                  ITEM NN C 6;
                  BYTE(NN, 1, 2) = 'oo';
                  END
                """, "straw noodle\n");
    }

    @Test
    void boundsOfStarDimensionFormal() throws IOException {
        // a formal table with * dimensions: LBOUND 0, UBOUND NN-1 (6.3.9), NENT (6.3.12)
        expect("""
                TABLE GRID (1:3, 2:6) U 8;
                SHOW(GRID);
                PROC SHOW(TT);
                  BEGIN
                  TABLE TT (*, *) U 8;
                  PUTI(SYSOUT, NENT(TT), 0); PUTI(SYSOUT, LBOUND(TT, 1), 2);
                  PUTI(SYSOUT, UBOUND(TT, 0), 2); PUTI(SYSOUT, UBOUND(TT, 1), 2); ENDREC(SYSOUT);
                  END
                """, "15 0 2 4\n");
    }

    @Test
    void valueResultOutputTable() throws IOException {
        // BYVAL output table: value-result binding copies the actual in and back out (3.3)
        expect("""
                TABLE DATA (1:3) S 15 = 4, 9, 2;
                SHIFTDOWN(: DATA);
                PUTI(SYSOUT, DATA(1), 0); PUTI(SYSOUT, DATA(2), 2); PUTI(SYSOUT, DATA(3), 2);
                ENDREC(SYSOUT);
                PROC SHIFTDOWN(: BYVAL TT);
                  BEGIN
                  TABLE TT (1:3) S 15;
                  FOR I : 1 BY 1 WHILE I <= 3;
                    TT(I) = TT(I) - 2;
                  END
                """, "2 7 0\n");
    }

    @Test
    void overlayAndRep() throws IOException {
        // the two items share their storage (2.6); REP shows the representation (7.0)
        expect("""
                ITEM WW U 16;
                ITEM CC C 2;
                OVERLAY WW : CC;
                CC = 'AB';
                PUTB(SYSOUT, REP(CC), 4, 0); ENDREC(SYSOUT);
                REP(CC) = 3B'0000';
                PUTB(SYSOUT, REP(CC), 4, 0); ENDREC(SYSOUT);
                """, "4142\n0\n");
    }

    @Test
    void blocksWithOverlays() throws IOException {
        expect("""
                BLOCK BB;
                  BEGIN
                  ITEM HH U 8;
                  ITEM LL U 8;
                  ITEM PP B 16;
                  ITEM QQ C 2;
                  OVERLAY PP : QQ;
                  END
                HH = 1; LL = 2; QQ = 'Z';
                PUTI(SYSOUT, HH, 0); PUTI(SYSOUT, LL, 2); PUTA(SYSOUT, QQ, 3);
                PUTB(SYSOUT, PP, 4, 0); ENDREC(SYSOUT);
                """, "1 2Z  5A20\n");
    }

    @Test
    void tablesOfEveryStructure() throws IOException {
        expect("""
                TABLE SER (1:3);
                  BEGIN
                  ITEM AA S 15;
                  ITEM BB C 3;
                  END
                TABLE PAR (0:2) PARALLEL;
                  BEGIN
                  ITEM XX U 8;
                  ITEM YY U 8;
                  END
                TABLE TIG (0:9) T 4;
                  ITEM NIB U 4;
                FOR I : 1 BY 1 WHILE I <= 3;
                  BEGIN
                  AA(I) = I * 10;
                  BB(I) = BYTE('ABCDEF', I, 3);
                  END
                FOR J : 0 BY 1 WHILE J <= 2;
                  BEGIN
                  XX(J) = J;
                  YY(J) = J + 100;
                  END
                FOR K : 0 BY 1 WHILE K <= 9;
                  NIB(K) = K + 5;
                PUTI(SYSOUT, AA(2), 0); PUTA(SYSOUT, BB(3), 4);
                PUTI(SYSOUT, XX(2), 3); PUTI(SYSOUT, YY(1), 4);
                PUTI(SYSOUT, NIB(9), 3); ENDREC(SYSOUT);
                """, "20DEF   2 101 14\n");
    }

    @Test
    void pointersAndDereference() throws IOException {
        expect("""
                TYPE NODE TABLE;
                  BEGIN
                  ITEM VAL S 15;
                  ITEM LINK P NODE;
                  END
                TABLE POOL (1:3) NODE;
                ITEM HEAD P NODE;
                ITEM CUR P NODE;
                FOR I : 1 BY 1 WHILE I <= 3;
                  BEGIN
                  POOL(I) = POOL(I);
                  END
                HEAD = NULL;
                FOR I : 1 BY 1 WHILE I <= 3;
                  BEGIN
                  CUR = LOC(POOL(I));
                  VAL @ CUR = I * 11;
                  LINK @ CUR = HEAD;
                  HEAD = CUR;
                  END
                CUR = HEAD;
                WHILE CUR <> NULL;
                  BEGIN
                  PUTI(SYSOUT, VAL @ CUR, 3);
                  CUR = LINK @ CUR;
                  END
                ENDREC(SYSOUT);
                """, " 33 22 11\n");
    }

    @Test
    void caseFallthruAndStatusNext() throws IOException {
        expect("""
                TYPE COLOR STATUS (V(RED), V(GREEN), V(BLUE));
                ITEM CC COLOR;
                ITEM NN S 15;
                FOR CC : V(RED) THEN NEXT(CC, 1) WHILE CC <> V(BLUE);
                  BEGIN
                  NN = 0;
                  CASE CC;
                    BEGIN
                    (V(RED)): NN = NN + 1; FALLTHRU
                    (V(GREEN)): NN = NN + 10;
                    (DEFAULT): NN = 100;
                    END
                  PUTI(SYSOUT, NN, 4);
                  END
                ENDREC(SYSOUT);
                """, "  11  10\n");
    }

    @Test
    void bitAndBytePseudoVariables() throws IOException {
        expect("""
                ITEM BB B 8 = 4B'00';
                ITEM SS C 5 = 'HELLO';
                BIT(BB, 0, 4) = 4B'A';
                BYTE(SS, 1, 3) = 'IPP';
                PUTB(SYSOUT, BB, 4, 0); PUTA(SYSOUT, SS, 6); ENDREC(SYSOUT);
                """, "A0HIPPO \n");
    }

    @Test
    void byteFunctionOnVariables() throws IOException {
        // BYTE of an item, a table item and a dereferenced item: the substring, left-justified and
        // padded with blanks to the size of the operand (6.3.4); a character item is stored padded
        expect("""
                TYPE WORD C 6;
                ITEM SS C 5 = 'HELLO';
                TABLE TT (1:2) C 4 = 'ABCD', 'WXYZ';
                ITEM WW WORD;
                ITEM PP P WORD;
                WW = 'JOV';
                PP = LOC(WW);
                PUTA(SYSOUT, '[', 1); PUTA(SYSOUT, BYTE(SS, 1, 3), 6); PUTA(SYSOUT, ']', 1);
                PUTA(SYSOUT, '[', 1); PUTA(SYSOUT, BYTE(TT(2), 2, 2), 5); PUTA(SYSOUT, ']', 1);
                PUTA(SYSOUT, '[', 1); PUTA(SYSOUT, BYTE(@ PP, 0, 2), 7); PUTA(SYSOUT, ']', 1);
                PUTA(SYSOUT, '[', 1); PUTA(SYSOUT, WW, 7); PUTA(SYSOUT, ']', 1);
                IF BYTE(SS, 4, 1) = 'O';
                  PUTA(SYSOUT, ' eq', 3);
                ENDREC(SYSOUT);
                """, "[ELL   ][YZ   ][JO     ][JOV    ] eq\n");
    }

    @Test
    void runTimeConstraintStopsTheProgram() throws IOException {
        RunResult r = run("j73-32", """
                TABLE TT (1:3);
                  ITEM EE S 15;
                ITEM II S 15 = 4;
                EE(II) = 1;
                """);
        assertEquals(Execution.RUNTIME_ERROR_STATUS, r.exitStatus());
        assertTrue(r.stderr().contains("6.1"), r.stderr());
        assertTrue(r.stderr().contains("t.jov:"), r.stderr());
    }

    @Test
    void initializeDirectivePresetsStaticDataToZeroBits() throws IOException {
        // uninitialized data are undefined (2.1); the fill mode makes that visible, and
        // !INITIALIZE presets the STATIC data without presets to all zero bits (9.10)
        String body = """
                %s
                ITEM CNT S 15;
                TABLE TAB (1:3) S 15;
                ITEM LIM S 15 = 7;
                BLOCK GROUP;
                  BEGIN
                  ITEM FLAGS U 8;
                  ITEM BASE U 8 = 3;
                  END
                PUTI(SYSOUT, CNT, 0); PUTI(SYSOUT, TAB(2), 2); PUTI(SYSOUT, LIM, 2);
                PUTI(SYSOUT, FLAGS, 2); PUTI(SYSOUT, BASE, 2); ENDREC(SYSOUT);
                """;
        String old = System.getProperty(Execution.FILL_PROPERTY);
        System.setProperty(Execution.FILL_PROPERTY, "12345");
        try {
            expect(body.formatted("!INITIALIZE;"), "0 0 7 0 3\n");
            RunResult r = run("j73-32", body.formatted(""));
            assertTrue(!r.stdout().equals("0 0 7 0 3\n"), "the fill mode left the data zero: " + r.stdout());
        } finally {
            if (old == null) {
                System.clearProperty(Execution.FILL_PROPERTY);
            } else {
                System.setProperty(Execution.FILL_PROPERTY, old);
            }
        }
    }

    @Test
    void valueResultCopiesAnUndefinedActualParameterAsItIs() throws IOException {
        // value-result binding assigns the actual parameter to the formal on entry (3.3); an
        // undefined actual (2.1) whose bits are no floating value must not stop the program
        String body = """
                ITEM SLOPE F;
                ITEM LEVEL S 15;
                SETBOTH(: SLOPE, LEVEL);
                PUTF(SYSOUT, SLOPE, 6, 2); PUTI(SYSOUT, LEVEL, 3); ENDREC(SYSOUT);
                PROC SETBOTH(: OUTF, OUTI);
                  BEGIN
                  ITEM OUTF F;
                  ITEM OUTI S 15;
                  OUTF = 2.5;
                  OUTI = 7;
                  END
                """;
        String old = System.getProperty(Execution.FILL_PROPERTY);
        System.setProperty(Execution.FILL_PROPERTY, "ones");
        try {
            expect(body, "  2.50  7\n");
        } finally {
            if (old == null) {
                System.clearProperty(Execution.FILL_PROPERTY);
            } else {
                System.setProperty(Execution.FILL_PROPERTY, old);
            }
        }
    }
}
