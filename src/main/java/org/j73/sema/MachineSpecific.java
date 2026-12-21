package org.j73.sema;

import java.util.List;
import org.j73.ast.Name;

/**
 * The machine-specific functions of this implementation (1589C 3.5): mathematical functions
 * declared at system scope, so that a program may declare the same names for its own purposes.
 * Unlike ordinary functions they take a floating argument of any precision (see
 * docs/runtime-io.md).
 */
public final class MachineSpecific {

    /** The functions of one floating argument whose result has the argument's type. */
    public static final List<String> UNARY = List.of("SQRT", "SIN", "COS", "TAN", "ARCSIN", "ARCCOS", "ARCTAN",
            "EXP", "LN", "LOG10");
    /** The function of two floating arguments of the same type. */
    public static final String ARCTAN2 = "ARCTAN2";
    /** The functions of one floating argument whose result is {@code S MAXINTSIZE}. */
    public static final List<String> INTEGER = List.of("FLOOR", "CEILING");

    private MachineSpecific() {}

    /** Declares the machine-specific functions in the system scope. */
    static void declare(Scope system) {
        for (String n : UNARY) {
            system.add(function(n));
        }
        system.add(function(ARCTAN2));
        for (String n : INTEGER) {
            system.add(function(n));
        }
    }

    private static Symbol.Subroutine function(String name) {
        Symbol.Subroutine s = new Symbol.Subroutine(name, new Name(name, null));
        s.function = true;
        s.machineSpecific = true;
        s.signatureDone = true;
        return s;
    }

    /** The number of arguments of a machine-specific function. */
    public static int arity(String name) {
        return name.equals(ARCTAN2) ? 2 : 1;
    }
}
