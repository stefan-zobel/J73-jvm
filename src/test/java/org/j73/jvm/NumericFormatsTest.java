package org.j73.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.j73.engine.InterpEngine;
import org.j73.spi.Profile;
import org.j73.spi.RunResult;
import org.j73.spi.SourceSet;
import org.j73.testing.TestData;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Floating values in the MIL-STD-1750A and IEEE 754 formats and fixed values: compiled programs
 * give the interpreter's output, messages and exit status, also with every statement cut into a
 * method of its own. The programs round in every mode, overflow and underflow, and convert between
 * all numeric types. Two more programs cover paths of the optimizer: strings of one character
 * handled by their codes, and innermost loops compiled as methods of their own (with EXIT, a jump
 * out of them and an index error inside them). Two more cover subroutines: automatic data in
 * storage in frames pushed on the stack of the word memory (LOC, overlays, blocks, recursion,
 * nested subroutines, and frames released by ABORT and by a GOTO to a formal statement name), and
 * invocations of formal subroutines in a subroutine that is never invoked.
 */
class NumericFormatsTest {

    private static String program(String name) throws IOException {
        try (InputStream in = NumericFormatsTest.class.getResourceAsStream("numeric/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    @ParameterizedTest
    @CsvSource({
        "floats.jov, mil1750a", "floats.jov, j73-32",
        "float-overflow.jov, mil1750a", "float-overflow.jov, j73-32",
        "fixed.jov, pm16", "fixed.jov, mil1750a", "fixed.jov, j73-32",
        "chars1.jov, pm16", "chars1.jov, j73-32", "nested.jov, mil1750a", "nested.jov, j73-32",
        "unbound.jov, j73-32", "unbound.jov, tiny16",
        "automatic.jov, j73-32", "automatic.jov, mil1750a", "automatic.jov, pm16",
        "automatic.jov, tiny16", "floats.jov, j73-64", "float-overflow.jov, j73-64", "fixed.jov, j73-64",
        "chars1.jov, j73-64", "nested.jov, j73-64", "unbound.jov, j73-64", "automatic.jov, j73-64"})
    void compiledAsInterpreted(String name, String profileName) throws Exception {
        Profile profile = TestData.profile(profileName);
        SourceSet src = SourceSet.of(name, program(name));
        RunResult expected = new InterpEngine().run(src, "", List.of(), profile, Duration.ofMinutes(2));
        assertEquals(RunResult.Outcome.COMPLETED, expected.outcome(), expected.stderr() + expected.diagnostics());
        for (JvmEngine engine : List.of(new JvmEngine(), new CutEveryEngine())) {
            RunResult actual = engine.run(src, "", List.of(), profile, Duration.ofMinutes(2));
            String what = engine.name() + " " + name + " " + profileName;
            assertEquals(expected.outcome(), actual.outcome(), what + ": " + actual.stderr() + actual.diagnostics());
            assertEquals(expected.stdout(), actual.stdout(), what);
            assertEquals(expected.stderr(), actual.stderr(), what);
            assertEquals(expected.exitStatus(), actual.exitStatus(), what);
        }
    }
}
