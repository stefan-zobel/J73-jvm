package org.j73.engine;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.j73.ast.Formula;
import org.j73.ast.Node;
import org.j73.interp.Execution;
import org.j73.interp.RuntimeError;
import org.j73.parse.FrontEnd;
import org.j73.parse.ParseResult;
import org.j73.sema.Analysis;
import org.j73.sema.Analyzer;
import org.j73.sema.Value;
import org.j73.spi.CheckLevel;
import org.j73.spi.CheckResult;
import org.j73.spi.Diagnostic;
import org.j73.spi.EvalResult;
import org.j73.spi.ExecResult;
import org.j73.spi.J73Engine;
import org.j73.spi.LayoutResult;
import org.j73.spi.Profile;
import org.j73.spi.RunResult;
import org.j73.spi.SourceSet;
import org.j73.spi.StartSymbol;

/**
 * The J73 interpreter: the front end, the semantic analysis, and the execution of the bound tree
 * ({@link org.j73.interp}).
 */
public final class InterpEngine implements J73Engine {

    @Override
    public String name() {
        return "interp";
    }

    @Override
    public Set<Capability> capabilities() {
        return EnumSet.of(Capability.CHECK, Capability.LAYOUT, Capability.EVALUATE, Capability.EXECUTE,
                Capability.RUN);
    }

    @Override
    public Set<CheckLevel> checkLevels() {
        return EnumSet.of(CheckLevel.SYNTAX, CheckLevel.SEMANTICS);
    }

    @Override
    public CheckResult check(SourceSet source, StartSymbol start, CheckLevel level, Profile profile) {
        FrontEnd front = new FrontEnd(source);
        ParseResult r = front.parse(start);
        List<Diagnostic> out = new ArrayList<>();
        r.diagnostics().forEach(d -> out.add(d.toSpi()));
        if (level == CheckLevel.SEMANTICS && !r.hasErrors()) {
            Analysis a = analyze(front, r, profile);
            a.diagnostics().forEach(d -> out.add(d.toSpi()));
        }
        return new CheckResult(out);
    }

    /** Analyzes a parse result; compool-directives find their compools in the front end's source set. */
    public static Analysis analyze(FrontEnd front, ParseResult r, Profile profile) {
        return analyzer(front, profile).analyze(r);
    }

    public static Analyzer analyzer(FrontEnd front, Profile profile) {
        return new Analyzer(profile, name -> front.parseUnit(name, StartSymbol.MODULE));
    }

    @Override
    public LayoutResult layout(String declarations, String name, Profile profile) {
        return Layouts.layout(declarations, name, profile);
    }

    // ================================================================== execution

    /** The result of the front end and the analysis of a text, with all diagnostics. */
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
        Analyzer an = analyzer(front, profile);
        Analysis a = an.analyze(r);
        a.diagnostics().forEach(d -> diags.add(d.toSpi()));
        return new Analyzed(an, a, diags, !a.hasErrors());
    }

    private static final java.util.regex.Pattern IN_SUBROUTINE =
            java.util.regex.Pattern.compile("\\s*([A-Za-z$][A-Za-z0-9$']*)\\s*:(.*)", java.util.regex.Pattern.DOTALL);

    /**
     * A query of {@link #execute}: the text of its formula and the scope it is analyzed in, which
     * is null if the query names a subroutine the program does not contain.
     */
    public record Query(String formula, org.j73.sema.Scope scope, String subroutine) {}

    /**
     * Splits a query. A formula may be preceded by the name of a subroutine and a colon
     * ({@code BUMP: CALLS}); it is then analyzed in the scope of that subroutine, so that its
     * STATIC data can be asked for. Otherwise it is analyzed in the given scope.
     */
    public static Query query(Analysis a, org.j73.sema.Scope body, String text) {
        java.util.regex.Matcher m = IN_SUBROUTINE.matcher(text);
        if (!m.matches()) {
            return new Query(text, body, null);
        }
        String name = m.group(1).toUpperCase(java.util.Locale.ROOT);
        for (org.j73.sema.bound.BModule mod : a.modules()) {
            List<org.j73.sema.bound.BRoutine> routines = new ArrayList<>(mod.subroutines());
            if (mod.body() != null) {
                routines.add(mod.body());
            }
            org.j73.sema.bound.BRoutine r = find(routines, name);
            if (r != null) {
                return new Query(m.group(2), r.scope(), name);
            }
        }
        return new Query(m.group(2), null, name);
    }

    private static org.j73.sema.bound.BRoutine find(List<org.j73.sema.bound.BRoutine> routines, String name) {
        for (org.j73.sema.bound.BRoutine r : routines) {
            if (r.subroutine() != null && r.subroutine().name().equals(name)) {
                return r;
            }
            org.j73.sema.bound.BRoutine n = find(r.nested(), name);
            if (n != null) {
                return n;
            }
        }
        return null;
    }

    private static Diagnostic error(RuntimeError e) {
        return new Diagnostic(Diagnostic.Severity.ERROR, "", 0, 0, Execution.message(e));
    }

    @Override
    public EvalResult evaluate(String declarations, String formula, Profile profile) {
        Analyzed x = analyzed("evaluate.jov", declarations + "\n" + formula, StartSymbol.FORMULA, profile);
        if (!x.ok() || x.analysis().formula() == null) {
            return new EvalResult(null, null, x.diagnostics());
        }
        try {
            Execution.Session s = new Execution.Session(x.analysis(), profile);
            s.execute();
            Value v = s.evaluate(x.analysis().formula());
            return new EvalResult(Execution.show(v), x.analysis().formula().type().toString(), x.diagnostics());
        } catch (RuntimeError e) {
            List<Diagnostic> d = new ArrayList<>(x.diagnostics());
            d.add(error(e));
            return new EvalResult(null, x.analysis().formula().type().toString(), d);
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
        List<EvalResult> values = new ArrayList<>();
        try {
            Execution.Session s = new Execution.Session(x.analysis(), profile);
            s.execute();
            for (String text : formulas) {
                Query q = query(x.analysis(), scope, text);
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
                if (q.scope() == null) {
                    qd.add(new Diagnostic(Diagnostic.Severity.ERROR, "", 0, 0, "the program contains no subroutine "
                            + q.subroutine()));
                }
                if (r.hasErrors() || f == null || q.scope() == null) {
                    values.add(new EvalResult(null, null, qd));
                    continue;
                }
                Analysis qa = x.analyzer().query(f, q.scope());
                qa.diagnostics().forEach(d -> qd.add(d.toSpi()));
                if (qa.hasErrors()) {
                    values.add(new EvalResult(null, null, qd));
                    continue;
                }
                try {
                    Value v = s.evaluate(qa.formula());
                    values.add(new EvalResult(Execution.show(v), qa.formula().type().toString(), qd));
                } catch (RuntimeError e) {
                    qd.add(error(e));
                    values.add(new EvalResult(null, qa.formula().type().toString(), qd));
                }
            }
        } catch (RuntimeError e) {
            diags.add(error(e));
        }
        return new ExecResult(values, diags);
    }

    @Override
    public RunResult run(SourceSet source, String stdin, List<String> args, Profile profile, Duration timeLimit) {
        return run(source, () -> stdin, args, profile, timeLimit, null);
    }

    @Override
    public RunResult run(SourceSet source, String stdin, List<String> args, Profile profile, Duration timeLimit,
            java.nio.file.Path workDir) {
        return run(source, () -> stdin, args, profile, timeLimit, workDir);
    }

    /** Runs a program whose standard input is obtained when the program first reads it. */
    public RunResult run(SourceSet source, java.util.function.Supplier<String> stdin, List<String> args,
            Profile profile, Duration timeLimit, java.nio.file.Path workDir) {
        FrontEnd front = new FrontEnd(source);
        ParseResult r = front.parse(StartSymbol.MODULE);
        List<Diagnostic> diags = new ArrayList<>();
        r.diagnostics().forEach(d -> diags.add(d.toSpi()));
        if (r.hasErrors()) {
            return new RunResult(RunResult.Outcome.REJECTED, "", "", -1, diags);
        }
        Analysis a = analyze(front, r, profile);
        a.diagnostics().forEach(d -> diags.add(d.toSpi()));
        if (a.hasErrors()) {
            return new RunResult(RunResult.Outcome.REJECTED, "", "", -1, diags);
        }
        RunResult res = Execution.run(a, profile, stdin, args, timeLimit, workDir);
        if (diags.isEmpty()) {
            return res;
        }
        List<Diagnostic> all = new ArrayList<>(diags);
        all.addAll(res.diagnostics());
        return new RunResult(res.outcome(), res.stdout(), res.stderr(), res.exitStatus(), all);
    }
}
