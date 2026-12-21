package org.j73.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import org.j73.engine.InterpEngine;
import org.j73.spi.J73Engine;
import org.j73.spi.Profile;
import org.j73.spi.RunResult;
import org.j73.spi.SourceSet;
import org.j73.testing.TestData;
import org.junit.jupiter.api.Test;

/**
 * J73 programs as bus controllers of the supplied device MIL1553 (docs/bus-mil1553.md): they give
 * the output that the description of the bus fixes, under the interpreter and compiled, and the
 * compiler declines none of them.
 */
class RuntimeMil1553Test {

    private static final String HEAD = "START !COMPOOL ('J73IO');\n!COMPOOL ('J73BUS');\n";

    /** The example of docs/bus-mil1553.md: a window at an absolute address, four messages. */
    private static final String MISSION = HEAD + """
            PROGRAM MISSION;
              BEGIN
              TABLE HDR W 4;
                BEGIN
                ITEM FRAME U 16 POS(0,0);         "frame number"
                ITEM COUNT U 16 POS(0,1);         "number of blocks"
                ITEM BUSTIME U 16 POS(0,2);       "microseconds of the last frame"
                ITEM ERRS U 16 POS(0,3);          "blocks with errors"
                END
              TABLE MSG (1:4) W 38;
                BEGIN
                ITEM RTA U 5 POS(0,0);            "command word 1"
                ITEM TR B 1 POS(5,0);
                ITEM SA U 5 POS(6,0);
                ITEM WC U 5 POS(11,0);
                ITEM CMD2 U 16 POS(0,1);          "command word 2"
                ITEM RTRT B 1 POS(0,2);           "control word"
                ITEM SKIP B 1 POS(1,2);
                ITEM DONE B 1 POS(0,3);           "block status"
                ITEM NORESP B 1 POS(1,3);
                ITEM MERR B 1 POS(2,3);
                ITEM FLAG B 1 POS(3,3);
                ITEM STAT1 U 16 POS(0,4);         "status words"
                ITEM STAT2 U 16 POS(0,5);
                ITEM D1 S 15 POS(0,6);            "data words"
                ITEM D2 S 15 POS(0,7);
                END
              OVERLAY POS(61440) : HDR, MSG;
              ITEM RUNNING B 1 = TRUE;
              ITEM KK S 15 = 0;
              IF BUSOPEN('MIL1553', 'RT=5,6 FRAMES=3 FAULT=6,NORESP,2,2', LOC(HDR),
                         WORDSIZE(HDR) + WORDSIZE(MSG)) <> V(NORM);
                STOP 1;
              COUNT = 4;
              RTA(1) = 5; TR(1) = FALSE; SA(1) = 3; WC(1) = 2;    "two words to RT 5"
              RTA(2) = 5; TR(2) = TRUE;  SA(2) = 3; WC(2) = 2;    "and back"
              RTA(3) = 31; TR(3) = FALSE; SA(3) = 4; WC(3) = 1;   "broadcast"
              RTA(4) = 6; TR(4) = TRUE;  SA(4) = 0; WC(4) = 2;    "transmit status word"
              WHILE RUNNING;
                BEGIN
                KK = KK + 1;
                D1(1) = KK * 100;
                D2(1) = -KK;
                BUSFRAME(: RUNNING);
                PUTI(SYSOUT, FRAME, 2);
                PUTI(SYSOUT, BUSTIME, 5);
                PUTI(SYSOUT, ERRS, 2);
                PUTI(SYSOUT, D1(2), 5);
                PUTI(SYSOUT, D2(2), 4);
                PUTX(SYSOUT, 1);
                PUTB(SYSOUT, NORESP(4), 1, 1);
                PUTI(SYSOUT, STAT1(4), 7);
                ENDREC(SYSOUT);
                END
              BUSSHUT;
              END
            TERM
            """;

    /** An RT to RT transfer in an ordinary table, with a message error injected in frame 2. */
    private static final String RT_TO_RT = HEAD + """
            PROGRAM RTTORT;
              BEGIN
              TABLE BUS W 42;
                BEGIN
                ITEM COUNT U 16 POS(0,1);
                ITEM ERRS U 16 POS(0,3);
                ITEM RTA U 5 POS(0,4);
                ITEM TR B 1 POS(5,4);
                ITEM SA U 5 POS(6,4);
                ITEM WC U 5 POS(11,4);
                ITEM CMD2 U 16 POS(0,5);
                ITEM RTRT B 1 POS(0,6);
                ITEM MERR B 1 POS(2,7);
                ITEM STAT1 U 16 POS(0,8);
                ITEM STAT2 U 16 POS(0,9);
                END
              ITEM RUNNING B 1 = TRUE;
              IF BUSOPEN('mil1553', 'RT=5,6 FRAMES=2 FAULT=5,MERR,2', LOC(BUS), WORDSIZE(BUS)) <> V(NORM);
                STOP 1;
              COUNT = 1;
              RTA = 5; TR = FALSE; SA = 1; WC = 1;
              CMD2 = 13345;                        "RT 6, transmit, subaddress 1, one word"
              RTRT = TRUE;
              WHILE RUNNING;
                BEGIN
                BUSFRAME(: RUNNING);
                PUTB(SYSOUT, MERR, 1, 1);
                PUTI(SYSOUT, STAT1, 6);
                PUTI(SYSOUT, STAT2, 6);
                PUTI(SYSOUT, ERRS, 2);
                ENDREC(SYSOUT);
                END
              END
            TERM
            """;

    /** Words of 32 bits are not words of the bus. */
    private static final String WORD32 = HEAD + """
            PROGRAM BUS32;
              BEGIN
              TABLE BUF (0:41) S 31;
              IF BUSOPEN('MIL1553', ' ', LOC(BUF), 42) = V(WINDOW);
                BEGIN PUTA(SYSOUT, 'window', 6); ENDREC(SYSOUT); END
              END
            TERM
            """;

    /** A program with an error in its message list; {@code CALL} is replaced. */
    private static final String FAILING = HEAD + """
            PROGRAM FAILS;
              BEGIN
              TABLE BUF (0:41) W 1;
                ITEM WD U 16 POS(0,0);
              ITEM RUNNING B 1;
              ITEM ST BUSSTAT;
              ST = BUSOPEN('MIL1553', 'RT=1', LOC(BUF), 42);
              PUTA(SYSOUT, 'before', 6); ENDREC(SYSOUT);
              CALL;
              PUTA(SYSOUT, 'after', 5); ENDREC(SYSOUT);
              END
            TERM
            """;

    private static final List<J73Engine> ENGINES = List.of(new InterpEngine(), new JvmEngine(), new CutEveryEngine());

    private static RunResult[] runAll(String text, String profileName) throws Exception {
        Profile profile = TestData.profile(profileName);
        SourceSet src = SourceSet.of("bus.jov", text);
        JvmEngine.ProgramClass pc = JvmEngine.compileProgram(src, profile);
        assertNotNull(pc.classFile(), "the compiler declines the program: " + pc.diagnostics());
        RunResult[] results = new RunResult[ENGINES.size()];
        for (int i = 0; i < ENGINES.size(); i++) {
            results[i] = ENGINES.get(i).run(src, "", List.of(), profile, Duration.ofMinutes(1));
        }
        return results;
    }

    private static void expect(String text, String profileName, String stdout) throws Exception {
        RunResult[] results = runAll(text, profileName);
        for (int i = 0; i < results.length; i++) {
            RunResult r = results[i];
            String at = ENGINES.get(i).name();
            assertEquals(RunResult.Outcome.COMPLETED, r.outcome(), at + ": " + r.stderr() + r.diagnostics());
            assertEquals(stdout, r.stdout(), at);
            assertEquals("", r.stderr(), at);
            assertEquals(0, r.exitStatus(), at);
        }
    }

    private static void fails(String call, String message) throws Exception {
        RunResult[] results = runAll(FAILING.replace("CALL", call), "mil1750a");
        for (int i = 0; i < results.length; i++) {
            RunResult r = results[i];
            String at = ENGINES.get(i).name();
            assertEquals(RunResult.Outcome.COMPLETED, r.outcome(), at + ": " + r.stderr() + r.diagnostics());
            assertEquals("before\n", r.stdout(), at);
            assertTrue(r.stderr().startsWith("run-time error at bus.jov:11:"), at + ": " + r.stderr());
            assertTrue(r.stderr().endsWith(": " + message + "\n"), at + ": " + r.stderr());
            assertEquals(results[0].stderr(), r.stderr(), at);
            assertEquals(JvmEngine.RUNTIME_ERROR_STATUS, r.exitStatus(), at);
        }
    }

    @Test
    void missionComputer() throws Exception {
        expect(MISSION, "mil1750a", """
                 1  280 0  100  -1 0  12304
                 2  266 1  200  -2 1      0
                 3  280 0  300  -3 0  12304
                """);
    }

    @Test
    void terminalToTerminalWithAFault() throws Exception {
        expect(RT_TO_RT, "pm16", """
                0 10240 12288 0
                1 11264 12288 1
                """);
    }

    @Test
    void thirtyTwoBitWordsAreRejected() throws Exception {
        expect(WORD32, "j73-32", "window\n");
    }

    @Test
    void errorsInTheMessageList() throws Exception {
        fails("WD(1) = 2; BUSFRAME(: RUNNING)",
                "BUSFRAME: the device MIL1553 failed: the window of 42 words has room for 1 block, not 2");
        fails("WD(1) = 1; WD(6) = 16; BUSFRAME(: RUNNING)",
                "BUSFRAME: the device MIL1553 failed: block 1: bits 2 to 15 of the control word must be zero");
    }
}
