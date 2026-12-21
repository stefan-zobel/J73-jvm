package org.j73.interp;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.j73.sema.Analysis;
import org.j73.sema.Value;
import org.j73.sema.bound.BFormula;
import org.j73.sema.bound.BRoutine;
import org.j73.source.Position;
import org.j73.source.Span;
import org.j73.spi.Diagnostic;
import org.j73.spi.Profile;
import org.j73.spi.RunResult;

/**
 * Runs analyzed programs and fragments: the entry points of the interpreter for the engine and the
 * command line.
 *
 * <p>The exit status of a program is 0 when its body completes and the value of a STOP statement;
 * an ABORT that no abort phrase handles gives 1, and a violated run-time constraint gives
 * {@link #RUNTIME_ERROR_STATUS}, with a message on standard error (docs/runtime-io.md).
 */
public final class Execution {

    /** The exit status of a program stopped by a violated run-time constraint. */
    public static final int RUNTIME_ERROR_STATUS = 70;
    private static final long STACK_SIZE = 1L << 29;

    private Execution() {}

    /** Runs the main program of an analysis without errors. */
    public static RunResult run(Analysis a, Profile profile, String stdin, List<String> args, Duration limit) {
        return run(a, profile, () -> stdin, args, limit);
    }

    /** Runs the main program; standard input is obtained when the program first reads it. */
    public static RunResult run(Analysis a, Profile profile, Supplier<String> stdin, List<String> args,
            Duration limit) {
        return run(a, profile, stdin, args, limit, null);
    }

    /**
     * Runs the main program; relative file names of the program are resolved against {@code workDir},
     * or against the working directory of the process if it is null.
     */
    public static RunResult run(Analysis a, Profile profile, Supplier<String> stdin, List<String> args,
            Duration limit, java.nio.file.Path workDir) {
        StringBuilder out = new StringBuilder();
        StringBuilder err = new StringBuilder();
        Program program = new Program(a.modules(), null);
        if (program.main == null) {
            Diagnostic d = new Diagnostic(Diagnostic.Severity.ERROR, "", 0, 0,
                    "the complete program contains no main program module (1.1)");
            return new RunResult(RunResult.Outcome.REJECTED, "", "", -1, List.of(d));
        }
        long deadline = System.nanoTime() + (limit == null ? Long.MAX_VALUE / 4 : limit.toNanos());
        AtomicReference<RunResult> result = new AtomicReference<>();
        Thread t = new Thread(null, () -> {
            Interpreter in = new Interpreter(profile, program, stdin, args, workDir, out, err, deadline);
            fillUndefined(in);
            int status = 0;
            RunResult.Outcome outcome = RunResult.Outcome.COMPLETED;
            try {
                in.storage.reserveAbsolute();
                in.runBody(program.main);
            } catch (Signals.Stop s) {
                status = s.code == null ? 0 : (int) (long) s.code;
            } catch (Signals.Abort abort) {
                in.library.finish();
                err.append("ABORT: no active procedure call has an abort phrase (4.10)\n");
                status = 1;
            } catch (RuntimeError e) {
                in.library.finish();
                err.append(message(e)).append('\n');
                status = RUNTIME_ERROR_STATUS;
            } catch (org.j73.rt.J73Error e) {
                in.library.finish();
                err.append(e.report()).append('\n');
                status = RUNTIME_ERROR_STATUS;
            } catch (Interpreter.Timeout e) {
                outcome = RunResult.Outcome.TIMEOUT;
            } catch (StackOverflowError e) {
                err.append("run-time error: the invocations nest too deeply\n");
                status = RUNTIME_ERROR_STATUS;
            } catch (RuntimeException e) {
                outcome = RunResult.Outcome.INTERNAL_ERROR;
                err.append("internal error: ").append(e).append('\n');
                for (StackTraceElement el : e.getStackTrace()) {
                    err.append("  at ").append(el).append('\n');
                }
            }
            in.library.finish();
            result.set(new RunResult(outcome, out.toString(), err.toString(), status, List.of()));
        }, "j73-run", STACK_SIZE);
        t.setDaemon(true);
        t.start();
        try {
            long millis = limit == null ? 0 : limit.toMillis() + 2000;
            t.join(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (t.isAlive()) {
            t.interrupt();
            return new RunResult(RunResult.Outcome.TIMEOUT, out.toString(), err.toString(), -1, List.of());
        }
        return result.get();
    }

    /**
     * The system property that makes the interpreter fill newly allocated storage with pseudo-random
     * contents derived from its value, a seed, or with one bits if the value is {@code ones},
     * instead of zeros. The value of an uninitialized data object is undefined (1589C 2.1): a
     * program whose results change with the fill depends on it.
     */
    public static final String FILL_PROPERTY = "j73.fill";

    private static void fillUndefined(Interpreter in) {
        String seed = System.getProperty(FILL_PROPERTY);
        if (seed == null || seed.isBlank()) {
            return;
        }
        if (seed.strip().equals("ones")) {
            in.mem.fillUndefinedWithOnes();
        } else {
            in.mem.fillUndefined(Long.parseLong(seed.strip()));
        }
    }

    /** The message of a run-time error: where, what, and the violated constraint. */
    public static String message(RuntimeError e) {
        StringBuilder sb = new StringBuilder("run-time error");
        Span s = e.span();
        if (s != null) {
            Span root = s.root();
            Position p = root.position();
            sb.append(" at ").append(root.source().name()).append(':').append(p.line()).append(':').append(p.column());
        }
        sb.append(": ").append(e.getMessage());
        if (e.constraint != null) {
            sb.append(" [constraint ").append(e.constraint).append(']');
        }
        return sb.toString();
    }

    /** A fragment (declarations and statements) executed once, whose formulas can then be evaluated. */
    public static final class Session {
        private final Interpreter in;
        private final Analysis analysis;

        public Session(Analysis a, Profile profile) {
            this.analysis = a;
            Program program = new Program(a.modules(), a.fragment());
            this.in = new Interpreter(profile, program, () -> "", List.of(), null, new StringBuilder(), new StringBuilder(),
                    Long.MAX_VALUE / 4);
            fillUndefined(in);
            in.storage.reserveAbsolute();
        }

        /** Executes the statements of the fragment. */
        public void execute() {
            BRoutine body = analysis.fragment() != null ? analysis.fragment() : in.program.main;
            if (body != null) {
                try {
                    in.runBody(body);
                } catch (Signals.Stop | Signals.Abort s) {
                    // the execution ends
                }
            }
        }

        /** Evaluates a formula bound in the scope of the fragment. */
        public Value evaluate(BFormula f) {
            return in.evaluate(f);
        }
    }

    /** Formats a list of formulas' values (for tests and the command line). */
    public static List<String> show(List<Value> values) {
        List<String> out = new ArrayList<>();
        for (Value v : values) {
            out.add(show(v));
        }
        return out;
    }

    /** The printed form of a value, as the test corpus writes it. */
    public static String show(Value v) {
        if (v instanceof Value.Status s && s.constant() == null) {
            return "V(?" + s.rep() + ")";
        }
        return v.toString();
    }
}
