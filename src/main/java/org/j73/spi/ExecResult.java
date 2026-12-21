package org.j73.spi;

import java.util.List;

/**
 * The result of {@link J73Engine#execute}.
 *
 * @param values the value and type of each formula, in the order of the request; empty if the
 *     declarations or statements were rejected or their execution failed
 * @param diagnostics the diagnostics of checking and executing the statements
 */
public record ExecResult(List<EvalResult> values, List<Diagnostic> diagnostics) {

    public ExecResult {
        values = List.copyOf(values);
        diagnostics = List.copyOf(diagnostics);
    }
}
