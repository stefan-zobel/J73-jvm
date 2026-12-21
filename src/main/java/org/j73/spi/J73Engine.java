package org.j73.spi;

import java.time.Duration;
import java.util.List;
import java.util.Set;

/**
 * An implementation of J73 as the test harness sees it.
 *
 * <p>An engine announces what it can do with {@link #capabilities()}; the harness only calls the
 * methods of announced capabilities and skips the cases of the others.
 */
public interface J73Engine {

    /** What an engine can do. */
    enum Capability {
        /** {@link #check}: parse and check source text. */
        CHECK,
        /** {@link #evaluate}: evaluate a formula. */
        EVALUATE,
        /** {@link #execute}: execute statements, then evaluate formulas. */
        EXECUTE,
        /** {@link #layout}: compute the storage layout of a data object. */
        LAYOUT,
        /** {@link #run}: run a complete program. */
        RUN
    }

    /** A short name, such as {@code interp} or {@code jvm}; it names pass lists and reports. */
    String name();

    /** The capabilities of this engine. */
    Set<Capability> capabilities();

    /**
     * The levels at which {@link #check} works. An engine that only parses checks at {@link
     * CheckLevel#SYNTAX} whatever level is asked for; the harness then counts only the cases whose
     * expectation the syntax decides.
     */
    default Set<CheckLevel> checkLevels() {
        return Set.of(CheckLevel.SYNTAX, CheckLevel.SEMANTICS);
    }

    /**
     * Parses and checks source text that is derived from the given start symbol.
     *
     * @param level whether to parse only or to check the static rules as well
     * @return the diagnostics; the text is accepted if there is no error
     */
    default CheckResult check(SourceSet source, StartSymbol start, CheckLevel level, Profile profile) {
        throw new UnsupportedOperationException(name() + ": check");
    }

    /**
     * Evaluates a formula in the scope of the given declarations, which may be empty.
     *
     * @return the value and the type of the formula, in J73 notation
     */
    default EvalResult evaluate(String declarations, String formula, Profile profile) {
        throw new UnsupportedOperationException(name() + ": evaluate");
    }

    /**
     * Executes statements in the scope of the given declarations, then evaluates formulas in the
     * resulting state. The statements may begin with declarations of their own, which are in
     * scope for the formulas. Data objects that are not initialized have no defined value;
     * the cases only ask for values the statements determine.
     *
     * @return the value and the type of each formula, in J73 notation
     */
    default ExecResult execute(String declarations, String statements, List<String> formulas,
            Profile profile) {
        throw new UnsupportedOperationException(name() + ": execute");
    }

    /**
     * Runs a complete program, then evaluates formulas in the scope of the body of its main
     * program module. The first unit of the source set holds the program; further units are read
     * when a directive names them, as for {@link #run}. A formula may be preceded by the name of
     * a subroutine and a colon, as in {@code BUMP: CALLS}; it is then evaluated in the scope of
     * that subroutine, which gives access to its STATIC data.
     *
     * @return the value and the type of each formula, in J73 notation
     */
    default ExecResult execute(SourceSet program, List<String> formulas, Profile profile) {
        if (program.units().size() == 1) {
            return execute("", program.units().getFirst().text(), formulas, profile);
        }
        throw new UnsupportedOperationException(name() + ": execute a program of several units");
    }

    /** Computes the storage layout of the data object {@code name} declared in the declarations. */
    default LayoutResult layout(String declarations, String name, Profile profile) {
        throw new UnsupportedOperationException(name() + ": layout");
    }

    /**
     * Runs a complete program.
     *
     * @param stdin the standard input of the program
     * @param args the command line arguments of the program
     * @param timeLimit the CPU time the program may use
     */
    default RunResult run(SourceSet source, String stdin, List<String> args, Profile profile,
            Duration timeLimit) {
        throw new UnsupportedOperationException(name() + ": run");
    }

    /**
     * Runs a complete program whose relative file names are resolved against {@code workDir}
     * (the working directory of the process if it is null).
     */
    default RunResult run(SourceSet source, String stdin, List<String> args, Profile profile,
            Duration timeLimit, java.nio.file.Path workDir) {
        if (workDir == null) {
            return run(source, stdin, args, profile, timeLimit);
        }
        throw new UnsupportedOperationException(name() + ": run in a working directory");
    }
}
