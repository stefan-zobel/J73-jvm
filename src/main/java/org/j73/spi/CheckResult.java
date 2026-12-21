package org.j73.spi;

import java.util.List;

/** The result of {@link J73Engine#check}. */
public record CheckResult(List<Diagnostic> diagnostics) {

    public CheckResult {
        diagnostics = List.copyOf(diagnostics);
    }

    /** Whether the text was accepted: no diagnostic is an error. */
    public boolean accepted() {
        return diagnostics.stream().noneMatch(d -> d.severity() == Diagnostic.Severity.ERROR);
    }

    /** The lines with errors, in order. */
    public List<Integer> errorLines() {
        return diagnostics.stream().filter(d -> d.severity() == Diagnostic.Severity.ERROR)
                .map(Diagnostic::line).sorted().distinct().toList();
    }
}
