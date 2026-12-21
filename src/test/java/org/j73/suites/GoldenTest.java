package org.j73.suites;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import org.j73.spi.J73Engine;
import org.j73.spi.RunResult;
import org.j73.testing.Cases;
import org.j73.testing.EngineSuite;
import org.j73.testing.TestData;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;

/**
 * Runs the golden cases ({@code golden/<Task>/<prog>/}): programs with the expected standard
 * output, standard error and exit status.
 *
 * <p>A case consists of {@code src.jov}, {@code stdout.txt}, optionally {@code stderr.txt} and
 * {@code stdin.txt}, the command line arguments {@code args.txt} (one per line), the files of the
 * working directory {@code files/}, and {@code case.json} with at least {@code task}, {@code url},
 * {@code oracle}, {@code status} and optionally {@code profile}, {@code exit_status}, {@code data}
 * (names of shared files below {@code testdata/data/} that are copied into the working directory) and
 * {@code engines} (the names of the engines that run the case; without it every engine does). The time
 * limit per case is {@code -Dj73.golden.timeout=SECONDS} (default 60).
 */
class GoldenTest {

    record GoldenCase(String id, Cases.Golden golden) implements EngineSuite.Case {}

    @TestFactory
    Stream<DynamicNode> goldenPrograms() throws IOException {
        return suite("golden", Cases.golden());
    }

    /** The hand-written construct cases ({@code constructs/<Name>/}), run in the same way. */
    @TestFactory
    Stream<DynamicNode> constructPrograms() throws IOException {
        return suite("constructs", Cases.constructs());
    }

    private static Stream<DynamicNode> suite(String name, List<Cases.Golden> all) throws IOException {
        Duration limit = Duration.ofSeconds(Long.getLong("j73.golden.timeout", 60));
        List<GoldenCase> cases = all.stream()
                .filter(g -> g.status().equals("reviewed") || (TestData.drafts() && g.status().equals("draft")))
                .map(g -> new GoldenCase(g.id(), g)).toList();
        return EngineSuite.of(name, J73Engine.Capability.RUN, cases, (engine, c) -> {
            Cases.Golden g = c.golden();
            if (!g.runsOn(engine.name())) {
                throw new EngineSuite.NotApplicable("the case runs only on " + String.join(", ", g.engines()));
            }
            Path work = g.needsWorkDir() ? workDir(g) : null;
            RunResult r;
            try {
                r = engine.run(g.sources(), g.text("stdin.txt"), g.args(),
                        TestData.profile(g.profile()), limit, work);
            } finally {
                if (work != null) {
                    delete(work);
                }
            }
            if (r.outcome() != RunResult.Outcome.COMPLETED) {
                return r.outcome() + ": " + r.stderr() + " " + r.diagnostics();
            }
            if (!r.stdout().equals(g.text("stdout.txt"))) {
                return "stdout differs";
            }
            if (!r.stderr().equals(g.text("stderr.txt"))) {
                return "stderr differs: " + r.stderr();
            }
            if (r.exitStatus() != g.exitStatus()) {
                return "exit status " + r.exitStatus() + ", expected " + g.exitStatus();
            }
            return null;
        });
    }

    /** A new temporary working directory with the files of the case and its shared data files. */
    private static Path workDir(Cases.Golden g) throws IOException {
        Path work = Files.createTempDirectory("j73-golden-");
        Path files = g.dir().resolve("files");
        if (Files.isDirectory(files)) {
            try (Stream<Path> s = Files.list(files)) {
                for (Path f : (Iterable<Path>) s::iterator) {
                    Files.copy(f, work.resolve(f.getFileName().toString()));
                }
            }
        }
        for (String name : g.data()) {
            Files.copy(TestData.root().resolve("data").resolve(name), work.resolve(name));
        }
        return work;
    }

    private static void delete(Path dir) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }
}
