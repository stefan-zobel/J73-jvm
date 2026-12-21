package org.j73.sema.bound;

import java.util.List;
import org.j73.sema.Scope;
import org.j73.sema.Symbol;

/**
 * The body of a subroutine or of the program-body after semantic analysis.
 *
 * @param subroutine the subroutine, or null for a program-body or a fragment
 * @param scope the scope of its names
 * @param statements its statements
 * @param labels the labels before its END
 * @param nested the nested subroutine definitions
 */
public record BRoutine(Symbol.Subroutine subroutine, Scope scope, List<BStmt> statements, List<Symbol.Label> labels,
        List<BRoutine> nested) {

    public BRoutine {
        statements = List.copyOf(statements);
        labels = List.copyOf(labels);
        nested = List.copyOf(nested);
    }
}
