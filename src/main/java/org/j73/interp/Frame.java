package org.j73.interp;

import java.util.HashMap;
import java.util.Map;
import org.j73.sema.ControlLetter;
import org.j73.sema.Symbol;
import org.j73.sema.Value;

/**
 * The invocation of a routine: a subroutine, or the program body or fragment (subroutine null).
 * Automatic data lives in the frame's words on the stack; formal parameters bound by reference
 * refer to the storage of the actual parameters.
 */
final class Frame {

    /** A statement name passed as an actual parameter, with the invocation it belongs to (3.3, 4.7). */
    record LabelArg(Symbol.Label label, Frame frame) {}

    /** A subroutine passed as an actual parameter, with the environment it was named in (3.3). */
    record SubroutineArg(Symbol.Subroutine subroutine, Frame environment) {}

    final Symbol.Subroutine subroutine;
    /** The invocation of the lexically enclosing subroutine, or null. */
    final Frame link;
    final Storage.RoutineLayout layout;
    /** The first word of the automatic data. */
    final long base;
    /** Formal data parameters bound by reference: the first word of the actual parameter. */
    final Map<Symbol, Long> references = new HashMap<>();
    /** Formal table parameters with the entry counts of the actual table (for * dimensions). */
    final Map<Symbol, long[]> counts = new HashMap<>();
    /** Formal tables of a * dimension bound by value: their separate objects are referenced. */
    final java.util.Set<Symbol> copies = new java.util.HashSet<>();
    final Map<Symbol.Label, LabelArg> labels = new HashMap<>();
    final Map<Symbol.Subroutine, SubroutineArg> subroutines = new HashMap<>();
    /** Whether the function name has been assigned a value (3.2). */
    boolean resultAssigned;
    /** The values of the control letters of the active loops (4.2). */
    final Map<ControlLetter, Value> letters = new HashMap<>();

    Frame(Symbol.Subroutine subroutine, Frame link, Storage.RoutineLayout layout, long base) {
        this.subroutine = subroutine;
        this.link = link;
        this.layout = layout;
        this.base = base;
    }

    /** The invocation, along the static links, of the subroutine that owns a name (null: none). */
    Frame of(Symbol.Subroutine owner) {
        for (Frame f = this; f != null; f = f.link) {
            if (f.subroutine == owner) {
                return f;
            }
        }
        return null;
    }
}
