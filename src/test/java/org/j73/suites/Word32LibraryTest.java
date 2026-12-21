package org.j73.suites;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import org.j73.engine.InterpEngine;
import org.j73.spi.RunResult;
import org.j73.spi.SourceSet;
import org.j73.testing.Cases;
import org.j73.testing.TestData;
import org.junit.jupiter.api.Test;

/**
 * The shared copy file {@code testdata/golden/lib/WORD32.jov} of the hash-function programs: the
 * carry at 2**32, rotations by 0, 1, 8 and 31 bits in both directions, and byte access.
 */
class Word32LibraryTest {

    private static final String PROGRAM = """
            START !COMPOOL ('J73IO');
            PROGRAM W32TEST;
            BEGIN
              ITEM XX B 32;
              ITEM YY B 32;
              XX = WBYTES(255, 255, 255, 255);
              YY = WBYTES(0, 0, 0, 1);
              PUTWORDHEX(WADD(XX, YY)); ENDREC(SYSOUT);
              PUTWORDHEX(WADD(XX, XX)); ENDREC(SYSOUT);
              XX = WBYTES(18, 52, 86, 120);
              PUTWORDHEX(XX); ENDREC(SYSOUT);
              PUTWORDHEX(WROTL(XX, 0)); ENDREC(SYSOUT);
              PUTWORDHEX(WROTL(XX, 4)); ENDREC(SYSOUT);
              PUTWORDHEX(WROTL(XX, 31)); ENDREC(SYSOUT);
              PUTWORDHEX(WROTR(XX, 0)); ENDREC(SYSOUT);
              PUTWORDHEX(WROTR(XX, 31)); ENDREC(SYSOUT);
              PUTWORDHEX(WROTR(XX, 8)); ENDREC(SYSOUT);
              PUTWORDHEX(WROTL(XX, 1)); ENDREC(SYSOUT);
              PUTI(SYSOUT, WBYTE(XX, 0), 0); PUTX(SYSOUT, 1);
              PUTI(SYSOUT, WBYTE(XX, 3), 0); ENDREC(SYSOUT);
              !COPY 'WORD32.jov';
            END
            TERM
            """;

    @Test
    void wordOperations() throws IOException {
        String lib = Files.readString(Cases.libDir().resolve("WORD32.jov"), StandardCharsets.UTF_8);
        SourceSet source = new SourceSet(List.of(new SourceSet.Unit("test.jov", PROGRAM),
                new SourceSet.Unit("WORD32.jov", lib)));
        RunResult r = new InterpEngine().run(source, "", List.of(), TestData.profile("j73-32"),
                Duration.ofSeconds(60));
        assertEquals("", r.stderr());
        assertEquals("""
                00000000
                fffffffe
                12345678
                12345678
                23456781
                091a2b3c
                12345678
                2468acf0
                78123456
                2468acf0
                120 18
                """, r.stdout());
    }
}
