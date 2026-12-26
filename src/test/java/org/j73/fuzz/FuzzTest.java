package org.j73.fuzz;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.j73.engine.InterpEngine;
import org.j73.spi.Profile;
import org.j73.spi.RunResult;
import org.j73.spi.SourceSet;
import org.j73.testing.TestData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The random programs of a fixed set of seeds give the same output, messages and exit status
 * with the interpreter and with the bytecode compiler (normally and with every statement cut into
 * a method of its own), on all five profiles; and the programs reduced from what the random
 * programs found give the output the standard requires with every engine.
 */
class FuzzTest {

    private static final int SEEDS = 160;

    private static final int STRUCTURES = 200;

    @Test
    void randomPrograms() throws IOException {
        List<String> failures = new ArrayList<>();
        for (long seed = 1; seed <= SEEDS; seed++) {
            String profile = Fuzz.profileOf(seed);
            Fuzz.Result r = Fuzz.check(seed, profile);
            if (r.kind() != Fuzz.Kind.OK) {
                failures.add("seed " + seed + " " + profile + ": " + r.kind() + " " + r.engine() + "\n" + r.detail());
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }

    /**
     * The programs of {@link StructureGen}. Some of them use a construct that the compiler does not
     * translate; it must say so, and most programs must be compared.
     */
    @Test
    void randomStructures() throws IOException {
        List<String> failures = new ArrayList<>();
        int compared = 0;
        for (long seed = 1; seed <= STRUCTURES; seed++) {
            String profile = Fuzz.profileOf(seed);
            Fuzz.Result r = Fuzz.check(StructureGen.generate(seed), TestData.profile(profile));
            if (r.kind() == Fuzz.Kind.OK) {
                compared++;
            } else if (r.kind() != Fuzz.Kind.UNSUPPORTED) {
                failures.add("seed " + seed + " " + profile + ": " + r.kind() + " " + r.engine() + "\n" + r.detail());
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
        assertTrue(compared >= STRUCTURES * 3 / 4, compared + " programs compared");
    }

    private static String resource(String name) throws IOException {
        try (InputStream in = FuzzTest.class.getResourceAsStream(name)) {
            return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    @ParameterizedTest
    @CsvSource({
        "out-places, j73-32", "out-places, tiny16", "goto-out, j73-32", "goto-out, mil1750a",
        "byval-star, j73-32", "byval-star, pm16", "null-deref, j73-32", "null-deref, mil1750a"})
    void reduced(String name, String profileName) throws IOException {
        Profile profile = TestData.profile(profileName);
        String text = resource(name + ".jov");
        RunResult expected = new InterpEngine().run(SourceSet.of(name + ".jov", text), "", List.of(), profile,
                Duration.ofMinutes(1));
        assertEquals(resource(name + ".out").replace("\r\n", "\n"),
                (expected.stdout() + expected.stderr()).replace("\r\n", "\n"), name);
        Fuzz.Result r = Fuzz.check(text, profile);
        assertEquals(Fuzz.Kind.OK, r.kind(), r.engine() + "\n" + r.detail());
    }
}
