package org.j73.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import org.j73.engine.InterpEngine;
import org.j73.spi.Profile;
import org.j73.spi.RunResult;
import org.j73.spi.SourceSet;
import org.j73.testing.TestData;
import org.junit.jupiter.api.Test;

/**
 * Programs whose bodies are far beyond the limits of a JVM method (64 KiB) and of what HotSpot
 * compiles (8000 bytes): the compiler cuts them into methods, and they behave as in the interpreter.
 * Subroutine bodies are not cut; one above 8000 bytes gives a warning.
 */
class MethodSizeTest {

    private static final String HEAD = "START !COMPOOL ('J73IO');\nPROGRAM BIG;\nBEGIN\n";
    private static final String TAIL = "END\nTERM\n";

    private static void same(String program) throws Exception {
        Profile profile = TestData.profile("j73-32");
        SourceSet src = SourceSet.of("big.jov", program);
        RunResult expected = new InterpEngine().run(src, "", List.of(), profile, Duration.ofMinutes(2));
        RunResult actual = new JvmEngine().run(src, "", List.of(), profile, Duration.ofMinutes(2));
        assertEquals(RunResult.Outcome.COMPLETED, expected.outcome(), expected.stderr() + expected.diagnostics());
        assertEquals(expected.outcome(), actual.outcome(), actual.stderr() + actual.diagnostics());
        assertEquals(expected.stdout(), actual.stdout());
        assertEquals(expected.stderr(), actual.stderr());
        assertEquals(expected.exitStatus(), actual.exitStatus());
    }

    private static void print(StringBuilder sb, String item) {
        sb.append("PUTI(SYSOUT, ").append(item).append(", 0); ENDREC(SYSOUT);\n");
    }

    @Test
    void longBody() throws Exception {
        StringBuilder sb = new StringBuilder(HEAD);
        sb.append("ITEM XX S 31 = 0;\nITEM YY S 31 = 0;\n");
        for (int k = 1; k <= 5000; k++) {
            sb.append("XX = XX + ").append(k % 97).append(";\n");
            if (k % 7 == 0) {
                sb.append("YY = YY + XX / 3;\n");
            }
            if (k % 1000 == 0) {
                print(sb, "XX");
                print(sb, "YY");
            }
        }
        sb.append(TAIL);
        same(sb.toString());
    }

    @Test
    void longLoopBody() throws Exception {
        StringBuilder sb = new StringBuilder(HEAD);
        sb.append("ITEM XX S 31 = 0;\nITEM TT S 31 = 0;\n");
        sb.append("FOR I : 1 BY 1 WHILE I <= 4;\n  BEGIN\n");
        for (int k = 1; k <= 3000; k++) {
            sb.append("  XX = XX + I * ").append(k % 13).append(";\n");
            if (k == 2900) {
                sb.append("  IF I = 3;\n    EXIT;\n");
            }
        }
        sb.append("  TT = TT + 1;\n  END\n");
        print(sb, "XX");
        print(sb, "TT");
        sb.append(TAIL);
        same(sb.toString());
    }

    @Test
    void jumpsAcrossTheBody() throws Exception {
        StringBuilder sb = new StringBuilder(HEAD);
        sb.append("ITEM XX S 31 = 0;\nITEM NN S 31 = 0;\n");
        sb.append("AGAIN: NN = NN + 1;\n");
        for (int k = 1; k <= 4000; k++) {
            sb.append("XX = XX + ").append(k % 11).append(";\n");
            if (k == 1500) {
                sb.append("IF NN = 2;\n  GOTO LATER;\n");
            }
            if (k == 3000) {
                sb.append("LATER: XX = XX - 1;\n");
            }
        }
        sb.append("IF NN < 3;\n  GOTO AGAIN;\n");
        print(sb, "XX");
        sb.append("IF XX > 0;\n  STOP 3;\n");
        print(sb, "NN");
        sb.append(TAIL);
        same(sb.toString());
    }

    @Test
    void cutsKeepMethodsSmall() throws Exception {
        StringBuilder sb = new StringBuilder(HEAD);
        sb.append("ITEM XX S 31 = 0;\n");
        for (int k = 1; k <= 3000; k++) {
            sb.append("XX = XX + ").append(k % 5).append(";\n");
        }
        print(sb, "XX");
        sb.append(TAIL);
        var front = new org.j73.parse.FrontEnd(SourceSet.of("big.jov", sb.toString()));
        var parsed = front.parse(org.j73.spi.StartSymbol.MODULE);
        Profile profile = TestData.profile("j73-32");
        var analysis = InterpEngine.analyze(front, parsed, profile);
        JvmEngine.Compiled c = JvmEngine.compile(analysis, profile, false);
        assertTrue(c.classFile() != null, c.unsupported());
        int largest = JvmEngine.largestMethod(c.classFile());
        assertTrue(largest <= Cuts.BUDGET, "largest method " + largest);
    }

    @Test
    void largeSubroutineIsReported() throws Exception {
        // a subroutine body is not cut: beyond 8000 bytes HotSpot leaves it to its interpreter
        StringBuilder sb = new StringBuilder(HEAD);
        sb.append("ITEM XX S 31 = 0;\nLONGSUM;\n");
        print(sb, "XX");
        sb.append("PROC LONGSUM;\nBEGIN\n");
        for (int k = 1; k <= 1500; k++) {
            sb.append("XX = XX + ").append(k % 97).append(";\n");
        }
        sb.append("END\n").append(TAIL);
        same(sb.toString());
        JvmEngine.ProgramClass c = JvmEngine.compileProgram(SourceSet.of("big.jov", sb.toString()),
                TestData.profile("j73-32"));
        assertTrue(c.classFile() != null, c.diagnostics().toString());
        assertEquals(1, c.diagnostics().size(), c.diagnostics().toString());
        String warning = c.diagnostics().get(0).toString();
        assertTrue(warning.startsWith("warning: subroutine LONGSUM compiles to a method of "), warning);
    }

    @Test
    void smallSubroutinesAreNotReported() throws Exception {
        StringBuilder sb = new StringBuilder(HEAD);
        sb.append("ITEM XX S 31 = 0;\nSHORTSUM;\n");
        print(sb, "XX");
        sb.append("PROC SHORTSUM;\nBEGIN\n");
        for (int k = 1; k <= 100; k++) {
            sb.append("XX = XX + ").append(k % 97).append(";\n");
        }
        sb.append("END\n").append(TAIL);
        JvmEngine.ProgramClass c = JvmEngine.compileProgram(SourceSet.of("big.jov", sb.toString()),
                TestData.profile("j73-32"));
        assertTrue(c.classFile() != null, c.diagnostics().toString());
        assertEquals(List.of(), c.diagnostics());
    }
}
