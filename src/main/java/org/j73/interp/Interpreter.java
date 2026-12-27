package org.j73.interp;

import static org.j73.lex.TokenKind.*;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.j73.lex.TokenKind;
import org.j73.rt.Memory;
import org.j73.sema.Machine;
import org.j73.sema.Scope;
import org.j73.sema.StatusList;
import org.j73.sema.Symbol;
import org.j73.sema.TableShape;
import org.j73.sema.Type;
import org.j73.sema.Types;
import org.j73.sema.Value;
import org.j73.sema.ValueOps;
import org.j73.sema.bound.BFormula;
import org.j73.sema.bound.BRoutine;
import org.j73.sema.bound.BStmt;
import org.j73.source.Span;
import org.j73.spi.Profile;

/**
 * Executes bound J73 programs (1589C 3, 4, 5, 6, 7). Values are computed with the rules of
 * {@link ValueOps}, which the semantic analysis uses for compile-time values as well; data lives in
 * a simulated word memory in the representation of the profile's machine ({@link Representation}).
 *
 * <p>A violated run-time constraint stops the program with a {@link RuntimeError}.
 */
public final class Interpreter {

    /** The time limit of a run has passed. */
    public static final class Timeout extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Timeout() {
            super("time limit exceeded", null, false, false);
        }
    }

    final Machine m;
    final Types types;
    final ValueOps ops;
    final Representation rep;
    final Memory mem;
    final Storage storage;
    final Program program;
    final Library library;
    private final int w;
    private final Map<BRoutine, Code> codes = new HashMap<>();
    /** The number of active invocations of each subroutine (3.1, 3.2). */
    private final Map<Symbol.Subroutine, Integer> active = new HashMap<>();
    private final long deadline;
    private int ticks;

    Interpreter(Profile profile, Program program, Supplier<String> stdin, List<String> args,
            java.nio.file.Path workDir, StringBuilder stdout, StringBuilder stderr, long deadline) {
        this.m = new Machine(profile);
        this.types = new Types(m);
        this.ops = new ValueOps(m, types);
        this.rep = new Representation(ops);
        int locBits = 63 - Long.numberOfLeadingZeros(Math.max(1, m.locsInWord));
        this.mem = new Memory(m.bitsInWord, m.bitsInPointer - locBits);
        this.w = m.bitsInWord;
        this.program = program;
        this.storage = new Storage(this);
        this.library = new Library(this, stdin, args, workDir, stdout, stderr);
        this.deadline = deadline;
    }

    // ================================================================== entry points

    /** Executes a routine without parameters (the program body or a fragment) in a new frame. */
    void runBody(BRoutine body) {
        Storage.RoutineLayout layout = storage.layout(null, body.scope());
        long mark = mem.stackMark();
        Frame f = new Frame(null, null, layout, mem.push(layout.words()));
        try {
            execute(code(body), f);
        } finally {
            mem.pop(mark);
        }
    }

    /** Evaluates a formula in the context of the program body or a fragment (no automatic data). */
    Value evaluate(BFormula f) {
        try {
            return eval(f, null);
        } catch (ValueOps.Violation v) {
            throw new RuntimeError(v.constraint, v.getMessage()).at(f.span());
        } catch (RuntimeError e) {
            throw e.at(f.span());
        } catch (org.j73.rt.J73Error e) {
            throw new RuntimeError(e.constraint, e.getMessage()).at(f.span());
        }
    }

    private Code code(BRoutine r) {
        return codes.computeIfAbsent(r, Code::lower);
    }

    private void tick() {
        if ((++ticks & 0xFFF) == 0) {
            if (System.nanoTime() > deadline || Thread.currentThread().isInterrupted()) {
                throw new Timeout();
            }
        }
    }

    // ================================================================== storage access

    Value read(Place p) {
        if (p.type() instanceof Type.Char) {
            return readChars(p.bit(), p.width(), (int) (p.width() / m.bitsInByte));
        }
        return rep.decode(readBits(p), p.type(), (int) p.width());
    }

    /** The bits of a place, as they are. */
    private BigInteger readBits(Place p) {
        if (p.step() == 1) {
            return mem.read(p.bit(), p.width());
        }
        BigInteger bits = BigInteger.ZERO;
        for (long i = 0; i < p.width() / w; i++) {
            bits = bits.shiftLeft(w).or(mem.read(p.bit() + i * p.step() * w, w));
        }
        return bits;
    }

    /** Gives a place bits, as they are. */
    private void writeBits(Place p, BigInteger bits) {
        if (p.step() == 1) {
            mem.write(p.bit(), p.width(), bits);
            return;
        }
        long n = p.width() / w;
        for (long i = 0; i < n; i++) {
            // the memory takes the low w bits
            mem.write(p.bit() + i * p.step() * w, w, bits.shiftRight((int) ((n - 1 - i) * w)));
        }
    }

    /** The first word of an actual table or block that a formal one is bound to by reference (3.3). */
    private long wordOf(Place p) {
        if (p.step() != 1) {
            throw new RuntimeError(null, "an entry of a parallel table does not occupy consecutive words; this"
                    + " implementation cannot bind a formal table to it by reference");
        }
        return p.bit() / w;
    }

    void store(Place p, Value v) {
        if (p.type() instanceof Type.Char) {
            storeChars(p.bit(), p.width(), ((Value.Chars) v).value());
            return;
        }
        writeBits(p, rep.encode(v, p.type(), (int) p.width(), p.rounding()));
    }

    /**
     * Reads the first {@code count} characters of a character field of {@code width} bits, one byte
     * at a time; the same bits as {@link Representation#decode} gives, without building the whole
     * field as one number. The characters are right-aligned in the field, as encode puts them.
     */
    private Value.Chars readChars(long bit, long width, int count) {
        int bb = m.bitsInByte;
        long at = bit + width - (width / bb) * bb;
        char[] cs = new char[count];
        for (int k = 0; k < count; k++) {
            cs[k] = (char) mem.readLong(at + (long) k * bb, bb);
        }
        return new Value.Chars(new String(cs));
    }

    /** Stores a character value in a character field, one byte at a time (as {@link Representation#encode}). */
    private void storeChars(long bit, long width, String s) {
        int bb = m.bitsInByte;
        int n = (int) (width / bb);
        long at = bit + width - (long) n * bb;
        if (at > bit) {
            mem.writeLong(bit, (int) (at - bit), 0);
        }
        long mask = (1L << bb) - 1;
        for (int k = 0; k < n; k++) {
            char ch = k < s.length() ? s.charAt(k) : ' ';
            mem.writeLong(at + (long) k * bb, bb, ch & mask);
        }
    }

    private static Symbol.Subroutine owner(Symbol sym) {
        Scope s = sym.scope();
        return s == null ? null : s.subroutine();
    }

    private Frame frameOf(Symbol sym, Frame f) {
        Symbol.Subroutine owner = owner(sym);
        Frame x = f == null ? null : f.of(owner);
        if (x == null) {
            throw new RuntimeError(null, "no active invocation of " + (owner == null ? "the program" : owner.name())
                    + " holds " + sym.name());
        }
        return x;
    }

    /** The first word of a data object; {@code pointer} is the block dereference, if any (6.1). */
    long dataWord(Symbol.Data d, Frame f, BFormula pointer) {
        if (d.block != null) {
            if (pointer != null) {
                return pointerWord(eval(pointer, f), pointer.span()) + storage.offsetInType(d.block)
                        + storage.componentOffset(d);
            }
            if (d.block.symbol == null) {
                throw new RuntimeError(null, d.name() + " belongs to a block type and needs a dereference");
            }
            return dataWord(d.block.symbol, f, null) + storage.componentOffset(d);
        }
        if (d.formal()) {
            Frame x = frameOf(d, f);
            Long r = x.references.get(d);
            if (r != null) {
                return r;
            }
            return x.base + x.layout.offsets().get(d);
        }
        if (d.alloc == Symbol.Alloc.AUTOMATIC) {
            Frame x = frameOf(d, f);
            Long off = x.layout.offsets().get(d);
            if (off == null) {
                throw new IllegalStateException("no frame slot for " + d.name());
            }
            return x.base + off;
        }
        return storage.staticWord(d);
    }

    private long pointerWord(Value v, Span span) {
        long a = v instanceof Value.Pointer p ? p.address() : 0;
        if (a == 0) {
            // @constraint 6.1/C18
            throw new RuntimeError("6.1/C18", "a NULL pointer cannot be dereferenced (6.1)").at(span);
        }
        if (!validPointer(a)) {
            // @constraint 6.1/C17
            throw new RuntimeError("6.1/C17", "the pointer value " + a + " is not the address of a word of storage"
                    + " (6.1)").at(span);
        }
        return a / m.locsInWord;
    }

    /**
     * Whether a non-null pointer value is in the implementation-defined set of valid values: the
     * address of a word of the address space (6.1, 6.3.2).
     */
    private boolean validPointer(long a) {
        return a > 0 && a % m.locsInWord == 0 && mem.addressable(a / m.locsInWord);
    }

    private long[] counts(Symbol.Table t, TableShape shape, Frame f) {
        if (t != null && t.formal() && shape.starDimensions()) {
            long[] c = frameOf(t, f).counts.get(t);
            if (c != null) {
                return c;
            }
        }
        return Storage.counts(shape);
    }

    private List<Value> indexes(List<BFormula> subscript, Frame f) {
        List<Value> out = new ArrayList<>(subscript.size());
        for (BFormula b : subscript) {
            out.add(eval(b, f));
        }
        return out;
    }

    /** The place of a variable (6.1). */
    Place place(BFormula x, Frame f) {
        return switch (x) {
            case BFormula.ItemRef r -> {
                Symbol.Item it = r.item();
                long word = dataWord(it, f, r.pointer());
                yield new Place(word * w, types.storageBits(it.type), it.type, it.rounding);
            }
            case BFormula.TableItemRef r -> tableItemPlace(r, f);
            case BFormula.TableRef r -> {
                Symbol.Table t = r.table();
                long word = dataWord(t, f, r.pointer());
                long[] c = counts(t, t.shape, f);
                if (r.subscript() == null) {
                    yield new Place(word * w, storage.tableBits(t.shape, c), r.type(), ' ');
                }
                long k = storage.entryNumber(t.shape, c, indexes(r.subscript(), f));
                yield storage.entryPlace(t.shape, word, k, Storage.entries(c), r.type());
            }
            case BFormula.BlockRef r -> {
                long word = dataWord(r.block(), f, r.pointer());
                yield new Place(word * w, storage.blockWords(r.block().shape.contents()) * w, r.type(), ' ');
            }
            case BFormula.Deref d -> {
                Symbol.TypeName tn = ((Type.Pointer) d.pointer().type()).target().type();
                long word = pointerWord(eval(d.pointer(), f), d.span());
                yield switch (tn.typeKind) {
                    case ITEM -> new Place(word * w, types.storageBits(tn.itemType), tn.itemType, tn.rounding);
                    case BLOCK -> new Place(word * w, storage.blockWords(tn.block.contents()) * w, d.type(), ' ');
                    case TABLE -> {
                        long[] c = Storage.counts(tn.table);
                        if (d.subscript() == null) {
                            yield new Place(word * w, storage.tableBits(tn.table, c), d.type(), ' ');
                        }
                        long k = storage.entryNumber(tn.table, c, indexes(d.subscript(), f));
                        yield storage.entryPlace(tn.table, word, k, Storage.entries(c), d.type());
                    }
                };
            }
            case BFormula.FunctionResult r -> {
                Frame fx = f == null ? null : f.of(r.function());
                if (fx == null || fx.layout.resultOffset() < 0) {
                    throw new RuntimeError(null, "no active invocation of " + r.function().name());
                }
                fx.resultAssigned = true;
                yield new Place((fx.base + fx.layout.resultOffset()) * w, types.storageBits(r.function().result),
                        r.function().result, r.function().resultRounding);
            }
            case BFormula.Intrinsic i when i.function() == BIT || i.function() == BYTE -> {
                Place p = place(i.arguments().get(0), f);
                long first = eval(i.arguments().get(1), f).asInteger().longValueExact();
                long count = eval(i.arguments().get(2), f).asInteger().longValueExact();
                long size = i.function() == BIT ? ((Type.Bit) i.type()).size() : ((Type.Char) i.type()).size();
                substringCheck(first, count, size, i.function() == BIT, true);
                if (i.function() == BIT) {
                    yield new Place(p.bit() + first, count, new Type.Bit((int) count), ' ');
                }
                yield new Place(p.bit() + first * m.bitsInByte, count * m.bitsInByte, new Type.Char((int) count), ' ');
            }
            case BFormula.Rep r -> {
                Place p = place(r.operand(), f);
                yield new Place(p.bit(), p.width(), new Type.Bit((int) p.width()), ' ');
            }
            default -> throw new RuntimeError(null, "this formula is not a variable");
        };
    }

    private Place tableItemPlace(BFormula.TableItemRef r, Frame f) {
        Symbol.TableItem item = r.item();
        TableShape shape;
        long base;
        Symbol.Table table = item.table;
        if (item.owner.isType) {
            Symbol.TypeName tn = ((Type.Pointer) r.pointer().type()).target().type();
            shape = tn.table;
            base = pointerWord(eval(r.pointer(), f), r.span());
            table = null;
        } else {
            shape = table.shape;
            base = dataWord(table, f, r.pointer());
        }
        long[] c = counts(table, shape, f);
        long k = r.subscript() == null ? 0 : storage.entryNumber(shape, c, indexes(r.subscript(), f));
        return storage.itemPlace(shape, base, k, Storage.entries(c), item);
    }

    private void substringCheck(long first, long count, long size, boolean bit, boolean variable) {
        String section = variable ? "6.1" : bit ? "6.3.3" : "6.3.4";
        if (count <= 0) {
            // @constraint 6.3.3/C2 6.3.4/C2 6.1/C11 6.1/C13
            String id = variable ? (bit ? "6.1/C11" : "6.1/C13") : (bit ? "6.3.3/C2" : "6.3.4/C2");
            throw new RuntimeError(id, "the length " + count + " of the substring must be greater than zero ("
                    + section + ")");
        }
        if (first < 0 || first >= size || first + count > size) {
            // @constraint 6.3.3/C1 6.3.4/C1 6.1/C10 6.1/C12
            String id = variable ? (bit ? "6.1/C10" : "6.1/C12") : (bit ? "6.3.3/C1" : "6.3.4/C1");
            throw new RuntimeError(id, "the substring (" + first + ", " + count + ") lies beyond the bounds of the "
                    + size + "-" + (bit ? "bit" : "byte") + " string (" + section + ")");
        }
    }

    // ================================================================== formulas (5, 6)

    /** The value of a formula. */
    Value eval(BFormula x, Frame f) {
        return switch (x) {
            case BFormula.Literal l -> l.value();
            case BFormula.ItemRef r -> read(place(r, f));
            case BFormula.TableItemRef r -> read(place(r, f));
            case BFormula.TableRef r -> read(place(r, f));
            case BFormula.BlockRef r -> read(place(r, f));
            case BFormula.Deref d -> read(place(d, f));
            case BFormula.FunctionResult r -> read(place(r, f));
            case BFormula.LetterRef l -> {
                Value v = null;
                for (Frame x2 = f; x2 != null && v == null; x2 = x2.link) {
                    v = x2.letters.get(l.letter());
                }
                if (v == null) {
                    throw new RuntimeError(null, "the control letter " + l.letter() + " has no value");
                }
                yield v;
            }
            case BFormula.Call c -> invoke(c.function(), c.inputs(), c.outputs(), f, c.span());
            case BFormula.Intrinsic i -> intrinsic(i, f);
            case BFormula.MachineParameter p -> p.value();
            case BFormula.Unary u -> unary(u, f);
            case BFormula.Binary b -> binary(b, f, false);
            case BFormula.Convert c -> convert(c, f);
            case BFormula.Implicit i -> implicit(eval(i.operand(), f), i.operand().type(), i.type());
            case BFormula.Rep r -> {
                Place p = place(r.operand(), f);
                yield new Value.Bits(mem.read(p.bit(), p.width()), (int) p.width());
            }
            case BFormula.NameArg n -> throw new RuntimeError(null, n.symbol().name() + " has no value");
            case BFormula.Invalid v -> throw new RuntimeError(null, "invalid formula");
        };
    }

    private static boolean truth(Value v) {
        return v instanceof Value.Bits b && b.bits().testBit(0);
    }

    private static Value.Bits bool(boolean b) {
        return new Value.Bits(b ? BigInteger.ONE : BigInteger.ZERO, 1);
    }

    private Value unary(BFormula.Unary u, Frame f) {
        Value v = eval(u.operand(), f);
        if (u.operator() == NOT) {
            Value.Bits b = (Value.Bits) v;
            return new Value.Bits(b.bits().not(), b.size());
        }
        boolean minus = u.operator() == MINUS;
        return switch (u.type()) {
            case Type.Int t -> {
                BigInteger r = minus ? v.asInteger().negate() : v.asInteger();
                ops.checkInteger(t, r);
                yield new Value.Int(r);
            }
            case Type.Fixed t -> {
                BigDecimal r = minus ? v.asNumber().negate() : v.asNumber();
                ops.checkFixed(t, r);
                yield new Value.Real(r);
            }
            default -> {
                BigDecimal r = minus ? v.asNumber().negate() : v.asNumber();
                if (u.type() instanceof Type.Float t) {
                    ops.checkNegated(t, r);
                }
                yield new Value.Real(r);
            }
        };
    }

    /**
     * A binary operation (5.1, 5.2); {@code operandOfConversion} tells that the result is the
     * operand of a fixed conversion and is not range-checked (5.1.3).
     */
    private Value binary(BFormula.Binary b, Frame f, boolean operandOfConversion) {
        TokenKind op = b.operator();
        // short-circuit evaluation of one-bit logical operands (5.2)
        if ((op == AND || op == OR) && b.left().type() instanceof Type.Bit lb && lb.size() == 1
                && b.right().type() instanceof Type.Bit rb && rb.size() == 1) {
            boolean l = truth(eval(b.left(), f));
            if (op == AND && !l) {
                return bool(false);
            }
            if (op == OR && l) {
                return bool(true);
            }
            return bool(truth(eval(b.right(), f)));
        }
        Value l = eval(b.left(), f);
        Value r = eval(b.right(), f);
        switch (op) {
            case EQ, NE, LT, GT, LE, GE -> {
                Integer c = ValueOps.compare(l, r);
                if (c == null) {
                    throw new RuntimeError(null, "the values " + l + " and " + r + " cannot be compared");
                }
                return bool(ValueOps.relation(op, c));
            }
            case AND, OR, XOR, EQV -> {
                return ValueOps.logical(op, (Value.Bits) l, (Value.Bits) r, ((Type.Bit) b.type()).size());
            }
            default -> {
            }
        }
        Type t = b.type();
        switch (t) {
            case Type.Int it -> {
                Value.Int v = ops.integer(op, l.asInteger(), r.asInteger());
                if (v == null) {
                    // @constraint 5.1.1/C1
                    throw new RuntimeError("5.1.1/C1", "the value of " + l + " ** " + r + " is outside the range of "
                            + it + " (5.1.1)");
                }
                ops.checkInteger(it, v.value());
                return v;
            }
            case Type.Float ft -> {
                Value.Real v = ops.floating(op, l.asNumber(), r.asNumber(), b.right().type() instanceof Type.Int, ft);
                if (v == null) {
                    throw new RuntimeError("5.1.2/C1", "the value of " + l + " ** " + r + " is outside the range of "
                            + ft + " (5.1.2)");
                }
                ops.checkFloat(ft, v.value());
                return v;
            }
            case Type.Fixed xt -> {
                Value.Real v = ops.fixed(op, l.asNumber(), r.asNumber(), xt);
                if (!operandOfConversion) {
                    ops.checkFixed(xt, v.value());
                }
                return v;
            }
            case Type.FixedQuotient q -> {
                return ops.fixedQuotient(l.asNumber(), r.asNumber());
            }
            default -> throw new RuntimeError(null, "operator " + op + " on type " + t);
        }
    }

    private Value convert(BFormula.Convert c, Frame f) {
        BFormula x = c.operand();
        Type from = x.type();
        if (from instanceof Type.RealLiteral || from instanceof Type.StatusConstant) {
            return c.value();
        }
        Value v = x instanceof BFormula.Binary b && c.target() instanceof Type.Fixed ? binary(b, f, true) : eval(x, f);
        if (from instanceof Type.FixedQuotient || (x instanceof BFormula.Binary && c.target() instanceof Type.Fixed
                && from instanceof Type.Fixed)) {
            Type.Fixed t = (Type.Fixed) c.target();
            BigDecimal r = Machine.roundFixed(v.asNumber(), ops.fixedFraction(t), c.rounding());
            if (!ValueOps.inFixedRange(t, r)) {
                throw new RuntimeError("7.0", "the converted value " + new Value.Real(r) + " is outside the range of "
                        + t + " (7.0)");
            }
            return new Value.Real(r);
        }
        return conversion(v, from, c.target(), c.rounding(), false);
    }

    private Value implicit(Value v, Type from, Type to) {
        if (types.equivalent(from, to)) {
            return v;
        }
        return conversion(v, from, to, ' ', true);
    }

    /** A conversion, including the cases that depend on the machine representation (7.0). */
    Value conversion(Value v, Type from, Type to, char rounding, boolean implicit) {
        Value r = ops.convert(v, from, to, rounding, implicit);
        if (r != null) {
            return r;
        }
        switch (to) {
            case Type.Bit t -> {
                if (v instanceof Value.Pointer p) {
                    return new Value.Bits(BigInteger.valueOf(p.address()), t.size());
                }
                if (v instanceof Value.Null) {
                    return new Value.Bits(BigInteger.ZERO, t.size());
                }
            }
            case Type.Pointer t -> {
                if (v instanceof Value.Bits b) {
                    long a = b.bits().longValue();
                    return a == 0 ? new Value.Null() : new Value.Pointer(a);
                }
                if (v instanceof Value.Int i) {
                    long a = i.value().longValue();
                    return a == 0 ? new Value.Null() : new Value.Pointer(a);
                }
            }
            case Type.Int t -> {
                if (v instanceof Value.Pointer p) {
                    return new Value.Int(BigInteger.valueOf(p.address()));
                }
                if (v instanceof Value.Null) {
                    return Value.Int.of(0);
                }
            }
            case Type.Table t -> {
                if (v instanceof Value.Bits) {
                    return v;
                }
            }
            case Type.Status t -> {
                if (v instanceof Value.Status s && s.constant() == null) {
                    return v;
                }
            }
            default -> {
            }
        }
        throw new RuntimeError("7.0", "the value " + v + " of type " + from + " cannot be converted to " + to + " (7.0)");
    }

    // ================================================================== intrinsic functions (6.3)

    private Value intrinsic(BFormula.Intrinsic i, Frame f) {
        List<BFormula> args = i.arguments();
        switch (i.function()) {
            case LOC -> {
                BFormula a = args.getFirst();
                if (a instanceof BFormula.NameArg n) {
                    return new Value.Pointer(storage.codeWord(n.symbol()) * m.locsInWord);
                }
                Place p = place(a, f);
                return new Value.Pointer(Math.floorDiv(p.bit(), w) * m.locsInWord);
            }
            case NEXT -> {
                Value v = eval(args.get(0), f);
                long n = eval(args.get(1), f).asInteger().longValueExact();
                if (v instanceof Value.Status st) {
                    StatusList list = ((Type.Status) i.type()).list();
                    int idx = st.constant() == null ? -1 : list.indexOf(st.constant());
                    long j = idx + n;
                    if (idx < 0 || j < 0 || j >= list.constants().size()) {
                        // @constraint 6.3.2/C3
                        throw new RuntimeError("6.3.2/C3", "NEXT(" + v + ", " + n + ") lies outside the status list"
                                + " (6.3.2)");
                    }
                    String c = list.constants().get((int) j);
                    return new Value.Status(c, list.rep(c));
                }
                long a = v instanceof Value.Pointer p ? p.address() : 0;
                long r = a + n * m.locsInWord;
                if (!validPointer(a) || (r != 0 && !validPointer(r))) {
                    // @constraint 6.3.2/C4
                    throw new RuntimeError("6.3.2/C4", "NEXT(" + a + ", " + n + ") does not give the address of a word of"
                            + " storage (6.3.2)");
                }
                return r == 0 ? new Value.Null() : new Value.Pointer(r);
            }
            case BIT, BYTE -> {
                if (i.function() == BYTE && (args.get(0) instanceof BFormula.ItemRef
                        || args.get(0) instanceof BFormula.TableItemRef || args.get(0) instanceof BFormula.Deref)
                        && args.get(0).type() instanceof Type.Char ct) {
                    // only the selected characters of a variable are read from storage
                    Place p = place(args.get(0), f);
                    long first = eval(args.get(1), f).asInteger().longValueExact();
                    long count = eval(args.get(2), f).asInteger().longValueExact();
                    substringCheck(first, count, ct.size(), false, false);
                    String sub = readChars(p.bit() + first * m.bitsInByte, count * m.bitsInByte, (int) count).value();
                    return new Value.Chars(sub + " ".repeat((int) (ct.size() - count)));
                }
                Value v = eval(args.get(0), f);
                long first = eval(args.get(1), f).asInteger().longValueExact();
                long count = eval(args.get(2), f).asInteger().longValueExact();
                boolean bit = i.function() == BIT;
                if (bit) {
                    Value.Bits b = (Value.Bits) v;
                    substringCheck(first, count, b.size(), true, false);
                    BigInteger sub = b.bits().shiftRight((int) (b.size() - first - count))
                            .and(BigInteger.ONE.shiftLeft((int) count).subtract(BigInteger.ONE));
                    return new Value.Bits(sub, b.size());
                }
                String s = ((Value.Chars) v).value();
                substringCheck(first, count, s.length(), false, false);
                return new Value.Chars(s.substring((int) first, (int) (first + count)) + " ".repeat(
                        (int) (s.length() - count)));
            }
            case SHIFTL, SHIFTR -> {
                Value.Bits b = (Value.Bits) eval(args.get(0), f);
                BigInteger n = eval(args.get(1), f).asInteger();
                if (n.signum() < 0 || n.compareTo(BigInteger.valueOf(m.maxBits)) > 0) {
                    // @constraint 6.3.5/C1
                    throw new RuntimeError("6.3.5/C1", "the shift count " + n + " must be non-negative and at most"
                            + " MAXBITS (6.3.5)");
                }
                int k = n.intValue();
                return new Value.Bits(i.function() == SHIFTL ? b.bits().shiftLeft(k) : b.bits().shiftRight(k), b.size());
            }
            case ABS -> {
                Value v = eval(args.getFirst(), f);
                if (v instanceof Value.Int n) {
                    BigInteger r = n.value().abs();
                    ops.checkInteger((Type.Int) i.type(), r);
                    return new Value.Int(r);
                }
                BigDecimal r = v.asNumber().abs();
                if (i.type() instanceof Type.Fixed t) {
                    ops.checkFixed(t, r);
                } else if (i.type() instanceof Type.Float t) {
                    ops.checkNegated(t, r);
                }
                return new Value.Real(r);
            }
            case SGN -> {
                return Value.Int.of(eval(args.getFirst(), f).asNumber().signum());
            }
            case BITSIZE, BYTESIZE, WORDSIZE -> {
                if (i.value() != null) {
                    return i.value();
                }
                long bits = sizeOf(args.getFirst(), f);
                long words = (bits + w - 1) / w;
                return Value.Int.of(switch (i.function()) {
                    case BITSIZE -> bits;
                    case BYTESIZE -> (bits + m.bitsInByte - 1) / m.bitsInByte;
                    default -> words;
                });
            }
            case LBOUND, UBOUND, NENT -> {
                if (i.value() != null) {
                    return i.value();
                }
                // a formal table with * dimensions: the numbers of entries of the actual table;
                // LBOUND is zero and UBOUND NN-1 (6.3.9), NENT their product (6.3.12)
                if (args.getFirst() instanceof BFormula.TableRef tr && tr.table() != null) {
                    long[] c = counts(tr.table(), tr.table().shape, f);
                    if (i.function() == TokenKind.NENT) {
                        long n = 1;
                        for (long x : c) {
                            n *= x;
                        }
                        return Value.Int.of(n);
                    }
                    int dim = eval(args.get(1), f).asNumber().intValueExact();
                    return Value.Int.of(i.function() == TokenKind.LBOUND ? 0 : c[dim] - 1);
                }
                throw new RuntimeError(null, i.function() + " of a table with * dimensions is not known here");
            }
            default -> {
                if (i.value() != null) {
                    return i.value();
                }
                throw new RuntimeError(null, "the intrinsic function " + i.function() + " has no value");
            }
        }
    }

    private long sizeOf(BFormula x, Frame f) {
        return switch (x) {
            case BFormula.TableRef t when t.subscript() == null -> storage.tableBits(t.table().shape,
                    counts(t.table(), t.table().shape, f));
            case BFormula.BlockRef b -> storage.blockWords(b.block().shape.contents()) * w;
            case BFormula.NameArg n -> types.bitSize(n.type());
            default -> types.bitSize(x.type());
        };
    }

    // ================================================================== statements (4)

    private void execute(Code code, Frame f) {
        Code.Instr[] ins = code.instructions;
        int pc = 0;
        while (pc < ins.length) {
            Code.Instr instr = ins[pc];
            try {
                switch (instr) {
                    case Code.Assign a -> {
                        assign(a.stmt, f);
                        pc++;
                    }
                    case Code.Call c -> {
                        BStmt.Call s = c.stmt;
                        if (s.abortLabel() != null) {
                            try {
                                invoke(s.procedure(), s.inputs(), s.outputs(), f, s.span());
                                pc++;
                            } catch (Signals.Abort abort) {
                                pc = code.label(s.abortLabel());
                            }
                        } else {
                            invoke(s.procedure(), s.inputs(), s.outputs(), f, s.span());
                            pc++;
                        }
                    }
                    case Code.Jump j -> {
                        if (j.target <= pc) {
                            tick();
                        }
                        pc = j.target;
                    }
                    case Code.Branch b -> pc = truth(eval(b.condition, f)) ? pc + 1 : b.target;
                    case Code.ForInit fi -> {
                        forInit(fi.loop, f);
                        pc++;
                    }
                    case Code.ForStep fs -> {
                        forStep(fs.loop, f);
                        pc++;
                    }
                    case Code.ForEnd fe -> {
                        f.letters.remove(fe.loop.letter());
                        pc++;
                    }
                    case Code.Case c -> pc = caseTarget(c, f);
                    case Code.Return r -> {
                        return;
                    }
                    case Code.Stop s -> {
                        Long value = null;
                        if (s.code != null) {
                            BigInteger v = eval(s.code, f).asInteger();
                            if (v.compareTo(BigInteger.valueOf(m.minStop)) < 0
                                    || v.compareTo(BigInteger.valueOf(m.maxStop)) > 0) {
                                // @constraint 4.9/C1
                                throw new RuntimeError("4.9/C1", "the value " + v + " of the STOP statement is outside"
                                        + " MINSTOP .. MAXSTOP (" + m.minStop + " .. " + m.maxStop + ") (4.9)");
                            }
                            value = v.longValue();
                        }
                        throw new Signals.Stop(value, false);
                    }
                    case Code.Abort a -> throw new Signals.Abort();
                    case Code.GotoFormal g -> {
                        Frame.LabelArg la = f.labels.get(g.label);
                        if (la == null) {
                            throw new RuntimeError(null, "the formal statement name " + g.label.name() + " has no actual"
                                    + " parameter");
                        }
                        if (la.frame() == f) {
                            pc = code.label(la.label());
                        } else {
                            throw new Signals.Goto(la.label(), la.frame());
                        }
                    }
                }
            } catch (Signals.Goto g) {
                if (g.frame != f) {
                    throw g;
                }
                pc = code.label(g.label);
            } catch (ValueOps.Violation v) {
                throw new RuntimeError(v.constraint, v.getMessage()).at(instr.span);
            } catch (RuntimeError e) {
                throw e.at(instr.span);
            } catch (org.j73.rt.J73Error e) {
                throw new RuntimeError(e.constraint, e.getMessage()).at(instr.span);
            } catch (ArithmeticException e) {
                throw new RuntimeError(null, "arithmetic error: " + e.getMessage()).at(instr.span);
            }
        }
    }

    private void assign(BStmt.Assign a, Frame f) {
        BFormula src = a.source();
        BFormula base = src instanceof BFormula.Implicit imp ? imp.operand() : src;
        Value v = eval(base, f);
        for (BFormula t : a.targets()) {
            Place p = place(t, f);
            Value x = implicit(v, base.type(), t.type());
            store(p, x);
        }
    }

    private Type controlType(BStmt.For loop) {
        return loop.letter() != null ? loop.letter().type : loop.variable().type();
    }

    private void setControl(BStmt.For loop, Frame f, Value v) {
        if (loop.letter() != null) {
            f.letters.put(loop.letter(), v);
        } else {
            store(place(loop.variable(), f), v);
        }
    }

    private Value control(BStmt.For loop, Frame f) {
        if (loop.letter() != null) {
            return f.letters.get(loop.letter());
        }
        return read(place(loop.variable(), f));
    }

    private void forInit(BStmt.For loop, Frame f) {
        BFormula init = loop.initial();
        BFormula base = init instanceof BFormula.Implicit imp ? imp.operand() : init;
        Value v = eval(base, f);
        setControl(loop, f, implicit(v, base.type(), controlType(loop)));
    }

    private void forStep(BStmt.For loop, Frame f) {
        Type ct = controlType(loop);
        if (loop.by() != null) {
            Value cur = control(loop, f);
            Value by = eval(loop.by(), f);
            Type bt = loop.by().type();
            Value sum;
            Type st;
            switch (ct) {
                case Type.Int c -> {
                    st = types.integerResult(c, bt instanceof Type.Int bi ? bi : c);
                    sum = new Value.Int(cur.asInteger().add(by.asInteger()));
                }
                case Type.Float c -> {
                    st = new Type.Float(Math.max(c.precision(), ((Type.Float) bt).precision()));
                    sum = ops.floating(PLUS, cur.asNumber(), by.asNumber(), false, (Type.Float) st);
                }
                default -> {
                    st = ct;
                    sum = new Value.Real(cur.asNumber().add(by.asNumber()));
                }
            }
            setControl(loop, f, conversion(sum, st, ct, ' ', true));
        } else if (loop.then() != null) {
            BFormula base = loop.then() instanceof BFormula.Implicit imp ? imp.operand() : loop.then();
            Value v = eval(base, f);
            setControl(loop, f, implicit(v, base.type(), ct));
        }
    }

    private int caseTarget(Code.Case c, Frame f) {
        Value v = eval(c.stmt.selector(), f);
        List<BStmt.Alternative> alts = c.stmt.alternatives();
        for (int i = 0; i < alts.size(); i++) {
            for (BStmt.CaseRange r : alts.get(i).ranges()) {
                Integer lo = ValueOps.compare(v, r.lower());
                Integer hi = ValueOps.compare(v, r.upper());
                if (lo != null && hi != null && lo >= 0 && hi <= 0) {
                    return c.targets[i];
                }
            }
        }
        if (c.defaultTarget >= 0) {
            return c.defaultTarget;
        }
        // @constraint 4.4/C2
        throw new RuntimeError("4.4/C2", "the case selector has the value " + v + ", which no case index represents,"
                + " and there is no default option (4.4)");
    }

    // ================================================================== subroutine invocation (3, 4.5)

    /** An actual parameter evaluated before the invocation. */
    /**
     * An actual parameter as bound on entry: its value, or the first word it is referenced by, the
     * entry counts of a table, and its place; {@code raw} says that the value is the representation
     * of an actual of an equivalent type, to be copied bit for bit.
     */
    private record Actual(Value value, Long word, long[] counts, Place place, boolean raw) {
        Actual(Value value, Long word, long[] counts, Place place) {
            this(value, word, counts, place, false);
        }
    }

    Value invoke(Symbol.Subroutine sub, List<BFormula> ins, List<BFormula> outs, Frame caller, Span span) {
        tick();
        Symbol.Subroutine target = sub;
        Frame env = caller;
        if (sub.role == Symbol.Role.INPUT) {
            Frame.SubroutineArg arg = frameOf(sub, caller).subroutines.get(sub);
            if (arg == null) {
                throw new RuntimeError(null, "the formal subroutine " + sub.name() + " has no actual parameter");
            }
            target = arg.subroutine();
            env = arg.environment();
        }
        if (target.machineSpecific) {
            List<Value> args = new ArrayList<>();
            for (BFormula b : ins) {
                args.add(eval(b, caller));
            }
            return MathLib.call(this, target.name(), args, sub.function ? callType(ins) : null);
        }
        BRoutine routine = program.routine(target);
        if (routine == null) {
            return callLibrary(target, ins, outs, caller);
        }
        Symbol.Subroutine def = routine.subroutine();
        int depth = active.getOrDefault(def, 0);
        if (depth > 0 && !def.recursive()) {
            // in a single task a re-entrant invocation is a recursive one
            // @constraint 3.1/C3 3.1/C4 3.2/C5 3.2/C6
            throw new RuntimeError(def.function ? "3.2/C5" : "3.1/C3", def.name() + " is invoked recursively, but it"
                    + " is not declared REC (" + (def.function ? "3.2" : "3.1") + ")");
        }
        // evaluate the actual parameters in the caller's environment
        Actual[] inputs = new Actual[ins.size()];
        for (int i = 0; i < ins.size(); i++) {
            inputs[i] = actualInput(def, def.inputs.get(i).symbol, ins.get(i), caller);
        }
        Actual[] outputs = new Actual[outs.size()];
        for (int i = 0; i < outs.size(); i++) {
            outputs[i] = actualOutput(def, def.outputs.get(i).symbol, outs.get(i), caller);
        }
        Symbol.Subroutine enclosing = owner(def);
        Frame link = enclosing == null ? null : (env == null ? null : env.of(enclosing));
        Storage.RoutineLayout layout = storage.layout(def, def.body);
        long mark = mem.stackMark();
        Frame f = new Frame(def, link, layout, mem.push(layout.words()));
        active.put(def, depth + 1);
        try {
            for (int i = 0; i < inputs.length; i++) {
                bind(f, def.inputs.get(i).symbol, inputs[i], ins.get(i), caller);
            }
            for (int i = 0; i < outputs.length; i++) {
                bind(f, def.outputs.get(i).symbol, outputs[i], outs.get(i), caller);
            }
            try {
                execute(code(routine), f);
            } catch (StackOverflowError e) {
                throw new RuntimeError(null, "the invocations of " + def.name() + " nest too deeply");
            }
            // normal exit: value-result and result parameters are assigned (3.3)
            for (int i = 0; i < outputs.length; i++) {
                Symbol formal = def.outputs.get(i).symbol;
                if (formal instanceof Symbol.Item it && f.references.get(formal) == null) {
                    Place fp = new Place((f.base + layout.offsets().get(formal)) * w, types.storageBits(it.type),
                            it.type, it.rounding);
                    Place ap = outputs[i].place();
                    if (types.equivalent(it.type, ap.type()) && ap.width() == fp.width()) {
                        // an equivalent type: the formal's representation, even of an undefined value (2.1)
                        mem.copy(fp.bit(), ap.bit(), fp.width());
                    } else {
                        store(ap, implicit(read(fp), it.type, ap.type()));
                    }
                } else if (formal instanceof Symbol.Data d && !(formal instanceof Symbol.Item)
                        && f.references.get(formal) == null && outputs[i].place() != null) {
                    Place ap = outputs[i].place();
                    writeBits(ap, mem.read((f.base + layout.offsets().get(formal)) * w, ap.width()));
                } else if (f.copies.contains(formal) && outputs[i].place() != null) {
                    Place ap = outputs[i].place();
                    writeBits(ap, mem.read(f.references.get(formal) * w, ap.width()));
                }
            }
            if (def.function) {
                if (!f.resultAssigned) {
                    // @constraint 3.2/C7
                    throw new RuntimeError("3.2/C7", "the function " + def.name() + " returns without a value assigned"
                            + " to its name (3.2)");
                }
                return read(new Place((f.base + layout.resultOffset()) * w, types.storageBits(def.result), def.result,
                        def.resultRounding));
            }
            return null;
        } finally {
            mem.pop(mark);
            active.put(def, depth);
        }
    }

    private static Type callType(List<BFormula> ins) {
        return ins.isEmpty() ? null : ins.getFirst().type();
    }

    private static boolean isVariable(BFormula b) {
        return b instanceof BFormula.ItemRef || b instanceof BFormula.TableItemRef || b instanceof BFormula.TableRef
                || b instanceof BFormula.Deref || b instanceof BFormula.BlockRef;
    }

    private Actual actualInput(Symbol.Subroutine def, Symbol formal, BFormula a, Frame caller) {
        switch (formal) {
            case Symbol.Item it -> {
                if (!Storage.valueBound(def, it) && isVariable(a) && types.equivalent(a.type(), it.type)) {
                    Place p = place(a, caller);
                    if (p.bit() % w == 0 && p.width() == types.storageBits(it.type)) {
                        return new Actual(null, p.bit() / w, null, p);
                    }
                }
                return new Actual(eval(a, caller), null, null, null);
            }
            case Symbol.Table t -> {
                Place p = place(a, caller);
                long[] c = actualCounts(a, caller);
                if (Storage.valueBound(def, t)) {
                    return new Actual(new Value.Bits(readBits(p), (int) p.width()), null, c, p);
                }
                return new Actual(null, wordOf(p), c, p);
            }
            case Symbol.Block b -> {
                Place p = place(a, caller);
                if (Storage.valueBound(def, b)) {
                    return new Actual(new Value.Bits(mem.read(p.bit(), p.width()), (int) p.width()), null, null, p);
                }
                return new Actual(null, p.bit() / w, null, p);
            }
            default -> {
                return new Actual(null, null, null, null);
            }
        }
    }

    private Actual actualOutput(Symbol.Subroutine def, Symbol formal, BFormula a, Frame caller) {
        Place p = place(a, caller);
        if (formal instanceof Symbol.Table t) {
            if (Storage.valueBound(def, t)) {
                return new Actual(valueOnEntry(def, t, p), null, actualCounts(a, caller), p);
            }
            return new Actual(null, wordOf(p), actualCounts(a, caller), p);
        }
        if (formal instanceof Symbol.Block b) {
            if (Storage.valueBound(def, b)) {
                return new Actual(valueOnEntry(def, b, p), null, null, p);
            }
            return new Actual(null, p.bit() / w, null, p);
        }
        if (formal instanceof Symbol.Item it) {
            if (!Storage.valueBound(def, it) && types.equivalent(a.type(), it.type) && p.bit() % w == 0
                    && p.width() == types.storageBits(it.type)) {
                return new Actual(null, p.bit() / w, null, p);
            }
            boolean result = "BYRES".equals(Storage.binding(def, it));
            if (!result && types.equivalent(a.type(), it.type) && p.width() == types.storageBits(it.type)) {
                // value-result binding copies the actual parameter as it is, even an undefined
                // value (2.1) that would be no value of the type (3.3)
                return new Actual(new Value.Bits(mem.read(p.bit(), p.width()), (int) p.width()), null, null, p, true);
            }
            Value v = result ? null : implicit(read(p), a.type(), it.type);
            return new Actual(v, null, null, p);
        }
        return new Actual(null, null, null, p);
    }

    /**
     * The value that a value-bound output table or block receives on entry: value-result binding
     * assigns it the actual parameter, result binding (BYRES) leaves it undefined (3.3).
     */
    private Value valueOnEntry(Symbol.Subroutine def, Symbol.Data formal, Place p) {
        if ("BYRES".equals(Storage.binding(def, formal))) {
            return null;
        }
        return new Value.Bits(readBits(p), (int) p.width());
    }

    private long[] actualCounts(BFormula a, Frame caller) {
        return switch (a) {
            case BFormula.TableRef t when t.subscript() == null -> counts(t.table(), t.table().shape, caller);
            case BFormula.Deref d when d.subscript() == null && d.type() instanceof Type.Table tt ->
                    Storage.counts(tt.shape());
            default -> new long[0];
        };
    }

    private void bind(Frame f, Symbol formal, Actual a, BFormula actual, Frame caller) {
        switch (formal) {
            case Symbol.Item it -> {
                if (a.word() != null) {
                    f.references.put(it, a.word());
                } else if (a.value() != null) {
                    Place p = new Place((f.base + f.layout.offsets().get(it)) * w, types.storageBits(it.type), it.type,
                            it.rounding);
                    if (a.raw()) {
                        mem.write(p.bit(), p.width(), ((Value.Bits) a.value()).bits());
                    } else {
                        store(p, a.place() == null ? implicit(a.value(), actual.type(), it.type) : a.value());
                    }
                }
            }
            case Symbol.Table t -> {
                if (a.counts() != null && t.shape.starDimensions()) {
                    f.counts.put(t, a.counts());
                }
                if (a.word() != null) {
                    f.references.put(t, a.word());
                } else {
                    Long off = f.layout.offsets().get(t);
                    if ((off == null || t.shape.starDimensions()) && Storage.valueBound(f.subroutine, t)) {
                        // a table of a size known only from the actual parameter, bound by value,
                        // value-result or result: a separate object of that size (3.3)
                        long width = a.place().width();
                        long base = mem.push((width + w - 1) / w);
                        if (a.value() != null) {
                            mem.write(base * w, ((Value.Bits) a.value()).size(), ((Value.Bits) a.value()).bits());
                        }
                        f.references.put(t, base);
                        f.copies.add(t);
                    } else if (off == null || t.shape.starDimensions()) {
                        f.references.put(t, a.place().bit() / w);
                    } else if (a.value() != null) {
                        mem.write((f.base + off) * w, ((Value.Bits) a.value()).size(), ((Value.Bits) a.value()).bits());
                    }
                }
            }
            case Symbol.Block b -> {
                if (a.word() != null) {
                    f.references.put(b, a.word());
                } else if (a.value() != null) {
                    mem.write((f.base + f.layout.offsets().get(b)) * w, ((Value.Bits) a.value()).size(),
                            ((Value.Bits) a.value()).bits());
                }
            }
            case Symbol.Label l -> {
                Symbol.Label actualLabel = (Symbol.Label) ((BFormula.NameArg) actual).symbol();
                Frame.LabelArg arg = actualLabel.role == Symbol.Role.INPUT
                        ? frameOf(actualLabel, caller).labels.get(actualLabel)
                        : new Frame.LabelArg(actualLabel, caller);
                f.labels.put(l, arg);
            }
            case Symbol.Subroutine s -> {
                Symbol.Subroutine actualSub = (Symbol.Subroutine) ((BFormula.NameArg) actual).symbol();
                Frame.SubroutineArg arg = actualSub.role == Symbol.Role.INPUT
                        ? frameOf(actualSub, caller).subroutines.get(actualSub)
                        : new Frame.SubroutineArg(actualSub, caller);
                f.subroutines.put(s, arg);
            }
            default -> {
            }
        }
    }

    /** A call of a procedure of the supplied compools J73IO and J73BUS (docs/runtime-io.md, docs/runtime-bus.md). */
    private Value callLibrary(Symbol.Subroutine sub, List<BFormula> ins, List<BFormula> outs, Frame caller) {
        Library.Routine r = library.routines.get(sub.name());
        Library.StatusRoutine sr = library.statusRoutines.get(sub.name());
        if ((r == null && sr == null) || sub.definition != null) {
            throw new RuntimeError(null, "the program contains no definition of the " + sub.kind() + " " + sub.name()
                    + " (2.5)");
        }
        List<Value> values = new ArrayList<>();
        for (BFormula b : ins) {
            values.add(eval(b, caller));
        }
        if (sr != null) {
            return Library.status(sr.call(values), sub.result);
        }
        Place[] places = new Place[outs.size()];
        for (int i = 0; i < outs.size(); i++) {
            places[i] = place(outs.get(i), caller);
        }
        Value[] results = new Value[outs.size()];
        Value v = r.call(values, results);
        for (int i = 0; i < outs.size(); i++) {
            Symbol formal = sub.outputs.get(i).symbol;
            Type ft = formal instanceof Symbol.Item it ? it.type : places[i].type();
            if (results[i] != null) {
                store(places[i], implicit(results[i], ft, places[i].type()));
            }
        }
        return v;
    }

    /** The rounding of a floating value to an implemented precision (machine-specific functions). */
    Value.Real floating(double d, Type.Float t, String function) {
        if (Double.isNaN(d) || Double.isInfinite(d)) {
            throw new RuntimeError(null, "the result of " + function + " is not a floating value");
        }
        BigDecimal r = Machine.roundFloat(new BigDecimal(d), ops.floatDigits(t), 'N');
        ops.checkFloat(t, r);
        return new Value.Real(r);
    }

    static BigInteger floor(BigDecimal v, boolean ceiling) {
        return v.setScale(0, ceiling ? RoundingMode.CEILING : RoundingMode.FLOOR).toBigIntegerExact();
    }
}
