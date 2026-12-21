package org.j73.interp;

import java.math.BigInteger;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.j73.rt.Io;
import org.j73.sema.Type;
import org.j73.sema.Value;

/**
 * The procedures of the supplied compool J73IO for the interpreter: converts between the values of
 * the interpreter and the typed arguments of the shared runtime {@link Io}, which implements them.
 */
final class Library {

    /** A procedure of the library: the input values and the output values, both of the formal types. */
    interface Routine {
        Value call(List<Value> inputs, Value[] outputs);
    }

    static final int MAXREC = Io.MAXREC;

    private final Io io;
    final Map<String, Routine> routines = new HashMap<>();

    Library(Interpreter in, Supplier<String> stdin, List<String> args, Path workDir, StringBuilder stdout,
            StringBuilder stderr) {
        this.io = new Io(in.m, stdin, args, workDir, stdout, stderr);
        define();
    }

    private static long integer(Value v) {
        BigInteger b = v.asInteger();
        return b.bitLength() > 63 ? (b.signum() < 0 ? Long.MIN_VALUE : Long.MAX_VALUE) : b.longValue();
    }

    private static String chars(Value v) {
        return ((Value.Chars) v).value();
    }

    private static Value.Chars padded(String s) {
        return new Value.Chars(s + " ".repeat(MAXREC - s.length()));
    }

    /** Shuts every open unit at the end of the program (docs/runtime-io.md). */
    void finish() {
        io.finish();
    }

    /** FSTAT (its result type is the status type IOSTAT). */
    Value fstat(Value unit, Type result) {
        String constant = Io.STATUS_NAMES.get(io.fstat(integer(unit)));
        return new Value.Status(constant, ((Type.Status) result).list().rep(constant));
    }

    private void define() {
        routines.put("FSTAT", (ins, outs) -> null);
        routines.put("OPENIN", (ins, outs) -> {
            io.openin(integer(ins.get(0)), chars(ins.get(1)));
            return null;
        });
        routines.put("OPENOUT", (ins, outs) -> {
            io.openout(integer(ins.get(0)), chars(ins.get(1)));
            return null;
        });
        routines.put("SHUTIN", (ins, outs) -> {
            io.shutin(integer(ins.get(0)));
            return null;
        });
        routines.put("SHUTOUT", (ins, outs) -> {
            io.shutout(integer(ins.get(0)));
            return null;
        });
        routines.put("REWIND", (ins, outs) -> {
            io.rewind(integer(ins.get(0)));
            return null;
        });
        routines.put("INPUT", (ins, outs) -> {
            String r = io.input(integer(ins.get(0)));
            outs[0] = padded(r == null ? "" : r);
            outs[1] = Value.Int.of(r == null ? 0 : r.length());
            return null;
        });
        routines.put("RECTRM", (ins, outs) ->
                new Value.Bits(io.rectrm(integer(ins.get(0))) ? BigInteger.ONE : BigInteger.ZERO, 1));
        routines.put("OUTPUT", (ins, outs) -> {
            io.output(integer(ins.get(0)), chars(ins.get(1)), integer(ins.get(2)));
            return null;
        });
        routines.put("PUTA", (ins, outs) -> {
            io.puta(integer(ins.get(0)), chars(ins.get(1)), integer(ins.get(2)));
            return null;
        });
        routines.put("PUTI", (ins, outs) -> {
            io.puti(integer(ins.get(0)), ins.get(1).asInteger().longValueExact(), integer(ins.get(2)));
            return null;
        });
        routines.put("PUTF", (ins, outs) -> {
            io.putf(integer(ins.get(0)), ins.get(1).asNumber(), integer(ins.get(2)), integer(ins.get(3)));
            return null;
        });
        routines.put("PUTE", (ins, outs) -> {
            io.pute(integer(ins.get(0)), ins.get(1).asNumber(), integer(ins.get(2)), integer(ins.get(3)));
            return null;
        });
        routines.put("PUTB", (ins, outs) -> {
            io.putb(integer(ins.get(0)), ((Value.Bits) ins.get(1)).bits().longValue(), integer(ins.get(2)),
                    integer(ins.get(3)));
            return null;
        });
        routines.put("PUTX", (ins, outs) -> {
            io.putx(integer(ins.get(0)), integer(ins.get(1)));
            return null;
        });
        routines.put("PUTT", (ins, outs) -> {
            io.putt(integer(ins.get(0)), integer(ins.get(1)));
            return null;
        });
        routines.put("ENDREC", (ins, outs) -> {
            io.endrec(integer(ins.get(0)));
            return null;
        });
        routines.put("GETI", (ins, outs) -> {
            outs[0] = Value.Int.of(io.geti(integer(ins.get(0))));
            return null;
        });
        routines.put("GETF", (ins, outs) -> {
            outs[0] = new Value.Real(io.getf(integer(ins.get(0))));
            return null;
        });
        routines.put("GETD", (ins, outs) -> {
            outs[0] = new Value.Real(io.getd(integer(ins.get(0))));
            return null;
        });
        routines.put("ARGCNT", (ins, outs) -> Value.Int.of(io.argcnt()));
        routines.put("GETARG", (ins, outs) -> {
            String a = io.getarg(integer(ins.get(0)));
            outs[0] = padded(a == null ? "" : a.length() > MAXREC ? a.substring(0, MAXREC) : a);
            outs[1] = Value.Int.of(a == null ? -1 : Math.min(a.length(), MAXREC));
            return null;
        });
        routines.put("RANDOM", (ins, outs) -> new Value.Real(io.random()));
        routines.put("RANINT", (ins, outs) -> {
            try {
                return Value.Int.of(io.ranint(ins.get(0).asInteger().longValueExact(),
                        ins.get(1).asInteger().longValueExact()));
            } catch (Io.Failure e) {
                throw new RuntimeError(null, e.getMessage());
            }
        });
        routines.put("RANSET", (ins, outs) -> {
            io.ranset(ins.get(0).asInteger());
            return null;
        });
        routines.put("ELAPSE", (ins, outs) -> new Value.Real(io.elapse()));
        routines.put("GETDAT", (ins, outs) -> {
            outs[0] = new Value.Chars(io.getdat());
            return null;
        });
        routines.put("GETTIM", (ins, outs) -> {
            outs[0] = new Value.Chars(io.gettim());
            return null;
        });
    }
}
