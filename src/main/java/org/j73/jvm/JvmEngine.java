package org.j73.jvm;

import java.lang.classfile.ClassFile;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.j73.engine.InterpEngine;
import org.j73.parse.FrontEnd;
import org.j73.parse.ParseResult;
import org.j73.rt.Io;
import org.j73.rt.J73Error;
import org.j73.rt.Signal;
import org.j73.ast.Formula;
import org.j73.ast.Node;
import org.j73.sema.Analysis;
import org.j73.sema.Analyzer;
import org.j73.sema.StatusList;
import org.j73.sema.Type;
import org.j73.sema.Value;
import org.j73.sema.bound.BFormula;
import org.j73.sema.bound.BStmt;
import org.j73.spi.EvalResult;
import org.j73.spi.ExecResult;
import org.j73.sema.Machine;
import org.j73.sema.Types;
import org.j73.sema.ValueOps;
import org.j73.spi.Diagnostic;
import org.j73.spi.J73Engine;
import org.j73.spi.Profile;
import org.j73.spi.RunResult;
import org.j73.spi.SourceSet;
import org.j73.spi.StartSymbol;

/**
 * The bytecode compiler as an engine: translates a complete program to a JVM class and runs it in
 * a class loader of its own. The front end is the interpreter's; the result of a run is the same
 * as the interpreter's (standard output and error, exit status).
 */
public class JvmEngine implements J73Engine {

    /** The exit status of a program that violates a run-time rule (as the interpreter's). */
    public static final int RUNTIME_ERROR_STATUS = 70;
    private static final long STACK_SIZE = 1L << 29;
    /** The prefix of the diagnostic for a program that uses something the compiler cannot translate yet. */
    public static final String NOT_SUPPORTED = "not supported by the bytecode compiler: ";

    private final String name;
    /** How program bodies are cut into methods: null (by size), or "every" (every statement that can be). */
    private final String cutMode;

    public JvmEngine() {
        this("jvm", null);
    }

    protected JvmEngine(String name, String cutMode) {
        this.name = name;
        this.cutMode = cutMode;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public Set<Capability> capabilities() {
        return EnumSet.of(Capability.RUN, Capability.EVALUATE, Capability.EXECUTE);
    }

    /** The result of compiling: the class file, or why the program cannot be compiled. */
    public record Compiled(byte[] classFile, String unsupported) {}

    /** Compiles an analyzed program (the front end found no errors). */
    public static Compiled compile(Analysis a, Profile profile, boolean cancellable) {
        return compile(a, profile, cancellable, List.of(), null);
    }

    /** Compiles an analyzed program or fragment, with formulas to evaluate after its body. */
    static Compiled compile(Analysis a, Profile profile, boolean cancellable, List<BFormula> queries,
            String cutMode) {
        Machine m = new Machine(profile);
        Types types = new Types(m);
        ValueOps ops = new ValueOps(m, types);
        ProgramIndex index = new ProgramIndex(a.modules(), a.fragment());
        java.util.function.Function<Map<BStmt, Integer>, byte[]> gen = plan -> new Gen(m, types, ops, index,
                cancellable, () -> new org.j73.interp.StaticStorage(profile, a.modules(), a.fragment()))
                .queries(queries).cuts(plan).generate();
        try {
            byte[] bytes;
            String mode = cutMode != null ? cutMode : System.getProperty("j73.cut", "");
            if (index.main == null) {
                bytes = gen.apply(Map.of());
            } else if (mode.equals("every")) {
                // every statement of the body that can be is a method of its own (a test of Cuts)
                bytes = gen.apply(new Cuts(index.main).every());
            } else {
                // the loops of the body, which runs once, are methods of their own: the JIT compiles
                // them as methods rather than replacing a running interpreted frame
                Map<BStmt, Integer> plan = Boolean.parseBoolean(System.getProperty("j73.loops", "true"))
                        ? new Cuts(index.main).loops() : Map.of();
                bytes = null;
                try {
                    bytes = gen.apply(plan);
                } catch (IllegalArgumentException e) {
                    tooLarge(e);
                }
                // a body too large for one method is cut into runs, with smaller runs in each round
                double bytesPerNode = 4;
                for (int round = 0; round < 8 && (bytes == null || largestMethod(bytes) > Cuts.BUDGET); round++) {
                    try {
                        bytes = gen.apply(new Cuts(index.main).sized(bytesPerNode, Cuts.BUDGET));
                    } catch (IllegalArgumentException e) {
                        tooLarge(e);
                        bytes = null;
                    }
                    bytesPerNode *= 2;
                }
                if (bytes == null) {
                    throw new Unsupported("a program body too large to cut into methods");
                }
            }
            String dump = System.getProperty("j73.dump");
            if (dump != null) {
                try {
                    java.nio.file.Path dir = java.nio.file.Path.of(dump, "j73", "p");
                    java.nio.file.Files.createDirectories(dir);
                    java.nio.file.Files.write(dir.resolve("Program.class"), bytes);
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }
            if (Boolean.getBoolean("j73.jvm.verify")) {
                var errors = ClassFile.of().verify(bytes);
                if (!errors.isEmpty()) {
                    throw new IllegalStateException("the generated class does not verify: " + errors);
                }
            }
            return new Compiled(bytes, null);
        } catch (Unsupported e) {
            return new Compiled(null, e.getMessage());
        }
    }

    /** Rethrows an error of the class file builder unless a method was beyond the 64 KiB of code it allows. */
    private static void tooLarge(IllegalArgumentException e) {
        if (e.getMessage() == null || !e.getMessage().startsWith("Code length")) {
            throw e;
        }
    }

    /** HotSpot compiles no method with more bytes of code than this to machine code (HugeMethodLimit). */
    static final int HUGE_METHOD = 8000;

    /**
     * Warnings for the methods of a class that HotSpot leaves to its bytecode interpreter. The body
     * of the main program is cut into smaller methods, but a subroutine body is not, so a large one
     * runs much more slowly than the rest of the program.
     */
    static List<Diagnostic> hugeMethods(byte[] classFile) {
        List<Diagnostic> warnings = new ArrayList<>();
        for (java.lang.classfile.MethodModel mm : ClassFile.of().parse(classFile).methods()) {
            String name = mm.methodName().stringValue();
            int len = mm.code().map(x -> ((java.lang.classfile.attribute.CodeAttribute) x).codeLength()).orElse(0);
            if (len <= HUGE_METHOD || name.equals("<clinit>")) {
                continue;
            }
            String what;
            if (name.startsWith("p$") && name.lastIndexOf('$') > 2) {
                what = "subroutine " + name.substring(2, name.lastIndexOf('$'));
            } else if (name.equals("main$") || name.startsWith("run$")) {
                what = "a part of the main program body";
            } else {
                what = "the generated method " + name;
            }
            warnings.add(new Diagnostic(Diagnostic.Severity.WARNING, "", 0, 0, what + " compiles to a method of "
                    + len + " bytes; the JVM does not compile methods above " + HUGE_METHOD
                    + " bytes to machine code, so it runs much more slowly"));
        }
        return warnings;
    }

    /** The size in bytes of the largest method of a class other than its class initializer. */
    static int largestMethod(byte[] classFile) {
        int max = 0;
        for (java.lang.classfile.MethodModel mm : ClassFile.of().parse(classFile).methods()) {
            if (mm.methodName().equalsString("<clinit>")) {
                continue;
            }
            int len = mm.code().map(x -> ((java.lang.classfile.attribute.CodeAttribute) x).codeLength()).orElse(0);
            max = Math.max(max, len);
        }
        return max;
    }

    @Override
    public RunResult run(SourceSet source, String stdin, List<String> args, Profile profile, Duration timeLimit) {
        return run(source, () -> stdin, args, profile, timeLimit, null);
    }

    @Override
    public RunResult run(SourceSet source, String stdin, List<String> args, Profile profile, Duration timeLimit,
            Path workDir) {
        return run(source, () -> stdin, args, profile, timeLimit, workDir);
    }

    public RunResult run(SourceSet source, Supplier<String> stdin, List<String> args, Profile profile,
            Duration timeLimit, Path workDir) {
        return run(source, stdin, args, profile, timeLimit, workDir, null, null);
    }

    /**
     * Runs a program; with streams given, its standard output and standard error go to them as the
     * program writes them, and the result holds only what the run itself reports.
     */
    public RunResult run(SourceSet source, Supplier<String> stdin, List<String> args, Profile profile,
            Duration timeLimit, Path workDir, java.io.PrintStream liveOut, java.io.PrintStream liveErr) {
        FrontEnd front = new FrontEnd(source);
        ParseResult r = front.parse(StartSymbol.MODULE);
        List<Diagnostic> diags = new ArrayList<>();
        r.diagnostics().forEach(d -> diags.add(d.toSpi()));
        if (r.hasErrors()) {
            return new RunResult(RunResult.Outcome.REJECTED, "", "", -1, diags);
        }
        Analysis a = InterpEngine.analyze(front, r, profile);
        a.diagnostics().forEach(d -> diags.add(d.toSpi()));
        if (a.hasErrors()) {
            return new RunResult(RunResult.Outcome.REJECTED, "", "", -1, diags);
        }
        if (a.modules().stream().noneMatch(m -> m.module() instanceof org.j73.ast.Module.MainProgram)) {
            // as the interpreter reports it: a set of procedure modules is not a program to run
            diags.add(new Diagnostic(Diagnostic.Severity.ERROR, "", 0, 0,
                    "the complete program contains no main program module (1.1)"));
            return new RunResult(RunResult.Outcome.REJECTED, "", "", -1, diags);
        }
        long t0 = System.nanoTime();
        // without a time limit the compiled code does not look for cancellation
        Compiled c = compile(a, profile, timeLimit != null, List.of(), cutMode);
        long t1 = System.nanoTime();
        if (c.unsupported() != null) {
            List<Diagnostic> all = new ArrayList<>(diags);
            all.add(new Diagnostic(Diagnostic.Severity.ERROR, "", 0, 0, NOT_SUPPORTED + c.unsupported()));
            return new RunResult(RunResult.Outcome.REJECTED, "", "", -1, all);
        }
        diags.addAll(hugeMethods(c.classFile()));
        RunResult res = execute(c.classFile(), new Machine(profile), stdin, args, timeLimit, workDir, liveOut,
                liveErr);
        if (Boolean.getBoolean("j73.timing")) {
            System.err.printf(java.util.Locale.ROOT, "j73.timing compile %.1f ms, run %.1f ms%n", (t1 - t0) / 1e6, (System.nanoTime() - t1) / 1e6);
        }
        if (diags.isEmpty()) {
            return res;
        }
        List<Diagnostic> all = new ArrayList<>(diags);
        all.addAll(res.diagnostics());
        return new RunResult(res.outcome(), res.stdout(), res.stderr(), res.exitStatus(), all);
    }

    /** The result of {@link #compileProgram}: the class file (null if there is none) and the diagnostics. */
    public record ProgramClass(byte[] classFile, List<Diagnostic> diagnostics) {}

    /**
     * Compiles the main program of a source set ahead of time, without polls for cancellation: the
     * class runs with {@link Launcher}. A program the compiler cannot translate gives no class and a
     * diagnostic that starts with {@link #NOT_SUPPORTED}.
     */
    public static ProgramClass compileProgram(SourceSet source, Profile profile) {
        FrontEnd front = new FrontEnd(source);
        ParseResult r = front.parse(StartSymbol.MODULE);
        List<Diagnostic> diags = new ArrayList<>();
        r.diagnostics().forEach(d -> diags.add(d.toSpi()));
        if (r.hasErrors()) {
            return new ProgramClass(null, diags);
        }
        Analysis a = InterpEngine.analyze(front, r, profile);
        a.diagnostics().forEach(d -> diags.add(d.toSpi()));
        if (a.hasErrors()) {
            return new ProgramClass(null, diags);
        }
        Compiled c = compile(a, profile, false, List.of(), null);
        if (c.unsupported() != null) {
            diags.add(new Diagnostic(Diagnostic.Severity.ERROR, "", 0, 0, NOT_SUPPORTED + c.unsupported()));
            return new ProgramClass(null, diags);
        }
        diags.addAll(hugeMethods(c.classFile()));
        return new ProgramClass(c.classFile(), diags);
    }

    // ================================================================== fragments

    private record Analyzed(Analyzer analyzer, Analysis analysis, List<Diagnostic> diagnostics, boolean ok) {}

    private static Analyzed analyzed(String name, String text, StartSymbol start, Profile profile) {
        return analyzed(SourceSet.of(name, text), start, profile);
    }

    private static Analyzed analyzed(SourceSet source, StartSymbol start, Profile profile) {
        FrontEnd front = new FrontEnd(source);
        ParseResult r = front.parse(start);
        List<Diagnostic> diags = new ArrayList<>();
        r.diagnostics().forEach(d -> diags.add(d.toSpi()));
        if (r.hasErrors()) {
            return new Analyzed(null, null, diags, false);
        }
        Analyzer an = InterpEngine.analyzer(front, profile);
        Analysis a = an.analyze(r);
        a.diagnostics().forEach(d -> diags.add(d.toSpi()));
        return new Analyzed(an, a, diags, !a.hasErrors());
    }

    private static Diagnostic error(String message) {
        return new Diagnostic(Diagnostic.Severity.ERROR, "", 0, 0, message);
    }

    /** A compiled fragment, loaded: its body runs once, then its formulas are evaluated. */
    private static final class Session {
        final Class<?> k;

        Session(byte[] classFile, Machine m) throws ReflectiveOperationException {
            k = new ProgramLoader().define(Gen.CLASS_NAME, classFile);
            Io io = new Io(m, () -> "", List.of(), null, new StringBuilder(), new StringBuilder());
            k.getField("$io").set(null, io);
        }

        void run() throws Throwable {
            MethodHandle main = MethodHandles.publicLookup().findStatic(k, "main$", MethodType.methodType(void.class));
            try {
                main.invokeExact();
            } catch (Signal.Stop | Signal.Abort s) {
                // the execution ends
            }
        }

        Object query(int i) throws Throwable {
            MethodHandle q = MethodHandles.publicLookup().findStatic(k, "q$" + i, MethodType.methodType(Object.class));
            return (Object) q.invokeExact();
        }
    }

    /** The value of a query as the interpreter gives it. */
    private static Value value(Object x, Type t) {
        return switch (t) {
            case Type.Int i -> new Value.Int(java.math.BigInteger.valueOf((Long) x));
            case Type.Bit b -> new Value.Bits(new java.math.BigInteger(Long.toUnsignedString((Long) x)), b.size());
            case Type.Status s -> {
                long rep = (Long) x;
                StatusList list = s.list();
                String name = null;
                for (int j = 0; j < list.constants().size(); j++) {
                    if (list.reps().get(j) == rep) {
                        name = list.constants().get(j);
                    }
                }
                yield new Value.Status(name, rep);
            }
            case Type.Float f -> new Value.Real(x instanceof Float fl ? new java.math.BigDecimal(fl.floatValue())
                    : new java.math.BigDecimal((Double) x));
            case Type.Char ch -> new Value.Chars(new String((byte[]) x, java.nio.charset.StandardCharsets.ISO_8859_1));
            case Type.Pointer p -> (Long) x == 0 ? new Value.Null() : new Value.Pointer((Long) x);
            case Type.NullPointer p -> new Value.Null();
            case Type.Fixed f -> new Value.Real((java.math.BigDecimal) x);
            default -> throw new IllegalStateException("a query of type " + t);
        };
    }

    @Override
    public EvalResult evaluate(String declarations, String formula, Profile profile) {
        Analyzed x = analyzed("evaluate.jov", declarations + "\n" + formula, StartSymbol.FORMULA, profile);
        if (!x.ok() || x.analysis().formula() == null) {
            return new EvalResult(null, null, x.diagnostics());
        }
        BFormula f = x.analysis().formula();
        String type = f.type().toString();
        List<Diagnostic> d = new ArrayList<>(x.diagnostics());
        Compiled c = compile(x.analysis(), profile, false, List.of(f), cutMode);
        if (c.unsupported() != null) {
            d.add(error(NOT_SUPPORTED + c.unsupported()));
            return new EvalResult(null, type, d);
        }
        try {
            Session s = new Session(c.classFile(), new Machine(profile));
            s.run();
            Value v = value(s.query(0), f.type());
            return new EvalResult(org.j73.interp.Execution.show(v), type, x.diagnostics());
        } catch (J73Error e) {
            d.add(error(e.report()));
            return new EvalResult(null, type, d);
        } catch (Throwable e) {
            d.add(error("internal error: " + e));
            return new EvalResult(null, type, d);
        }
    }

    @Override
    public ExecResult execute(String declarations, String statements, List<String> formulas, Profile profile) {
        // a complete program is run as such; its queries refer to the names of the program body
        boolean program = declarations.isBlank() && statements.strip().toUpperCase(java.util.Locale.ROOT)
                .startsWith("START");
        return execute(analyzed("execute.jov", declarations + "\n" + statements,
                program ? StartSymbol.MODULE : StartSymbol.STATEMENTS, profile), formulas, profile);
    }

    @Override
    public ExecResult execute(SourceSet program, List<String> formulas, Profile profile) {
        return execute(analyzed(program, StartSymbol.MODULE, profile), formulas, profile);
    }

    private ExecResult execute(Analyzed x, List<String> formulas, Profile profile) {
        if (!x.ok()) {
            return new ExecResult(List.of(), x.diagnostics());
        }
        org.j73.sema.Scope scope = x.analysis().scope();
        for (org.j73.sema.bound.BModule m : x.analysis().modules()) {
            if (m.body() != null) {
                scope = m.body().scope();
            }
        }
        List<Diagnostic> diags = new ArrayList<>(x.diagnostics());
        // the queries are analyzed first, and compiled with the body
        List<BFormula> queries = new ArrayList<>();
        List<List<Diagnostic>> queryDiags = new ArrayList<>();
        List<Integer> index = new ArrayList<>();
        for (String text : formulas) {
            InterpEngine.Query q = InterpEngine.query(x.analysis(), scope, text);
            FrontEnd front = new FrontEnd(SourceSet.of("query.jov", q.formula()));
            ParseResult r = front.parse(StartSymbol.FORMULA);
            List<Diagnostic> qd = new ArrayList<>();
            r.diagnostics().forEach(d -> qd.add(d.toSpi()));
            Formula f = null;
            for (Node n : r.nodes()) {
                if (n instanceof Formula ff) {
                    f = ff;
                }
            }
            queryDiags.add(qd);
            if (q.scope() == null) {
                qd.add(new Diagnostic(Diagnostic.Severity.ERROR, "", 0, 0, "the program contains no subroutine "
                        + q.subroutine()));
            }
            if (r.hasErrors() || f == null || q.scope() == null) {
                index.add(-1);
                continue;
            }
            Analysis qa = x.analyzer().query(f, q.scope());
            qa.diagnostics().forEach(d -> qd.add(d.toSpi()));
            if (qa.hasErrors()) {
                index.add(-1);
                continue;
            }
            index.add(queries.size());
            queries.add(qa.formula());
        }
        Compiled c = compile(x.analysis(), profile, false, queries, cutMode);
        if (c.unsupported() != null) {
            diags.add(error(NOT_SUPPORTED + c.unsupported()));
            return new ExecResult(List.of(), diags);
        }
        List<EvalResult> values = new ArrayList<>();
        try {
            Session s = new Session(c.classFile(), new Machine(profile));
            s.run();
            for (int i = 0; i < formulas.size(); i++) {
                int qi = index.get(i);
                List<Diagnostic> qd = queryDiags.get(i);
                if (qi < 0) {
                    values.add(new EvalResult(null, null, qd));
                    continue;
                }
                BFormula f = queries.get(qi);
                try {
                    Value v = value(s.query(qi), f.type());
                    values.add(new EvalResult(org.j73.interp.Execution.show(v), f.type().toString(), qd));
                } catch (J73Error e) {
                    qd.add(error(e.report()));
                    values.add(new EvalResult(null, f.type().toString(), qd));
                }
            }
        } catch (J73Error e) {
            diags.add(error(e.report()));
        } catch (Throwable e) {
            diags.add(error("internal error: " + e));
        }
        return new ExecResult(values, diags);
    }

    /** A class loader for the classes of one run of one program. */
    private static final class ProgramLoader extends ClassLoader {
        ProgramLoader() {
            super(JvmEngine.class.getClassLoader());
        }

        Class<?> define(String name, byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }
    }

    /** Runs a compiled program on a thread of its own with a large stack. */
    public static RunResult execute(byte[] classFile, Machine m, Supplier<String> stdin, List<String> args,
            Duration limit, Path workDir) {
        return execute(classFile, m, stdin, args, limit, workDir, null, null);
    }

    /** Runs a compiled program; with streams given, its standard output and error go to them as written. */
    public static RunResult execute(byte[] classFile, Machine m, Supplier<String> stdin, List<String> args,
            Duration limit, Path workDir, java.io.PrintStream liveOut, java.io.PrintStream liveErr) {
        return execute(() -> new ProgramLoader().define(Gen.CLASS_NAME, classFile), m, stdin, args, limit,
                workDir, liveOut, liveErr);
    }

    /** Runs the class of a compiled program, which a supplier gives on the thread of the run. */
    static RunResult execute(Supplier<Class<?>> program, Machine m, Supplier<String> stdin, List<String> args,
            Duration limit, Path workDir, java.io.PrintStream liveOut, java.io.PrintStream liveErr) {
        StringBuilder out = new StringBuilder();
        StringBuilder err = new StringBuilder();
        AtomicReference<RunResult> result = new AtomicReference<>();
        Thread t = new Thread(null, () -> {
            Io io = new Io(m, stdin, args, workDir, out, err);
            if (liveOut != null) {
                io.live(liveOut, liveErr);
            }
            int status = 0;
            RunResult.Outcome outcome = RunResult.Outcome.COMPLETED;
            try {
                Class<?> k = program.get();
                MethodHandles.Lookup lookup = MethodHandles.publicLookup();
                k.getField("$io").set(null, io);
                MethodHandle main = lookup.findStatic(k, "main$", MethodType.methodType(void.class));
                main.invokeExact();
            } catch (Signal.Stop s) {
                status = s.status;
            } catch (Signal.Abort abort) {
                io.finish();
                err.append("ABORT: no active procedure call has an abort phrase (4.10)\n");
                status = 1;
            } catch (J73Error e) {
                io.finish();
                err.append(e.report()).append('\n');
                status = RUNTIME_ERROR_STATUS;
            } catch (Signal.Timeout e) {
                outcome = RunResult.Outcome.TIMEOUT;
            } catch (StackOverflowError e) {
                err.append("run-time error: the invocations nest too deeply\n");
                status = RUNTIME_ERROR_STATUS;
            } catch (ExceptionInInitializerError e) {
                outcome = RunResult.Outcome.INTERNAL_ERROR;
                trace(err, e.getCause() == null ? e : e.getCause());
            } catch (Throwable e) {
                outcome = RunResult.Outcome.INTERNAL_ERROR;
                trace(err, e);
            }
            io.finish();
            result.set(new RunResult(outcome, out.toString(), err.toString(), status, List.of()));
        }, "j73-jvm-run", STACK_SIZE);
        t.setDaemon(true);
        t.start();
        try {
            t.join(limit == null ? 0 : limit.toMillis());
            if (t.isAlive()) {
                t.interrupt();
                t.join(2000);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (t.isAlive() || result.get() == null) {
            return new RunResult(RunResult.Outcome.TIMEOUT, out.toString(), err.toString(), -1, List.of());
        }
        return result.get();
    }

    private static void trace(StringBuilder err, Throwable e) {
        err.append("internal error: ").append(e).append('\n');
        for (StackTraceElement el : e.getStackTrace()) {
            err.append("  at ").append(el).append('\n');
        }
    }
}
