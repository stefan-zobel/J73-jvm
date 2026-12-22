package org.j73.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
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
 * The test device TANK (TestDevices.Tank) and the construct case Tank_controller, whose output the
 * construct suite checks: the compiler must not decline the controller, since the suite would
 * otherwise pass with the interpreter alone.
 */
class RuntimeTankTest {

    private static final String HEAD = "START !COMPOOL ('J73IO');\n!COMPOOL ('J73BUS');\n";

    /** Three frames with an illegal valve word: the level falls with the valve closed. */
    private static final String THREE_FRAMES = HEAD + """
            PROGRAM TANK3;
              BEGIN
              TABLE BUS W 80;
                BEGIN
                ITEM FRAME U 16 POS(0,0);
                ITEM COUNT U 16 POS(0,1);
                ITEM CMD1 U 16 POS(0,4);
                ITEM MERR1 B 1 POS(2,7);
                ITEM VALVE S 15 POS(0,10);
                ITEM CMD2 U 16 POS(0,42);
                ITEM LEVEL U 16 POS(0,48);
                END
              ITEM RUNNING B 1 = TRUE;
              IF BUSOPEN('TANK', 'frames = 3', LOC(BUS), WORDSIZE(BUS)) <> V(NORM);
                STOP 1;
              COUNT = 2;
              CMD1 = 4129;                         "RT 2, receive, subaddress 1, one word"
              VALVE = -1;                          "not an opening from 0 to 1"
              CMD2 = 3105;                         "RT 1, transmit, subaddress 1, one word"
              WHILE RUNNING;
                BEGIN
                BUSFRAME(: RUNNING);
                PUTI(SYSOUT, FRAME, 0);
                PUTI(SYSOUT, LEVEL, 5);
                PUTX(SYSOUT, 1);
                PUTB(SYSOUT, MERR1, 1, 1);
                ENDREC(SYSOUT);
                END
              BUSSHUT;
              END
            TERM
            """;

    /** The status of BUSOPEN for the options; {@code SIZE} is replaced. */
    private static final String OPEN = HEAD + """
            PROGRAM TANKOPEN;
              BEGIN
              TABLE BUF (0:79) S SIZE;
              ITEM ST BUSSTAT;
              ST = BUSOPEN('TANK', OPTIONS, LOC(BUF), 80);
              IF ST = V(OPTION);
                PUTA(SYSOUT, 'option', 0);
              ELSE IF ST = V(WINDOW);
                PUTA(SYSOUT, 'window', 0);
              ELSE IF ST = V(NORM);
                PUTA(SYSOUT, 'norm', 0);
              ENDREC(SYSOUT);
              END
            TERM
            """;

    private static final List<J73Engine> ENGINES = List.of(new InterpEngine(), new JvmEngine(), new CutEveryEngine());

    private static void expect(String text, String profileName, String stdout) throws Exception {
        Profile profile = TestData.profile(profileName);
        SourceSet src = SourceSet.of("tank.jov", text);
        JvmEngine.ProgramClass pc = JvmEngine.compileProgram(src, profile);
        assertNotNull(pc.classFile(), "the compiler declines the program: " + pc.diagnostics());
        for (J73Engine engine : ENGINES) {
            RunResult r = engine.run(src, "", List.of(), profile, Duration.ofMinutes(1));
            String at = engine.name();
            assertEquals(RunResult.Outcome.COMPLETED, r.outcome(), at + ": " + r.stderr() + r.diagnostics());
            assertEquals(stdout, r.stdout(), at);
            assertEquals("", r.stderr(), at);
            assertEquals(0, r.exitStatus(), at);
        }
    }

    @Test
    void theControllerIsCompiled() throws Exception {
        String text = Files.readString(TestData.root().resolve("constructs/Tank_controller/src.jov"),
                StandardCharsets.UTF_8);
        JvmEngine.ProgramClass pc = JvmEngine.compileProgram(SourceSet.of("src.jov", text),
                TestData.profile("mil1750a"));
        assertNotNull(pc.classFile(), "the compiler declines the controller: " + pc.diagnostics());
    }

    @Test
    void theLevelFallsWhileTheValveRejectsItsCommand() throws Exception {
        expect(THREE_FRAMES, "mil1750a", """
                1 2048 1
                2 1990 1
                3 1933 1
                """);
    }

    @Test
    void optionsAndWindows() throws Exception {
        expect(OPEN.replace("SIZE", "15").replace("OPTIONS", "'FRAMES=5 FAULT=1,NORESP,2'"), "pm16", "norm\n");
        expect(OPEN.replace("SIZE", "15").replace("OPTIONS", "'LEVEL=1'"), "pm16", "option\n");
        expect(OPEN.replace("SIZE", "15").replace("OPTIONS", "'FAULT=1,LEAK,2'"), "pm16", "option\n");
        expect(OPEN.replace("SIZE", "31").replace("OPTIONS", "'FRAMES=5'"), "j73-32", "window\n");
    }
}
