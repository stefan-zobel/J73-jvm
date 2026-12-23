package org.j73.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import org.j73.engine.InterpEngine;
import org.j73.spi.J73Engine;
import org.j73.spi.Profile;
import org.j73.spi.RunResult;
import org.j73.spi.SourceSet;
import org.j73.testing.TestData;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * An item with packing N shares its words with no other item of the entry, also when it does not
 * fill them (2.1.2.3: "No items share a word"). The two engines use one layout, so the expected
 * sizes are stated here.
 */
class UnpackedItemTest {

    private static final String SIZES = """
            START !COMPOOL ('J73IO');
            PROGRAM UNPACK;
            BEGIN
              TABLE LEAD (0:9) D;
                BEGIN
                ITEM FA B 3 N;
                ITEM FB B 4;
                END
              TABLE MIDDLE D;
                BEGIN
                ITEM MA B 2;
                ITEM MB C 1 N;
                ITEM MC B 2;
                END
              TABLE KEPT D;
                BEGIN
                !ORDER;
                ITEM KA B 2;
                ITEM KB C 1 N;
                ITEM KC B 2;
                END
              TYPE BASE TABLE D;
                BEGIN
                ITEM BA B 3 N;
                END
              TYPE LONGER TABLE LIKE BASE D;
                BEGIN
                ITEM LB B 4;
                END
              TABLE LL LONGER;
              TABLE DENSE D;
                BEGIN
                ITEM DA B 3;
                ITEM DB B 4;
                END
              PUTI(SYSOUT, WORDSIZE(LEAD), 0); ENDREC(SYSOUT);
              PUTI(SYSOUT, WORDSIZE(MIDDLE), 0); ENDREC(SYSOUT);
              PUTI(SYSOUT, WORDSIZE(KEPT), 0); ENDREC(SYSOUT);
              PUTI(SYSOUT, WORDSIZE(LL), 0); ENDREC(SYSOUT);
              PUTI(SYSOUT, WORDSIZE(DENSE), 0); ENDREC(SYSOUT);
            END
            TERM
            """;

    /** The unpacked item of the like-option takes two 16-bit words or one 32-bit word. */
    private static final String LIKE = """
            START !COMPOOL ('J73IO');
            PROGRAM UNPACK;
            BEGIN
              TYPE BASE TABLE;
                BEGIN
                ITEM BA U 16;
                END
              TYPE LONGER TABLE LIKE BASE D;
                BEGIN
                ITEM LB B 8;
                END
              TABLE LL LONGER;
              ITEM PP P LONGER;
              PP = LOC(LL);
              BA @ PP = 40000;
              LB @ PP = 4B'FF';
              PUTI(SYSOUT, WORDSIZE(LL), 0); ENDREC(SYSOUT);
              PUTI(SYSOUT, BA @ PP, 0); ENDREC(SYSOUT);
              PUTB(SYSOUT, LB @ PP, 4, 0); ENDREC(SYSOUT);
            END
            TERM
            """;

    private static void expect(String text, String profileName, String expected) throws IOException {
        Profile profile = TestData.profile(profileName);
        for (J73Engine engine : List.of(new InterpEngine(), new JvmEngine())) {
            RunResult r = engine.run(SourceSet.of("unpack.jov", text), "", List.of(), profile, Duration.ofMinutes(1));
            assertEquals(expected, (r.stdout() + r.stderr()).replace("\r\n", "\n"),
                    engine.name() + " " + profileName + " " + r.diagnostics());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"j73-32", "j73-64", "mil1750a", "pm16", "tiny16"})
    void anUnpackedItemHasItsWordsForItself(String profile) throws IOException {
        expect(SIZES, profile, "20\n2\n3\n2\n1\n");
    }

    @ParameterizedTest
    @CsvSource({"j73-32, 2", "j73-64, 2", "mil1750a, 3", "pm16, 3"})
    void anUnpackedItemOfALikeOption(String profile, int words) throws IOException {
        expect(LIKE, profile, words + "\n40000\nFF\n");
    }
}
