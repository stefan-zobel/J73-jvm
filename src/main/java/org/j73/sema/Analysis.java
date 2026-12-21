package org.j73.sema;

import java.util.List;
import org.j73.diag.Diagnostic;
import org.j73.sema.bound.BFormula;
import org.j73.sema.bound.BModule;
import org.j73.sema.bound.BRoutine;

/**
 * The result of semantic analysis.
 *
 * @param modules the analyzed modules (start symbol MODULE)
 * @param fragment the declarations and statements of a fragment, or null
 * @param formula the formula of a FORMULA fragment, or null
 * @param scope the scope of a fragment's names, or of the last module
 * @param diagnostics the semantic diagnostics
 */
public record Analysis(List<BModule> modules, BRoutine fragment, BFormula formula, Scope scope,
        List<Diagnostic> diagnostics) {

    public Analysis {
        modules = List.copyOf(modules);
        diagnostics = List.copyOf(diagnostics);
    }

    public boolean hasErrors() {
        return diagnostics.stream().anyMatch(d -> d.severity() == org.j73.spi.Diagnostic.Severity.ERROR);
    }
}
