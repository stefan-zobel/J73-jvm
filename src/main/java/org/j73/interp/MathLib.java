package org.j73.interp;

import java.util.List;
import org.j73.sema.Type;
import org.j73.sema.Value;

/**
 * The machine-specific functions of this implementation (1589C 3.5; docs/runtime-io.md). The result
 * is computed in double precision and rounded to the implemented precision of the result type.
 */
final class MathLib {

    private MathLib() {}

    /**
     * Calls a machine-specific function.
     *
     * @param type the type of the (converted) arguments, a floating type
     */
    static Value call(Interpreter in, String name, List<Value> args, Type type) {
        Type.Float t = (Type.Float) type;
        double x = args.getFirst().asNumber().doubleValue();
        switch (name) {
            case "FLOOR", "CEILING" -> {
                java.math.BigInteger r = Interpreter.floor(args.getFirst().asNumber(), name.equals("CEILING"));
                in.ops.checkInteger(new Type.Int(true, in.m.maxIntSize), r);
                return new Value.Int(r);
            }
            case "ARCTAN2" -> {
                double xx = args.get(1).asNumber().doubleValue();
                if (x == 0 && xx == 0) {
                    throw domain(name, "both arguments are zero");
                }
                double r = Math.atan2(x, xx);
                // zero only for a zero argument; otherwise the result is too small for a double
                return in.floating(r == 0 && x != 0 ? Double.NaN : r, t, name);
            }
            default -> {
            }
        }
        double r = switch (name) {
            case "SQRT" -> {
                if (x < 0) {
                    throw domain(name, "the argument is negative");
                }
                yield Math.sqrt(x);
            }
            case "SIN" -> Math.sin(x);
            case "COS" -> Math.cos(x);
            case "TAN" -> Math.tan(x);
            case "ARCSIN" -> {
                if (Math.abs(x) > 1) {
                    throw domain(name, "the argument lies outside -1 .. 1");
                }
                yield Math.asin(x);
            }
            case "ARCCOS" -> {
                if (Math.abs(x) > 1) {
                    throw domain(name, "the argument lies outside -1 .. 1");
                }
                yield Math.acos(x);
            }
            case "ARCTAN" -> Math.atan(x);
            case "EXP" -> {
                double e = Math.exp(x);
                // never zero: the result is too small for a double
                yield e == 0 ? Double.NaN : e;
            }
            case "LN" -> {
                if (x <= 0) {
                    throw domain(name, "the argument is not positive");
                }
                yield Math.log(x);
            }
            case "LOG10" -> {
                if (x <= 0) {
                    throw domain(name, "the argument is not positive");
                }
                yield Math.log10(x);
            }
            default -> throw new RuntimeError(null, "unknown machine-specific function " + name);
        };
        return in.floating(r, t, name);
    }

    private static RuntimeError domain(String name, String why) {
        return new RuntimeError(null, name + ": " + why + " (docs/runtime-io.md)");
    }
}
