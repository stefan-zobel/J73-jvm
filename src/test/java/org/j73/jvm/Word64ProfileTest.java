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
import org.junit.jupiter.api.Test;

/** What the profile {@code j73-64} changes against {@code j73-32}: words, addresses, defaults. */
class Word64ProfileTest {

    private static final String PROGRAM = """
            START
            !COMPOOL ('J73IO');
            PROGRAM WIDE;
              BEGIN
              ITEM II S;
              ITEM SHORT S 15;
              ITEM PP P;
              TABLE TT(0:3);
                ITEM TI S 15;
              ITEM TEXT C 8 = 'ABCDEFGH';
              ITEM BITS B 64;
              OVERLAY TEXT : BITS;
              SHOW(BITSINWORD);
              SHOW(LOCSINWORD);
              SHOW(BYTESINWORD);
              SHOW(BYTEPOS(7));
              SHOW(BITSIZE(II));
              SHOW(BITSIZE(PP));
              SHOW(WORDSIZE(SHORT));
              SHOW(WORDSIZE(TT));
              SHOW((* S 63 *)(LOC(TT(1))) - (* S 63 *)(LOC(TT(0))));
              II = 9223372036854775807;
              SHOW(II);
              PUTB(SYSOUT, BITS, 4, 0); ENDREC(SYSOUT);
              PROC SHOW(NN);
                BEGIN
                ITEM NN S 63;
                PUTI(SYSOUT, NN, 0); ENDREC(SYSOUT);
                END
              END
            TERM
            """;

    @Test
    void wordsAddressesAndDefaults() throws IOException {
        for (J73Engine engine : List.of(new InterpEngine(), new JvmEngine())) {
            RunResult r = engine.run(SourceSet.of("wide.jov", PROGRAM), "", List.of(), TestData.profile("j73-64"),
                    Duration.ofMinutes(1));
            assertEquals("64\n8\n8\n56\n64\n64\n1\n4\n8\n9223372036854775807\n4142434445464748\n",
                    (r.stdout() + r.stderr()).replace("\r\n", "\n"), engine.name() + " " + r.diagnostics());
        }
    }
}
