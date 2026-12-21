package org.j73.testing;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentSkipListSet;

/**
 * The cases of a suite that an engine passes: {@code testdata/pass/<engine>-<suite>.txt}, one id
 * per line.
 *
 * <p>A listed case that fails is a regression and fails its test. A case that passes without
 * being listed is reported in {@code target/<engine>-<suite>-report.txt}. With
 * {@code -Dj73.update=true} the list is rewritten with all passing cases; it may only grow, so a
 * listed case that now fails stays in the list (and keeps failing).
 */
public final class PassList {

    private final String engine;
    private final String suite;
    private final Set<String> listed;
    private final Set<String> passed = new ConcurrentSkipListSet<>();
    private final Set<String> failed = new ConcurrentSkipListSet<>();
    private final java.util.Map<String, String> reasons = new java.util.concurrent.ConcurrentSkipListMap<>();

    private PassList(String engine, String suite, Set<String> listed) {
        this.engine = engine;
        this.suite = suite;
        this.listed = listed;
    }

    /** Reads the pass list of an engine and a suite; missing means empty. */
    public static PassList read(String engine, String suite) throws IOException {
        Path f = file(engine, suite);
        Set<String> listed = new TreeSet<>();
        if (Files.exists(f)) {
            for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                if (!line.isBlank() && !line.startsWith("#")) {
                    listed.add(line.strip());
                }
            }
        }
        return new PassList(engine, suite, listed);
    }

    private static Path file(String engine, String suite) {
        return TestData.root().resolve("pass").resolve(engine + "-" + suite + ".txt");
    }

    /** Whether the case is listed. */
    public boolean listed(String id) {
        return listed.contains(id);
    }

    /** Records the outcome of a case. */
    public void record(String id, boolean pass) {
        (pass ? passed : failed).add(id);
    }

    /** Records a failure with its reason, which the report shows. */
    public void recordFailure(String id, String reason) {
        failed.add(id);
        reasons.put(id, reason.replace('\n', ' '));
    }

    /**
     * Writes the report and, in update mode, the list.
     *
     * @return a one-line summary
     */
    public String finish() throws IOException {
        List<String> lines = new ArrayList<>();
        List<String> newlyPassing = passed.stream().filter(id -> !listed.contains(id)).toList();
        List<String> regressions = failed.stream().filter(listed::contains).toList();
        String summary = engine + "/" + suite + ": " + passed.size() + " passed, " + failed.size()
                + " failed, " + newlyPassing.size() + " newly passing, " + regressions.size() + " regressions";
        lines.add(summary);
        lines.add("");
        lines.add("# newly passing (not in the pass list)");
        lines.addAll(newlyPassing);
        lines.add("");
        lines.add("# regressions (in the pass list, failing)");
        lines.addAll(regressions);
        lines.add("");
        lines.add("# failing");
        for (String id : failed) {
            lines.add(reasons.containsKey(id) ? id + "\t" + reasons.get(id) : id);
        }
        Files.write(TestData.reports().resolve(engine + "-" + suite + "-report.txt"), lines,
                StandardCharsets.UTF_8);
        if (TestData.update() && !newlyPassing.isEmpty()) {
            Set<String> all = new TreeSet<>(listed);
            all.addAll(passed);
            Path f = file(engine, suite);
            Files.createDirectories(f.getParent());
            Files.write(f, all, StandardCharsets.UTF_8);
        }
        return summary;
    }
}
