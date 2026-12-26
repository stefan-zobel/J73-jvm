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
 * A fixed constant has the fraction bits of its own type (2.1.1.3), also where its preset is a value
 * of another fixed type with more of them: it equals a variable that the value is assigned to.
 */
class FixedConstantTest {

    /** Each comparison prints 1; the constants of type A $T are preset with a value of type A 1,6. */
    private static final String PROGRAM = """
            START !COMPOOL ('J73IO');
            PROGRAM CONSTS;
            BEGIN
              CONSTANT ITEM K1 A 1,6 = $V1;
              CONSTANT ITEM KA A $T = K1;
              CONSTANT ITEM KT A,T $T = K1;
              CONSTANT ITEM KR A,R $T = K1;
              CONSTANT ITEM KZ A,Z $T = K1;
              CONSTANT ITEM K4 A $T = KA * 4;
              CONSTANT ITEM KC A $T = (* A 1,6 *)(K1);
              CONSTANT TABLE TAB (0:1);
                BEGIN
                ITEM TA A $T = 2(K1);
                END
              ITEM V1 A 1,6 = $V1;
              ITEM VA A $T;
              ITEM VR A,R $T;
              ITEM VZ A,Z $T;
              ITEM V4 A $T;
              VA = V1;
              VR = V1;
              VZ = V1;
              V4 = VA * 4;
              PUTB(SYSOUT, KA = VA, 1, 0);
              PUTB(SYSOUT, KT = VA, 1, 0);
              PUTB(SYSOUT, KR = VR, 1, 0);
              PUTB(SYSOUT, KZ = VZ, 1, 0);
              PUTB(SYSOUT, K4 = V4, 1, 0);
              PUTB(SYSOUT, KA * 4 = V4, 1, 0);
              PUTB(SYSOUT, KC = VA, 1, 0);
              PUTB(SYSOUT, TA(1) = VA, 1, 0);
              PUTB(SYSOUT, INNER(KR) = VR, 1, 0);
              PUTB(SYSOUT, K1 = V1, 1, 0);
              ENDREC(SYSOUT);
              PROC INNER (XX) A $T;
                BEGIN
                ITEM XX A $T;
                INNER = XX;
                END
            END
            TERM
            """;

    @ParameterizedTest
    @ValueSource(strings = {"mil1750a", "pm16", "tiny16", "j73-32", "j73-64"})
    void presetsOfAnotherFixedType(String profile) throws IOException {
        for (String value : List.of("-0.1346", "0.1346", "-1.7", "1.98")) {
            // with 32-bit words both types have fewer fraction bits than A 1,6, with 16-bit words the second one
            for (String type : List.of("6,14", "8,7")) {
                SourceSet set = SourceSet.of("consts.jov", PROGRAM.replace("$V1", value).replace("$T", type));
                for (J73Engine engine : List.of(new InterpEngine(), new JvmEngine())) {
                    RunResult r = engine.run(set, "", List.of(), TestData.profile(profile), Duration.ofMinutes(1));
                    assertEquals("1111111111", r.stdout().strip(), engine.name() + " " + profile + " A " + type + " "
                            + value + " " + r.diagnostics());
                }
            }
        }
    }
}
