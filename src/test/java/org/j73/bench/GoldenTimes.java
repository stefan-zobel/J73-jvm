package org.j73.bench;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import org.j73.engine.InterpEngine;
import org.j73.jvm.JvmEngine;
import org.j73.spi.J73Engine;
import org.j73.spi.Profile;
import org.j73.spi.RunResult;
import org.j73.testing.Cases;
import org.j73.testing.TestData;

/**
 * The run times of golden programs in the interpreter and compiled, in one JVM: the median of
 * several runs each, after one run to warm up. Arguments: [--runs N] [--list FILE] (the ids of the
 * programs, one per line; default: all).
 */
public final class GoldenTimes {

    private GoldenTimes() {}

    public static void main(String[] args) throws Exception {
        int runs = 3;
        Set<String> only = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--runs" -> runs = Integer.parseInt(args[++i]);
                case "--list" -> {
                    only = new TreeSet<>();
                    for (String line : Files.readAllLines(Path.of(args[++i]))) {
                        String id = line.strip();
                        if (!id.isEmpty() && !id.startsWith("#")) {
                            only.add(id.split("\\s+")[0]);
                        }
                    }
                }
                default -> throw new IllegalArgumentException(args[i]);
            }
        }
        J73Engine interp = new InterpEngine();
        J73Engine jvm = new JvmEngine();
        System.out.println("| program | interp ms | jvm ms | interp/jvm |");
        System.out.println("|---|---|---|---|");
        for (Cases.Golden g : Cases.golden()) {
            if (g.needsWorkDir() || (only != null && !only.contains(g.id()))) {
                continue;
            }
            Profile p = TestData.profile(g.profile());
            double ti = median(interp, g, p, runs);
            double tj = median(jvm, g, p, runs);
            System.out.printf(Locale.ROOT, "| %s | %.0f | %.0f | %.1f |%n", g.id(), ti, tj, ti / tj);
        }
    }

    private static double median(J73Engine e, Cases.Golden g, Profile p, int runs) throws Exception {
        List<Double> times = new ArrayList<>();
        for (int i = 0; i <= runs; i++) {
            long t0 = System.nanoTime();
            RunResult r = e.run(g.sources(), g.text("stdin.txt"), g.args(), p, Duration.ofMinutes(5));
            double ms = (System.nanoTime() - t0) / 1e6;
            if (!r.stdout().equals(g.text("stdout.txt"))) {
                throw new IllegalStateException(g.id() + " (" + e.name() + "): " + r.outcome() + " " + r.stderr());
            }
            if (i > 0) {
                times.add(ms);
            }
        }
        double[] a = times.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        return a.length == 0 ? 0 : a[a.length / 2];
    }
}
