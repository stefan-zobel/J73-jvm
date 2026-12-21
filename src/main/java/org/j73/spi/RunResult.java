package org.j73.spi;

import java.util.List;

/**
 * The result of {@link J73Engine#run}.
 *
 * @param outcome how the run ended
 * @param stdout the standard output
 * @param stderr the standard error
 * @param exitStatus the exit status: the value of a STOP statement, 0 after a normal end
 * @param diagnostics compile-time diagnostics, if the program was rejected
 */
public record RunResult(Outcome outcome, String stdout, String stderr, int exitStatus,
        List<Diagnostic> diagnostics) {

    /** How a run ended. */
    public enum Outcome {
        /** The program ran and ended (normally, by STOP or by an ABORT that was not handled). */
        COMPLETED,
        /** The program was rejected at compile time. */
        REJECTED,
        /** The program exceeded its time limit. */
        TIMEOUT,
        /** The implementation failed; the message is in stderr. */
        INTERNAL_ERROR
    }

    public RunResult {
        diagnostics = List.copyOf(diagnostics);
    }
}
