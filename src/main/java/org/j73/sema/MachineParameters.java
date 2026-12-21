package org.j73.sema;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.j73.ast.Formula;
import org.j73.sema.bound.BFormula;

/**
 * The implementation parameters (1589C 1.4). They are system-defined names that the programmer
 * may redeclare (1.3.2); a name is a machine parameter only if no declaration of it is visible.
 */
final class MachineParameters {

    private static final Set<String> SCALARS = Set.of("BITSINBYTE", "BITSINWORD", "LOCSINWORD", "BYTESINWORD",
            "BITSINPOINTER", "INTPRECISION", "FLOATPRECISION", "FIXEDPRECISION", "FLOATRADIX", "MAXFLOATPRECISION",
            "MAXFIXEDPRECISION", "MAXINTSIZE", "MAXBYTES", "MAXBITS", "MAXTABLESIZE", "MAXSTOP", "MINSTOP",
            "MAXSIGDIGITS");

    /** Parameters with arguments, and the number of arguments. */
    private static final Map<String, Integer> FUNCTIONS = Map.ofEntries(Map.entry("BYTEPOS", 1),
            Map.entry("IMPLFLOATPRECISION", 1), Map.entry("IMPLFIXEDPRECISION", 2), Map.entry("IMPLINTSIZE", 1),
            Map.entry("MAXINT", 1), Map.entry("MININT", 1), Map.entry("MINSIZE", 1), Map.entry("MINFRACTION", 1),
            Map.entry("MINSCALE", 1), Map.entry("MINRELPRECISION", 1), Map.entry("MAXFLOAT", 1),
            Map.entry("MINFLOAT", 1), Map.entry("FLOATRELPRECISION", 1), Map.entry("FLOATUNDERFLOW", 1),
            Map.entry("MAXFIXED", 2), Map.entry("MINFIXED", 2));

    private final Analyzer a;
    private final Formulas formulas;
    private final Machine m;

    MachineParameters(Analyzer analyzer, Formulas formulas) {
        this.a = analyzer;
        this.formulas = formulas;
        this.m = analyzer.machine;
    }

    static boolean isParameter(String key) {
        return SCALARS.contains(key) || FUNCTIONS.containsKey(key);
    }

    BFormula bind(Formula.Ref r, Scope s) {
        String name = r.name().key();
        if (r.dereference() != null || r.outputs() != null) {
            return invalid(r, name + " is an implementation parameter (1.4)");
        }
        if (SCALARS.contains(name)) {
            if (r.inputs() != null) {
                return invalid(r, name + " is an implementation parameter without arguments (1.4)");
            }
            long v = switch (name) {
                case "BITSINBYTE" -> m.bitsInByte;
                case "BITSINWORD" -> m.bitsInWord;
                case "LOCSINWORD" -> m.locsInWord;
                case "BYTESINWORD" -> m.bytesInWord;
                case "BITSINPOINTER" -> m.bitsInPointer;
                case "INTPRECISION" -> m.intPrecision;
                case "FLOATPRECISION" -> m.floatPrecision;
                case "FIXEDPRECISION" -> m.fixedPrecision;
                case "FLOATRADIX" -> m.floatRadix;
                case "MAXFLOATPRECISION" -> m.maxFloatPrecision;
                case "MAXFIXEDPRECISION" -> m.maxFixedPrecision;
                case "MAXINTSIZE" -> m.maxIntSize;
                case "MAXBYTES" -> m.maxBytes;
                case "MAXBITS" -> m.maxBits;
                case "MAXTABLESIZE" -> m.maxTableSize;
                case "MAXSTOP" -> m.maxStop;
                case "MINSTOP" -> m.minStop;
                default -> m.maxSigDigits;
            };
            return integer(name, List.of(), BigInteger.valueOf(v), r);
        }
        int arity = FUNCTIONS.get(name);
        if (r.inputs() == null || r.inputs().size() != arity) {
            return invalid(r, name + " takes " + arity + " argument" + (arity == 1 ? "" : "s") + " (1.4)");
        }
        List<BFormula> args = new ArrayList<>();
        switch (name) {
            case "MINFRACTION", "MINSCALE", "MINRELPRECISION" -> {
                BFormula x = formulas.bindSettled(r.inputs().getFirst(), s);
                if (x.type().isError()) {
                    return new BFormula.Invalid(r.span());
                }
                if (!(x.type() instanceof Type.Float) || x.value() == null) {
                    return invalid(r, "the argument of " + name + " is a compile-time floating formula (1.4)");
                }
                BigDecimal v = x.value().asNumber();
                if (v.signum() <= 0) {
                    return invalid(r, "the argument of " + name + " must be greater than zero (1.4)");
                }
                args.add(x);
                int result = switch (name) {
                    case "MINFRACTION" -> Machine.minFraction(v);
                    case "MINSCALE" -> Machine.minScale(v);
                    default -> {
                        if (v.compareTo(m.floatRelPrecision(m.maxFloatPrecision)) < 0) {
                            a.error(r.span(), "the argument of MINRELPRECISION must be at least"
                                    + " FLOATRELPRECISION(MAXFLOATPRECISION) (1.4)");
                        }
                        yield m.minRelPrecision(v);
                    }
                };
                return integer(name, args, BigInteger.valueOf(result), r);
            }
            case "MINSIZE" -> {
                BigInteger v = formulas.compileTimeInteger(r.inputs().getFirst(), s, "the argument of MINSIZE");
                if (v == null) {
                    return new BFormula.Invalid(r.span());
                }
                return integer(name, args, BigInteger.valueOf(Machine.minSize(v)), r);
            }
            default -> {
            }
        }
        List<Integer> ints = new ArrayList<>();
        for (Formula f : r.inputs()) {
            Integer v = formulas.compileTimeInt(f, s, "the argument of " + name);
            if (v == null) {
                return new BFormula.Invalid(r.span());
            }
            ints.add(v);
        }
        int x = ints.getFirst();
        switch (name) {
            case "BYTEPOS" -> {
                if (x < 0 || x >= m.bytesInWord) {
                    return invalid(r, "the argument of BYTEPOS is between 0 and BYTESINWORD-1 (1.4)");
                }
                return integer(name, args, BigInteger.valueOf(m.bytePos.get(x)), r);
            }
            case "IMPLFLOATPRECISION", "IMPLINTSIZE", "IMPLFIXEDPRECISION" -> {
                int v = switch (name) {
                    case "IMPLFLOATPRECISION" -> m.implFloat(x);
                    case "IMPLINTSIZE" -> m.implInt(x);
                    default -> m.implFixed(x, ints.get(1));
                };
                if (v < 0) {
                    return invalid(r, "the argument of " + name + " exceeds what the implementation supports (1.4)");
                }
                return integer(name, args, BigInteger.valueOf(v), r);
            }
            case "MAXINT" -> {
                return integer(name, args, Machine.maxInt(x), r);
            }
            case "MININT" -> {
                return integer(name, args, Machine.minInt(x), r);
            }
            case "MAXFLOAT", "MINFLOAT", "FLOATRELPRECISION", "FLOATUNDERFLOW" -> {
                if (x <= 0 || x > m.maxFloatPrecision) {
                    return invalid(r, "the precision of " + name + " must be greater than zero and not exceed"
                            + " MAXFLOATPRECISION (1.4)");
                }
                BigDecimal v = switch (name) {
                    case "MAXFLOAT" -> m.maxFloat(x);
                    case "MINFLOAT" -> m.minFloat(x);
                    case "FLOATRELPRECISION" -> m.floatRelPrecision(x);
                    default -> m.floatUnderflow(x);
                };
                return new BFormula.MachineParameter(name, args, new Type.Float(x), new Value.Real(v), r.span());
            }
            default -> {
                int f = ints.get(1);
                Type.Fixed t = new Type.Fixed(x, f);
                if (!formulas.validFixed(t)) {
                    return invalid(r, t + " is not a valid fixed type (2.1.1.3)");
                }
                BigDecimal v = name.equals("MAXFIXED") ? Machine.maxFixed(x, f) : Machine.minFixed(x, f);
                return new BFormula.MachineParameter(name, args, t, new Value.Real(v), r.span());
            }
        }
    }

    /** An integer machine parameter: the type of an integer literal with that value (1.4). */
    private BFormula integer(String name, List<BFormula> args, BigInteger v, Formula.Ref r) {
        return new BFormula.MachineParameter(name, args, m.literalType(v), new Value.Int(v), r.span());
    }

    private BFormula invalid(Formula.Ref r, String message) {
        a.error(r.span(), message);
        return new BFormula.Invalid(r.span());
    }
}
