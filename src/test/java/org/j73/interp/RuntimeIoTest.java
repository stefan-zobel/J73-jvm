package org.j73.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.j73.engine.InterpEngine;
import org.j73.spi.RunResult;
import org.j73.spi.SourceSet;
import org.j73.testing.TestData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The routines of the supplied compool J73IO, as docs/runtime-io.md describes them. */
class RuntimeIoTest {

    private static RunResult run(String body, String stdin, List<String> args) throws IOException {
        String text = "START !COMPOOL ('J73IO');\nPROGRAM IOTEST;\nBEGIN\n" + body + "\nEND\nTERM\n";
        RunResult r = new InterpEngine().run(SourceSet.of("io.jov", text), stdin, args, TestData.profile("j73-32"),
                Duration.ofSeconds(20));
        assertEquals(RunResult.Outcome.COMPLETED, r.outcome(), r.diagnostics() + r.stderr());
        return r;
    }

    private static void expect(String body, String stdout) throws IOException {
        assertEquals(stdout, run(body, "", List.of()).stdout());
    }

    @Test
    void integersAndWidths() throws IOException {
        expect("""
                PUTI(SYSOUT, -42, 0); PUTA(SYSOUT, '|', 0);
                PUTI(SYSOUT, 42, 5); PUTA(SYSOUT, '|', 0);
                PUTI(SYSOUT, 123456, 3); PUTA(SYSOUT, '|', 0);
                ENDREC(SYSOUT);
                """, "-42|   42|***|\n");
    }

    @Test
    void floatingNotations() throws IOException {
        expect("""
                ITEM XX F 53;
                XX = 2.5;
                PUTF(SYSOUT, XX, 0, 0); PUTA(SYSOUT, ' ', 1);
                PUTF(SYSOUT, -XX, 8, 3); PUTA(SYSOUT, ' ', 1);
                PUTF(SYSOUT, -0.001, 0, 2); PUTA(SYSOUT, ' ', 1);
                PUTE(SYSOUT, -1234.56, 0, 4); PUTA(SYSOUT, ' ', 1);
                PUTE(SYSOUT, 0.0, 0, 2); PUTA(SYSOUT, ' ', 1);
                PUTE(SYSOUT, 0.000123, 0, 1);
                ENDREC(SYSOUT);
                """, "3   -2.500 0.00 -1.2346E+03 0.00E+00 1.2E-04\n");
    }

    @Test
    void charactersBlanksAndTabs() throws IOException {
        expect("""
                PUTA(SYSOUT, 'AB   ', 0); PUTA(SYSOUT, '|', 0);
                PUTA(SYSOUT, 'AB', 4); PUTA(SYSOUT, '|', 0);
                PUTX(SYSOUT, 2); PUTA(SYSOUT, 'X', 0);
                PUTT(SYSOUT, 15); PUTA(SYSOUT, 'Y', 0);
                ENDREC(SYSOUT);
                ENDREC(SYSOUT);
                PUTA(SYSOUT, 'end', 0);
                """, "AB|AB  |  X   Y\n\nend");
    }

    @Test
    void beads() throws IOException {
        expect("""
                PUTB(SYSOUT, 4B'2A', 4, 0); PUTA(SYSOUT, ' ', 1);
                PUTB(SYSOUT, 1B'101', 1, 0); PUTA(SYSOUT, ' ', 1);
                PUTB(SYSOUT, 3B'17', 3, 4); PUTA(SYSOUT, ' ', 1);
                PUTB(SYSOUT, 4B'1FF', 4, 2); PUTA(SYSOUT, ' ', 1);
                PUTB(SYSOUT, 5B'V', 5, 0);
                ENDREC(SYSOUT);
                """, "2A 101 0017 ** V\n");
    }

    @Test
    void fileStatus() throws IOException {
        expect("""
                PUTI(SYSOUT, -1, -1);
                IF FSTAT(SYSOUT) = V(DATA);
                  PUTA(SYSOUT, 'data ', 5);
                IF FSTAT(3) = V(NOTOPEN);
                  PUTA(SYSOUT, 'notopen ', 8);
                SHUTOUT(SYSOUT);
                IF FSTAT(SYSOUT) = V(ERROR);
                  PUTA(SYSOUT, 'error', 0);
                ENDREC(SYSOUT);
                """, "data notopen error\n");
    }

    @Test
    void recordsAndFreeFormatInput() throws IOException {
        RunResult r = run("""
                ITEM LINE C 10;
                ITEM LEN S 15;
                ITEM NN S 31;
                ITEM FF F 24;
                INPUT(SYSIN : LINE, LEN);
                OUTPUT(SYSOUT, LINE, 10);
                PUTI(SYSOUT, LEN, 0); ENDREC(SYSOUT);
                GETI(SYSIN : NN);
                PUTI(SYSOUT, NN, 0); ENDREC(SYSOUT);
                GETF(SYSIN : FF);
                PUTF(SYSOUT, FF, 0, 2); ENDREC(SYSOUT);
                GETI(SYSIN : NN);
                IF FSTAT(SYSIN) = V(DATA);
                  PUTA(SYSOUT, 'data', 0);
                ENDREC(SYSOUT);
                INPUT(SYSIN : LINE, LEN);
                OUTPUT(SYSOUT, LINE, LEN);
                INPUT(SYSIN : LINE, LEN);
                IF FSTAT(SYSIN) = V(EOF);
                  PUTA(SYSOUT, 'eof', 0);
                ENDREC(SYSOUT);
                """, "a record that is long\r\n 17, -2.5e1 x9\nlast\n", List.of());
        assertEquals("a record t\n21\n17\n-25.00\ndata\nlast\neof\n", r.stdout());
    }

    @Test
    void floatInputPrecision() throws IOException {
        RunResult r = run("""
                ITEM SINGLE F;
                ITEM DOUBLE F MAXFLOATPRECISION;
                GETF(SYSIN : DOUBLE);
                PUTF(SYSOUT, DOUBLE, 0, 17); ENDREC(SYSOUT);
                GETD(SYSIN : DOUBLE);
                PUTF(SYSOUT, DOUBLE, 0, 17); ENDREC(SYSOUT);
                GETF(SYSIN : SINGLE);
                PUTF(SYSOUT, SINGLE, 0, 17); ENDREC(SYSOUT);
                GETD(SYSIN : DOUBLE);
                IF FSTAT(SYSIN) = V(DATA);
                  PUTA(SYSOUT, 'data', 0);
                GETD(SYSIN : DOUBLE);
                IF FSTAT(SYSIN) = V(EOF);
                  PUTA(SYSOUT, ' eof', 0);
                ENDREC(SYSOUT);
                """, "0.1 0.1\n0.1 x\n", List.of());
        assertEquals("0.10000000149011612\n0.10000000000000001\n0.10000000149011612\ndata eof\n", r.stdout());
    }

    @Test
    void recordTermination() throws IOException {
        String body = """
                ITEM LINE C 20;
                ITEM LEN S 15;
                IF NOT RECTRM(SYSIN);
                  PUTA(SYSOUT, 'none ', 5);
                INPUT(SYSIN : LINE, LEN);
                WHILE FSTAT(SYSIN) = V(NORM);
                  BEGIN
                  IF RECTRM(SYSIN);
                    PUTA(SYSOUT, 'T', 0);
                  ELSE
                    PUTA(SYSOUT, 'U', 0);
                  INPUT(SYSIN : LINE, LEN);
                  END
                IF NOT RECTRM(SYSIN);
                  PUTA(SYSOUT, ' eof', 0);
                """;
        assertEquals("none TTU eof", run(body, "a\r\n\nlast", List.of()).stdout());
        assertEquals("none TTT eof", run(body, "a\r\n\nlast\n", List.of()).stdout());
        assertEquals("none  eof", run(body, "", List.of()).stdout());
    }

    @Test
    void exactCopy() throws IOException {
        String body = """
                ITEM LINE C 20;
                ITEM LEN S 15;
                INPUT(SYSIN : LINE, LEN);
                WHILE FSTAT(SYSIN) = V(NORM);
                  BEGIN
                  IF RECTRM(SYSIN);
                    OUTPUT(SYSOUT, LINE, LEN);
                  ELSE
                    PUTA(SYSOUT, LINE, LEN);
                  INPUT(SYSIN : LINE, LEN);
                  END
                """;
        for (String text : List.of("one\n\n  two  \n", "one\n\n  two  ", "x", "")) {
            assertEquals(text, run(body, text, List.of()).stdout());
        }
    }

    @Test
    void filesAndArguments(@TempDir Path dir) throws IOException {
        Path f = dir.resolve("out.txt");
        String name = f.toString().replace("'", "''");
        RunResult r = run("""
                ITEM LINE C 20;
                ITEM LEN S 15;
                OPENOUT(12, '%s');
                PUTA(12, 'first', 0); ENDREC(12);
                PUTA(12, 'second', 0);
                SHUTOUT(12);
                OPENIN(12, '%s');
                INPUT(12 : LINE, LEN);
                INPUT(12 : LINE, LEN);
                OUTPUT(SYSOUT, LINE, LEN);
                SHUTIN(12);
                PUTI(SYSOUT, ARGCNT, 0);
                GETARG(2 : LINE, LEN);
                OUTPUT(SYSOUT, LINE, LEN);
                GETARG(3 : LINE, LEN);
                PUTI(SYSOUT, LEN, 0); ENDREC(SYSOUT);
                OPENIN(13, 'no such file');
                IF FSTAT(13) = V(NOFILE);
                  PUTA(SYSOUT, 'nofile', 0);
                STOP 4;
                """.formatted(name, name), "", List.of("alpha", "beta"));
        assertEquals("first\nsecond", Files.readString(f, StandardCharsets.ISO_8859_1));
        assertEquals("second\n2beta\n-1\nnofile", r.stdout());
        assertEquals(4, r.exitStatus());
    }

    @Test
    void mathematicalFunctions() throws IOException {
        expect("""
                ITEM XX F 53;
                ITEM YY F 24;
                XX = 2.0;
                YY = 2.0;
                PUTF(SYSOUT, SQRT(XX), 0, 6); PUTA(SYSOUT, ' ', 1);
                PUTF(SYSOUT, SQRT(YY), 0, 6); PUTA(SYSOUT, ' ', 1);
                PUTF(SYSOUT, ARCTAN2(1.0, 1.0) * 4.0, 0, 5); PUTA(SYSOUT, ' ', 1);
                PUTI(SYSOUT, FLOOR(-2.5), 0); PUTI(SYSOUT, CEILING(-2.5), 3);
                ENDREC(SYSOUT);
                """, "1.414214 1.414214 3.14159 -3 -2\n");
    }

    @Test
    void randomIntegers() throws IOException {
        // the first ten throws of a die from the initial state 123457
        expect("""
                ITEM THROW U 8;
                FOR THROW : 1 BY 1 WHILE THROW <= 10;
                  PUTI(SYSOUT, RANINT(1, 6), 2);
                ENDREC(SYSOUT);
                """, " 6 2 5 4 6 1 6 4 6 3\n");
    }

    @Test
    void generatorCheckValue() throws IOException {
        // RANINT(1, 2**31-2) returns the state itself. From the state 1 (RANSET(0)), the state
        // after 10000 steps is 1043618065 (Park and Miller, 1988). RANSET(-1) sets the state
        // 2**31-2, whose successor is 2**31-1-16807.
        expect("""
                ITEM STEP S 31;
                ITEM SS S 31;
                RANSET(0);
                FOR STEP : 1 BY 1 WHILE STEP <= 10000;
                  SS = RANINT(1, 2147483646);
                PUTI(SYSOUT, SS, 0); PUTA(SYSOUT, ' ', 1);
                RANSET(-1);
                PUTI(SYSOUT, RANINT(1, 2147483646), 0);
                RANSET(0);
                PUTA(SYSOUT, ' ', 1);
                PUTI(SYSOUT, RANINT(1, 2147483646), 0);
                ENDREC(SYSOUT);
                """, "1043618065 2147466840 16807\n");
    }

    @Test
    void randomFloatsStayInsideTheUnitInterval() throws IOException {
        // The state 1 gives the least number, 16807/(2**31-1); RANSET(739806646) leads to the
        // state 2**31-2, whose quotient rounded to 24 bits would be 1.0 but is truncated.
        expect("""
                ITEM XX F;
                RANSET(0);
                XX = RANDOM;
                PUTE(SYSOUT, XX, 0, 6); PUTA(SYSOUT, ' ', 1);
                RANSET(739806646);
                XX = RANDOM;
                IF XX < 1.0 AND XX > 0.9999999;
                  PUTA(SYSOUT, 'below 1', 0);
                ENDREC(SYSOUT);
                """, "7.826369E-06 below 1\n");
    }

    @Test
    void emptyRandomRangeStopsTheProgram() throws IOException {
        RunResult r = run("""
                ITEM NN S 15;
                PUTA(SYSOUT, 'before', 0);
                NN = RANINT(6, 1);
                PUTA(SYSOUT, 'after', 0);
                """, "", List.of());
        assertEquals(Execution.RUNTIME_ERROR_STATUS, r.exitStatus());
        assertEquals("before", r.stdout());
        assertTrue(r.stderr().contains("io.jov:6:") && r.stderr().contains("RANINT(6, 1): the range is empty"),
                r.stderr());
    }

    @Test
    void elapsedTimeDateAndTime() throws IOException {
        LocalDate before = LocalDate.now();
        String out = run("""
                ITEM T1 F;
                ITEM T2 F;
                ITEM TODAY C 8;
                ITEM NOW C 6;
                T1 = ELAPSE;
                GETDAT(: TODAY);
                GETTIM(: NOW);
                T2 = ELAPSE;
                IF T1 >= 0.0 AND T2 >= T1;
                  PUTA(SYSOUT, 'ok', 0);
                PUTA(SYSOUT, ' ', 1);
                PUTA(SYSOUT, TODAY, 8);
                PUTA(SYSOUT, ' ', 1);
                PUTA(SYSOUT, NOW, 6);
                ENDREC(SYSOUT);
                """, "", List.of()).stdout();
        LocalDate after = LocalDate.now();
        Matcher mm = Pattern.compile("ok (\\d{8}) ([01]\\d|2[0-3])([0-5]\\d)([0-5]\\d)\n").matcher(out);
        assertTrue(mm.matches(), out);
        LocalDate date = LocalDate.parse(mm.group(1), DateTimeFormatter.BASIC_ISO_DATE);
        assertTrue(!date.isBefore(before) && !date.isAfter(after), out);
    }
}
