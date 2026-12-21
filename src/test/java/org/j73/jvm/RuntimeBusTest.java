package org.j73.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import org.j73.bus.TestDevices;
import org.j73.engine.InterpEngine;
import org.j73.spi.J73Engine;
import org.j73.spi.Profile;
import org.j73.spi.RunResult;
import org.j73.spi.SourceSet;
import org.j73.testing.TestData;
import org.junit.jupiter.api.Test;

/**
 * The procedures of the supplied compool J73BUS, as docs/runtime-bus.md describes them: programs
 * that open the device LOOP or the test devices give the output that the description of the
 * devices fixes, under the interpreter and compiled, and the compiler declines none of them.
 */
class RuntimeBusTest {

    private static final String HEAD = "START !COMPOOL ('J73IO');\n!COMPOOL ('J73BUS');\n";

    /** LOOP with its window at an absolute address; then each status of BUSOPEN. */
    private static final String LOOP_ABSOLUTE = HEAD + """
            PROGRAM LOOPABS;
              BEGIN
              TABLE BUF (0:6) W 1;
                ITEM WD U 16 POS(0,0);
              OVERLAY POS(61440) : BUF;
              ITEM RUNNING B 1 = TRUE;
              ITEM II S 15;
              IF BUSOPEN('LOOP', 'FRAMES=3', LOC(BUF), 7) <> V(NORM);
                STOP 1;
              FOR II : 1 BY 1 WHILE II <= 3;
                WD(II) = 10 * II;
              WHILE RUNNING;
                BEGIN
                BUSFRAME(: RUNNING);
                PUTI(SYSOUT, WD(0), 3);
                FOR II : 4 BY 1 WHILE II <= 6;
                  PUTI(SYSOUT, WD(II), 5);
                ENDREC(SYSOUT);
                FOR II : 1 BY 1 WHILE II <= 3;
                  WD(II) = WD(II + 3);
                END
              IF BUSOPEN('LOOP', ' ', LOC(BUF), 7) = V(BUSY);
                BEGIN PUTA(SYSOUT, 'busy', 4); ENDREC(SYSOUT); END
              BUSSHUT;
              BUSSHUT;
              IF BUSOPEN('NOPE', ' ', LOC(BUF), 7) = V(NODEV);
                BEGIN PUTA(SYSOUT, 'nodev', 5); ENDREC(SYSOUT); END
              IF BUSOPEN('loop', 'FRAMES=x', LOC(BUF), 7) = V(OPTION);
                BEGIN PUTA(SYSOUT, 'option', 6); ENDREC(SYSOUT); END
              IF BUSOPEN('LOOP', ' ', NULL, 7) = V(WINDOW);
                BEGIN PUTA(SYSOUT, 'window', 6); ENDREC(SYSOUT); END
              IF BUSOPEN('LOOP', ' ', LOC(BUF), 0) = V(WINDOW);
                BEGIN PUTA(SYSOUT, 'empty', 5); ENDREC(SYSOUT); END
              IF BUSOPEN('SENSOR', ' ', LOC(BUF), 3) = V(WINDOW);
                BEGIN PUTA(SYSOUT, 'small', 5); ENDREC(SYSOUT); END
              END
            TERM
            """;

    /** LOOP on 32-bit words with four locations each: a pointer that is not a word is rejected. */
    private static final String LOOP_WORD32 = HEAD + """
            PROGRAM LOOP32;
              BEGIN
              TABLE BUF (0:2) S 31;
              ITEM RUNNING B 1 = TRUE;
              BUF(1) = -2;
              IF BUSOPEN('LOOP', 'FRAMES=2', (* P *)((* S 31 *)(LOC(BUF)) + 1), 3) = V(WINDOW);
                BEGIN PUTA(SYSOUT, 'window', 6); ENDREC(SYSOUT); END
              IF BUSOPEN('LOOP', 'FRAMES=2', LOC(BUF), 3) = V(NORM);
                BEGIN PUTA(SYSOUT, 'open', 4); ENDREC(SYSOUT); END
              WHILE RUNNING;
                BEGIN
                BUSFRAME(: RUNNING);
                PUTI(SYSOUT, BUF(0), 0); PUTX(SYSOUT, 1);
                PUTI(SYSOUT, BUF(2), 0); ENDREC(SYSOUT);
                BUF(1) = BUF(2);
                END
              END
            TERM
            """;

    /** A message format with fields at positions: signed, fixed, bit and unsigned fields. */
    private static final String SENSOR = HEAD + """
            PROGRAM SENSE;
              BEGIN
              TABLE MSG W 4;
                BEGIN
                ITEM TEMP S 15 POS(0,0);
                ITEM GAIN A 7,8 POS(0,1);
                ITEM FLAG B 1 POS(0,2);
                ITEM MODE U 3 POS(1,2);
                ITEM LOW U 4 POS(12,2);
                ITEM CMD S 15 POS(0,3);
                END
              ITEM RUNNING B 1;
              IF BUSOPEN('SENSOR', ' ', LOC(MSG), WORDSIZE(MSG)) <> V(NORM);
                STOP 1;
              PUTI(SYSOUT, TEMP, 0); PUTX(SYSOUT, 1);
              PUTI(SYSOUT, (* S 15 *)(GAIN * 4), 0); PUTX(SYSOUT, 1);
              PUTB(SYSOUT, FLAG, 1, 1); PUTX(SYSOUT, 1);
              PUTI(SYSOUT, MODE, 0); PUTX(SYSOUT, 1);
              PUTI(SYSOUT, LOW, 0);
              ENDREC(SYSOUT);
              CMD = -7;
              BUSFRAME(: RUNNING);
              PUTI(SYSOUT, TEMP, 0);
              ENDREC(SYSOUT);
              END
            TERM
            """;

    /** A program with one call of J73BUS that fails; {@code CALL} is replaced. */
    private static final String FAILING = HEAD + """
            PROGRAM FAILS;
              BEGIN
              TABLE BUF (0:3) U 16;
              ITEM RUNNING B 1;
              ITEM ST BUSSTAT;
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
            assertTrue(r.stderr().startsWith("run-time error at bus.jov:9:"), at + ": " + r.stderr());
            assertTrue(r.stderr().endsWith(": " + message + "\n"), at + ": " + r.stderr());
            assertEquals(results[0].stderr(), r.stderr(), at);
            assertEquals(JvmEngine.RUNTIME_ERROR_STATUS, r.exitStatus(), at);
        }
    }

    @Test
    void loopWithAnAbsoluteWindow() throws Exception {
        expect(LOOP_ABSOLUTE, "mil1750a", """
                  1   11   21   31
                  2   12   22   32
                  3   13   23   33
                busy
                nodev
                option
                window
                empty
                small
                """);
    }

    @Test
    void loopOnThirtyTwoBitWords() throws Exception {
        expect(LOOP_WORD32, "j73-32", """
                window
                open
                1 -1
                2 0
                """);
    }

    @Test
    void fieldsOfAMessageFormat() throws Exception {
        int before = TestDevices.Sensor.CLOSED.get();
        expect(SENSOR, "mil1750a", """
                -3 6 1 2 3
                -14
                """);
        assertEquals(before + ENGINES.size(), TestDevices.Sensor.CLOSED.get(), "the end of each run closes the device");
    }

    @Test
    void runTimeErrors() throws Exception {
        fails("BUSFRAME(: RUNNING)", "BUSFRAME: no device is open");
        fails("ST = BUSOPEN('BROKEN', 'OPEN', LOC(BUF), 4)", "BUSOPEN: the device BROKEN failed: no hardware");
        fails("ST = BUSOPEN('BROKEN', ' ', LOC(BUF), 4); BUSFRAME(: RUNNING)",
                "BUSFRAME: the device BROKEN failed: sensor lost");
    }
}
