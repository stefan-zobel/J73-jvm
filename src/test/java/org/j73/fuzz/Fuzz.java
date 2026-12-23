package org.j73.fuzz;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.j73.engine.InterpEngine;
import org.j73.jvm.CutEveryEngine;
import org.j73.jvm.JvmEngine;
import org.j73.spi.Diagnostic;
import org.j73.spi.Profile;
import org.j73.spi.RunResult;
import org.j73.spi.SourceSet;
import org.j73.testing.TestData;

/**
 * Runs the random programs of {@link ProgramGen} with the interpreter and with the bytecode
 * compiler, normally and with every statement cut into a method of its own, and compares output,
 * messages and exit status; reduces a program that shows a difference.
 *
 * <pre>
 * Fuzz [--seeds A-B] [--profile NAME] [--out DIR]   a campaign; by default the profile of a seed
 *                                                    is one of the five, by the seed
 * Fuzz --show SEED                                   print the program of a seed
 * Fuzz --reduce SEED [--profile NAME]                reduce the program of a failing seed
 * </pre>
 */
public final class Fuzz {

    public static final List<String> PROFILES = List.of("j73-32", "mil1750a", "pm16", "tiny16", "j73-64");

    private static final Duration LIMIT = Duration.ofSeconds(60);

    /** What a check found. */
    public enum Kind {
        /** The engines agree. */
        OK,
        /** The interpreter rejects the program: a fault of the generator. */
        REJECTED,
        /** The bytecode compiler does not support a construct of the program. */
        UNSUPPORTED,
        /** An engine gives another result than the interpreter, or fails inside. */
        MISMATCH,
        /** The interpreter did not finish in time. */
        TIMEOUT
    }

    public record Result(Kind kind, String engine, String detail) {
        boolean sameFailure(Result o) {
            if (kind != o.kind || !engine.equals(o.engine)) {
                return false;
            }
            return kind != Kind.REJECTED || firstLine(detail).equals(firstLine(o.detail));
        }

        private static String firstLine(String s) {
            String t = s.replaceAll("\\d+:\\d+", "");
            int i = t.indexOf('\n');
            return i < 0 ? t : t.substring(0, i);
        }
    }

    private Fuzz() {}

    /** The profile a seed runs on unless another one is chosen. */
    public static String profileOf(long seed) {
        return PROFILES.get((int) Math.floorMod(seed, (long) PROFILES.size()));
    }

    public static Result check(long seed, String profileName) throws IOException {
        return check(ProgramGen.generate(seed).text(), TestData.profile(profileName));
    }

    public static Result check(String text, Profile profile) {
        System.setProperty("j73.jvm.verify", "true");
        SourceSet src = SourceSet.of("fuzz.jov", text);
        RunResult ref = new InterpEngine().run(src, "", List.of(), profile, LIMIT);
        switch (ref.outcome()) {
            case REJECTED:
                return new Result(Kind.REJECTED, "interp", diagnostics(ref.diagnostics()));
            case TIMEOUT:
                return new Result(Kind.TIMEOUT, "interp", "");
            case INTERNAL_ERROR:
                return new Result(Kind.MISMATCH, "interp", "internal error: " + ref.stderr());
            default:
                break;
        }
        for (JvmEngine engine : List.of(new JvmEngine(), new CutEveryEngine())) {
            RunResult r;
            try {
                r = engine.run(src, "", List.of(), profile, LIMIT);
            } catch (RuntimeException | Error e) {
                return new Result(Kind.MISMATCH, engine.name(), "compiler failed: " + e);
            }
            if (r.outcome() == RunResult.Outcome.REJECTED) {
                String d = diagnostics(r.diagnostics());
                return new Result(d.contains(JvmEngine.NOT_SUPPORTED) ? Kind.UNSUPPORTED : Kind.MISMATCH,
                        engine.name(), d);
            }
            String diff = difference(ref, r);
            if (diff != null) {
                return new Result(Kind.MISMATCH, engine.name(), diff);
            }
        }
        return new Result(Kind.OK, "", "");
    }

    private static String diagnostics(List<Diagnostic> ds) {
        StringBuilder sb = new StringBuilder();
        for (Diagnostic d : ds) {
            if (d.severity() == Diagnostic.Severity.ERROR) {
                sb.append(d.line()).append(':').append(d.column()).append(' ').append(d.message()).append('\n');
            }
        }
        return sb.toString();
    }

    private static String difference(RunResult a, RunResult b) {
        if (a.outcome() != b.outcome()) {
            return "outcome " + a.outcome() + " / " + b.outcome() + "\n" + b.stderr();
        }
        String d = firstDifference("stdout", a.stdout(), b.stdout());
        if (d == null) {
            d = firstDifference("stderr", a.stderr(), b.stderr());
        }
        if (d == null && a.exitStatus() != b.exitStatus()) {
            d = "exit status " + a.exitStatus() + " / " + b.exitStatus();
        }
        return d;
    }

    private static String firstDifference(String what, String a, String b) {
        if (a.equals(b)) {
            return null;
        }
        String[] x = a.split("\n", -1);
        String[] y = b.split("\n", -1);
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            String l = i < x.length ? x[i] : "<none>";
            String m = i < y.length ? y[i] : "<none>";
            if (!l.equals(m)) {
                return what + " line " + (i + 1) + ":\n  interp: " + l + "\n  other:  " + m;
            }
        }
        return what + " differs";
    }

    /**
     * Removes parts of a program while the same failure remains, until no single part can be
     * removed: the text of the smallest program found.
     */
    public static String reduce(ProgramGen.Program p, Profile profile, Result failure) {
        String best = p.text();
        boolean changed = true;
        while (changed) {
            changed = false;
            for (ProgramGen.Node n : p.removables()) {
                if (n.removed) {
                    continue;
                }
                n.removed = true;
                String text = p.text();
                if (!text.equals(best) && check(text, profile).sameFailure(failure)) {
                    best = text;
                    changed = true;
                } else {
                    n.removed = false;
                }
            }
        }
        return best;
    }

    public static void main(String[] args) throws IOException {
        long from = 1;
        long to = 100;
        String profile = null;
        Long show = null;
        Long reduce = null;
        Path out = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--seeds" -> {
                    String[] r = args[++i].split("-", 2);
                    from = Long.parseLong(r[0]);
                    to = r.length > 1 ? Long.parseLong(r[1]) : from;
                }
                case "--profile" -> profile = args[++i];
                case "--show" -> show = Long.parseLong(args[++i]);
                case "--reduce" -> reduce = Long.parseLong(args[++i]);
                case "--out" -> out = Path.of(args[++i]);
                default -> throw new IllegalArgumentException("unknown option " + args[i]);
            }
        }
        if (show != null) {
            System.out.print(ProgramGen.generate(show).text());
            return;
        }
        if (reduce != null) {
            String name = profile != null ? profile : profileOf(reduce);
            Profile prof = TestData.profile(name);
            ProgramGen.Program p = ProgramGen.generate(reduce);
            Result r = check(p.text(), prof);
            System.out.println("seed " + reduce + " on " + name + ": " + r.kind() + " " + r.engine());
            if (r.kind() == Kind.OK) {
                return;
            }
            System.out.println(r.detail());
            String small = reduce(p, prof, r);
            System.out.println("---- reduced (" + small.lines().count() + " lines):");
            System.out.print(small);
            System.out.println("---- " + check(small, prof).detail());
            return;
        }
        int[] counts = new int[Kind.values().length];
        List<String> failures = new ArrayList<>();
        long t0 = System.nanoTime();
        for (long seed = from; seed <= to; seed++) {
            String name = profile != null ? profile : profileOf(seed);
            String text;
            Result r;
            try {
                text = ProgramGen.generate(seed).text();
                r = check(text, TestData.profile(name));
            } catch (RuntimeException e) {
                text = "";
                r = new Result(Kind.REJECTED, "generator", e.toString());
            }
            counts[r.kind().ordinal()]++;
            if (r.kind() != Kind.OK) {
                String msg = "seed " + seed + " " + name + ": " + r.kind() + " " + r.engine() + "\n" + r.detail();
                failures.add(msg);
                System.out.println(msg);
                if (out != null) {
                    Files.createDirectories(out);
                    Files.writeString(out.resolve("seed" + seed + ".jov"), text, StandardCharsets.ISO_8859_1);
                }
            }
        }
        StringBuilder sb = new StringBuilder("seeds " + from + "-" + to + ":");
        for (Kind k : Kind.values()) {
            sb.append(' ').append(k).append(' ').append(counts[k.ordinal()]);
        }
        sb.append(String.format(" (%.1f s)", (System.nanoTime() - t0) / 1e9));
        System.out.println(sb);
        System.exit(failures.isEmpty() ? 0 : 1);
    }
}
