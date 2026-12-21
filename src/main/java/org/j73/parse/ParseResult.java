package org.j73.parse;

import java.util.List;

import org.j73.ast.Directive;
import org.j73.ast.Node;
import org.j73.diag.Diagnostic;
import org.j73.spi.StartSymbol;

/**
 * The result of parsing a text.
 *
 * @param start what the text was parsed as
 * @param nodes the modules, declarations, statements, or the one formula
 * @param directives the directives in text order
 * @param diagnostics all diagnostics of scanning and parsing
 */
public record ParseResult(StartSymbol start, List<Node> nodes, List<Directive> directives,
        List<Diagnostic> diagnostics) {

    public boolean hasErrors() {
        return diagnostics.stream().anyMatch(d -> d.severity() == org.j73.spi.Diagnostic.Severity.ERROR);
    }
}
