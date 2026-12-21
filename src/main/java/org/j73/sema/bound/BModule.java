package org.j73.sema.bound;

import java.util.List;
import org.j73.ast.Module;
import org.j73.sema.Scope;

/**
 * A module after semantic analysis (1589C 1.2).
 *
 * @param module the syntax tree of the module
 * @param scope the scope of the module's own names; its parent is the compool scope
 * @param body the program-body of a main program module, or null
 * @param subroutines the non-nested subroutine definitions
 */
public record BModule(Module module, Scope scope, BRoutine body, List<BRoutine> subroutines) {

    public BModule {
        subroutines = List.copyOf(subroutines);
    }
}
