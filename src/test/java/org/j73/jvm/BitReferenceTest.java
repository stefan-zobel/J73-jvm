package org.j73.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import org.j73.engine.InterpEngine;
import org.j73.spi.J73Engine;
import org.j73.spi.RunResult;
import org.j73.spi.SourceSet;
import org.j73.testing.TestData;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A formal item of type B bound by reference denotes the actual parameter itself (3.3): an
 * assignment to it is visible at once, also if an ABORT or a GOTO ends the invocation. Tables keep
 * bit strings of 1 to 8 bits narrower than longer ones.
 */
class BitReferenceTest {

    private static void check(String profile, String text, String expected) throws IOException {
        SourceSet set = SourceSet.of("bits.jov", text);
        for (J73Engine engine : List.of(new InterpEngine(), new JvmEngine())) {
            RunResult r = engine.run(set, "", List.of(), TestData.profile(profile), Duration.ofMinutes(1));
            String what = engine.getClass().getSimpleName() + " " + profile + " " + r.diagnostics() + "\n" + text;
            assertEquals(RunResult.Outcome.COMPLETED, r.outcome(), what);
            assertEquals(0, r.exitStatus(), what);
            assertEquals(expected, r.stdout().strip().replaceAll("\\s+", " "), what);
        }
    }

    /** N is the size, ACTUAL the actual parameter; all bits of the actual are set by the subroutine. */
    private static final String PROGRAM = """
            START !COMPOOL ('J73IO');
            PROGRAM BITREF;
            BEGIN
              TABLE TT (3);
                BEGIN ITEM BB B $N; ITEM KK S 15; END
              TABLE UU (3) B $N;
              ITEM VV B $N;
              ITEM II S 15 = 2;
              ITEM SEEN S 15 = 0;
              BB(II) = VV;
              UU(II) = VV;
              "visible inside the invocation"
              SETS(:$ACTUAL);
              PUTI(SYSOUT, SEEN, 4);
              SHOW;
              "the value survives an ABORT"
              CLEAR;
              STOPS(:$ACTUAL) ABORT L1;
              PUTI(SYSOUT, 99, 4);
              L1: SHOW;
              "and a GOTO to a formal statement name"
              CLEAR;
              LEAVES(L2 :$ACTUAL);
              PUTI(SYSOUT, 98, 4);
              L2: SHOW;
              "handed on, and used by a nested subroutine"
              CLEAR;
              OUTER(:$ACTUAL);
              SHOW;
              "through a formal subroutine"
              CLEAR;
              FORMAL(SETS :$ACTUAL);
              SHOW;
              ENDREC(SYSOUT);
              PROC SETS(:BYREF XX);
              BEGIN
                ITEM XX B $N;
                XX = NOT XX;
                IF $ACTUAL = XX;
                  SEEN = 1;
              END
              PROC STOPS(:BYREF XX);
              BEGIN
                ITEM XX B $N;
                XX = NOT XX;
                ABORT;
              END
              PROC LEAVES(LL :BYREF XX);
              BEGIN
                LABEL LL;
                ITEM XX B $N;
                XX = NOT XX;
                GOTO LL;
              END
              PROC OUTER(:BYREF XX);
              BEGIN
                ITEM XX B $N;
                INNER;
                SETS(:XX);
                INNER;
                PROC INNER;
                  XX = NOT XX;
              END
              PROC FORMAL(PP :BYREF XX);
              BEGIN
                PROC PP(:BYREF YY);
                  ITEM YY B $N;
                ITEM XX B $N;
                PP(:XX);
              END
              PROC CLEAR;
              BEGIN
                VV = VV XOR VV;
                BB(II) = VV;
                UU(II) = VV;
              END
              PROC SHOW;
              BEGIN
                ITEM JJ S 15;
                JJ = 0;
                FOR I : 0 BY 1 WHILE I < $N;
                  IF (* B 1 *)(BIT($ACTUAL, I, 1));
                    JJ = JJ + 1;
                PUTI(SYSOUT, JJ, 4);
                JJ = 0;
                FOR I : 0 BY 1 WHILE I <= 3;
                  IF I <> II AND ((* B 1 *)(BIT(BB(I), 0, 1)) OR (* B 1 *)(BIT(UU(I), 0, 1)));
                    JJ = 1;
                PUTI(SYSOUT, JJ, 4);
              END
            END
            TERM
            """;

    @ParameterizedTest
    @ValueSource(strings = {"mil1750a", "pm16", "tiny16", "j73-32", "j73-64"})
    void denotesTheActual(String profile) throws IOException {
        for (int n : new int[] {1, 5, 7, 8, 9, 16}) {
            for (String actual : List.of("BB(II)", "UU(II)", "VV")) {
                String all = n + " 0";
                check(profile, PROGRAM.replace("$N", "" + n).replace("$ACTUAL", actual),
                        String.join(" ", "1", all, all, all, all, all));
            }
        }
    }

    /** Automatic and formal data as actual parameters, in a recursive subroutine. */
    @ParameterizedTest
    @ValueSource(strings = {"mil1750a", "j73-32", "j73-64"})
    void automaticData(String profile) throws IOException {
        for (int n : new int[] {1, 8, 9}) {
            for (String actual : List.of("AA(NN)", "WW", "FF(NN)", "GG")) {
                check(profile, """
                        START !COMPOOL ('J73IO');
                        PROGRAM AUTOS;
                        BEGIN
                          TABLE TT (3) B $N;
                          ITEM ZZ B $N;
                          DOWN(3 : TT, ZZ);
                          ENDREC(SYSOUT);
                          PROC DOWN REC(NN : FF, GG);
                          BEGIN
                            ITEM NN S 15;
                            TABLE FF (3) B $N;
                            ITEM GG B $N;
                            TABLE AA (3) B $N;
                            ITEM WW B $N;
                            WW = ZZ;
                            AA(NN) = ZZ;
                            FLIP(:$ACTUAL) ABORT L1;
                            L1: IF (* B 1 *)(BIT($ACTUAL, $N - 1, 1));
                              PUTI(SYSOUT, NN, 3);
                            IF NN > 0;
                              DOWN(NN - 1 : FF, GG);
                          END
                          PROC FLIP(:BYREF XX);
                          BEGIN
                            ITEM XX B $N;
                            XX = NOT XX;
                            ABORT;
                          END
                        END
                        TERM
                        """.replace("$N", "" + n).replace("$ACTUAL", actual),
                        actual.equals("GG") ? "3 1" : "3 2 1 0");
            }
        }
    }

    /** A subroutine body without a statement that needs code. */
    @ParameterizedTest
    @ValueSource(strings = {"mil1750a", "pm16", "tiny16", "j73-32", "j73-64"})
    void emptyBodies(String profile) throws IOException {
        for (String body : List.of("BEGIN L9: ; END", "BEGIN L8: ; L9: ; END", "GOTO L9; L9: ;",
                "IF TRUE; ;", "IF FALSE; ; ELSE ;", "CASE 1; BEGIN (DEFAULT): ; (1): ; END")) {
            for (String[] head : new String[][] {{"", ""}, {" REC", ""}, {" RENT", ""}, {"(LL)", "LABEL LL;"},
                {"(PP)", "PROC PP; BEGIN END"}, {" REC(LL)", "LABEL LL;"}, {" REC(PP)", "PROC PP; BEGIN END"}}) {
                String actual = head[1].startsWith("LABEL") ? "(L1)" : head[1].isEmpty() ? "" : "(OTHER)";
                check(profile, """
                        START !COMPOOL ('J73IO');
                        PROGRAM HOLLOW;
                        BEGIN
                          EMPTY$ACTUAL;
                          EMPTY$ACTUAL;
                          PUTI(SYSOUT, 1, 3);
                          L1: PUTI(SYSOUT, 2, 3);
                          ENDREC(SYSOUT);
                          PROC EMPTY$HEAD;
                          BEGIN
                            $DECL
                            $BODY
                          END
                          PROC OTHER;
                            PUTI(SYSOUT, 3, 3);
                        END
                        TERM
                        """.replace("$ACTUAL", actual).replace("$HEAD", head[0]).replace("$DECL", head[1])
                        .replace("$BODY", body), "1 2");
            }
        }
    }
}
