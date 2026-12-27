package org.j73.sema;

import static org.j73.lex.TokenKind.*;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.j73.ast.Formula;
import org.j73.ast.TypeDesc;
import org.j73.lex.TokenKind;
import org.j73.sema.bound.BFormula;
import org.j73.source.Span;

/**
 * Resolves the names of formulas and determines their types and compile-time values (1589C 5,
 * 6, 7, 8.3). Formulas whose type depends on the context (real literals, ambiguous status
 * constants) keep a provisional type until {@link #coerce} or {@link #settle} gives them one.
 */
final class Formulas {

    /** Where a formula is converted to a required type, with the constraint that applies. */
    enum Site {
        ASSIGNMENT("4.1"), PRESET("2.1.6"), PARAMETER("3.3"), LOOP("4.2"), CASE("4.4"), INDEX("6.1"),
        BOUND("2.1.2.1"), RELATION("5.2.1"), CONVERSION("7.0"), CONSTANT_INDEX("6.2");

        final String section;

        Site(String section) {
            this.section = section;
        }
    }

    private final Analyzer a;
    private final Machine m;
    private final Types types;
    private final ValueOps ops;

    Formulas(Analyzer analyzer) {
        this.a = analyzer;
        this.m = analyzer.machine;
        this.types = analyzer.types;
        this.ops = new ValueOps(m, types);
    }

    // ================================================================== errors

    private BFormula invalid(Span span, String message) {
        a.error(span, message);
        return new BFormula.Invalid(span);
    }

    // ================================================================== entry points

    /** Binds a formula; real literals and ambiguous status constants keep provisional types. */
    BFormula bind(Formula f, Scope s) {
        return switch (f) {
            case Formula.IntegerLiteral l -> integerLiteral(l);
            case Formula.RealLiteral l -> new BFormula.Literal(new Value.Real(m.realLiteral(l.text())),
                    Type.REAL_LITERAL, l.span());
            case Formula.BitLiteral l -> bitLiteral(l);
            case Formula.BooleanLiteral l -> new BFormula.Literal(
                    new Value.Bits(l.value() ? BigInteger.ONE : BigInteger.ZERO, 1), Type.BOOLEAN, l.span());
            case Formula.CharacterLiteral l -> new BFormula.Literal(new Value.Chars(l.value()),
                    new Type.Char(l.value().length()), l.span());
            case Formula.NullLiteral l -> new BFormula.Literal(new Value.Null(), Type.NULL, l.span());
            case Formula.StatusConstant c -> statusConstant(c, s);
            case Formula.Ref r -> ref(r, s, false);
            case Formula.Letter l -> letter(l);
            case Formula.Dereference d -> dereference(d, s);
            case Formula.Parenthesized p -> parenthesized(p, s);
            case Formula.Unary u -> unary(u, s);
            case Formula.Binary b -> binary(b, s);
            case Formula.Conversion c -> conversion(c, s);
            case Formula.Intrinsic i -> intrinsic(i, s);
        };
    }

    /** Binds a formula and gives it a definite type where no context determines one (8.3.1, 7.0). */
    BFormula bindSettled(Formula f, Scope s) {
        return settle(bind(f, s), s);
    }

    /**
     * Gives a formula with a provisional type its context-free type: a real literal is floating
     * with default precision (8.3.1); a status constant takes the one status type it belongs to.
     */
    BFormula settle(BFormula b, Scope s) {
        return switch (b.type()) {
            case Type.RealLiteral r -> {
                Type.Float t = new Type.Float(m.floatPrecision);
                yield literalTo(b, t, ' ', Site.CONVERSION);
            }
            case Type.StatusConstant c -> {
                List<Type.Status> candidates = s.statusTypesWith(c.constant());
                if (candidates.size() == 1) {
                    yield coerce(b, candidates.getFirst(), ' ', Site.CONVERSION, s);
                }
                if (candidates.isEmpty()) {
                    yield invalid(b.span(), "V(" + c.constant() + ") is not a status constant of any status type"
                            + " (2.1.1.6)");
                }
                yield invalid(b.span(), "V(" + c.constant() + ") belongs to more than one status type; a status"
                        + " conversion must give its type (7.0)");
            }
            case Type.FixedQuotient q -> invalid(b.span(), "a quotient with a fixed divisor must be explicitly converted"
                    + " to a fixed type (5.1.3)");
            default -> b;
        };
    }

    /** Whether a formula is a status constant whose type is not yet determined. */
    static boolean ambiguousStatus(BFormula b) {
        return b.type() instanceof Type.StatusConstant;
    }

    /**
     * Converts a formula implicitly to the type a context requires (7.0, 8.3.1).
     *
     * @param rounding the round-or-truncate attribute of the target
     */
    BFormula coerce(BFormula b, Type target, char rounding, Site site, Scope s) {
        Type from = b.type();
        if (from.isError() || target.isError()) {
            return b;
        }
        if (from instanceof Type.RealLiteral) {
            return literalTo(b, target, rounding, site);
        }
        if (from instanceof Type.StatusConstant c) {
            if (target instanceof Type.Status t && t.list().contains(c.constant())) {
                return new BFormula.Literal(new Value.Status(c.constant(), t.list().rep(c.constant())), t, b.span());
            }
            return invalid(b.span(), "V(" + c.constant() + ") is not a status constant of " + target + " ("
                    + site.section + ", 7.0)");
        }
        if (from instanceof Type.FixedQuotient) {
            return settle(b, s);
        }
        if (types.equivalent(from, target)) {
            return b;
        }
        if (!types.implicitlyConvertible(from, target, false)) {
            return invalid(b.span(), notConvertible(from, target, site));
        }
        Value v = b.value() == null ? null : convertValue(b.value(), from, target, rounding, b.span(), true);
        if (b.value() != null && v == null) {
            return new BFormula.Invalid(b.span());
        }
        return new BFormula.Implicit(b, target, v, b.span());
    }

    private static String notConvertible(Type from, Type to, Site site) {
        String why = switch (to) {
            case Type.Float t when from instanceof Type.Float f -> "; floating types are implicitly converted only to"
                    + " the same or greater precision";
            case Type.Fixed t when from instanceof Type.Fixed f -> "; the scale and fraction of the target must be at"
                    + " least as large";
            case Type.Pointer t when from instanceof Type.Pointer f -> "; an untyped pointer must be explicitly"
                    + " converted to a typed pointer";
            default -> from.className().equals(to.className()) ? "" : "; " + from.className() + " values are not"
                    + " implicitly converted to " + to.className();
        };
        return "a value of type " + from + " is not implicitly convertible to " + to + why + " (" + site.section
                + ", 7.0)";
    }

    /** Converts a real literal to a fixed or floating type (8.3.1). */
    private BFormula literalTo(BFormula b, Type target, char rounding, Site site) {
        BigDecimal v = b.value().asNumber();
        switch (target) {
            case Type.Float t -> {
                // @constraint 8.3.1/C3
                int impl = Math.max(m.implFloat(t.precision()), t.precision());
                BigDecimal r = Machine.roundFloat(v, impl, rounding == ' ' ? 'N' : rounding);
                if (r.abs().compareTo(m.maxFloat(t.precision())) > 0) {
                    return invalid(b.span(), "the floating literal exceeds MAXFLOAT(" + t.precision() + ") (8.3.1)");
                }
                return new BFormula.Literal(new Value.Real(r), t, b.span());
            }
            case Type.Fixed t -> {
                // @constraint 8.3.1/C4
                int frac = fixedFraction(t);
                BigDecimal r = Machine.roundFixed(v, frac, rounding);
                if (r.compareTo(Machine.maxFixed(t.scale(), t.fraction())) > 0
                        || r.compareTo(Machine.minFixed(t.scale(), t.fraction())) < 0) {
                    return invalid(b.span(), "the fixed literal " + b.span().text().strip() + " exceeds MAXFIXED("
                            + t.scale() + "," + t.fraction() + ") (8.3.1)");
                }
                return new BFormula.Literal(new Value.Real(r), t, b.span());
            }
            case Type.Error e -> {
                return b;
            }
            default -> {
                // @constraint 8.3.1/C1
                return invalid(b.span(), "a real literal is implicitly converted only to a fixed or floating type, not"
                        + " to " + target + " (8.3.1)");
            }
        }
    }

    /** The number of fraction bits of the implemented precision of a fixed type (2.1.1.3). */
    int fixedFraction(Type.Fixed t) {
        return ops.fixedFraction(t);
    }

    // ================================================================== compile-time formulas

    /**
     * Binds a formula that must be known at compile time (5.0) and be an integer; reports an error
     * and returns null otherwise.
     */
    BigInteger compileTimeInteger(Formula f, Scope s, String what) {
        BFormula b = bindSettled(f, s);
        if (b.type().isError()) {
            return null;
        }
        if (!(b.type() instanceof Type.Int)) {
            // @constraint 5.1.1/C3
            a.error(f.span(), what + " is a compile-time-integer-formula; this formula has type " + b.type() + " (5.1.1)");
            return null;
        }
        if (b.value() == null) {
            a.error(f.span(), what + " must be known at compile time (5.1.1, 5.0)");
            return null;
        }
        return b.value().asInteger();
    }

    /** A compile-time integer that fits an int, or null. */
    Integer compileTimeInt(Formula f, Scope s, String what) {
        BigInteger v = compileTimeInteger(f, s, what);
        if (v == null) {
            return null;
        }
        if (v.bitLength() > 31) {
            a.error(f.span(), what + " is out of range: " + v);
            return null;
        }
        return v.intValue();
    }

    /**
     * Requires that a bound formula be known at compile time (5.0), citing the constraint of its
     * type class.
     */
    boolean requireCompileTime(BFormula b, String what) {
        if (b.type().isError()) {
            return false;
        }
        if (b.value() != null) {
            return true;
        }
        // @constraint 5.1.1/C3 5.1.2/C3 5.1.3/C4 5.2/C4 5.3/C4 5.4/C4 5.5/C4 3.4/C4 6.2/C4
        String section = switch (b.type()) {
            case Type.Int i -> "5.1.1";
            case Type.Float f -> "5.1.2";
            case Type.Fixed f -> "5.1.3";
            case Type.Bit x -> "5.2";
            case Type.Char c -> "5.3";
            case Type.Status x -> "5.4";
            case Type.Pointer p -> "5.5";
            default -> "5.0";
        };
        a.error(b.span(), what + " must be known at compile time (" + section + ", 5.0)");
        return false;
    }

    // ================================================================== literals

    private BFormula integerLiteral(Formula.IntegerLiteral l) {
        BigInteger v = new BigInteger(l.digits());
        int size = Machine.minSize(v);
        if (m.implInt(size) < 0) {
            // @constraint 8.3.1/C2
            return invalid(l.span(), "the integer literal " + v + " exceeds the largest integer size MAXINTSIZE = "
                    + m.maxIntSize + " (8.3.1)");
        }
        return new BFormula.Literal(new Value.Int(v), m.literalType(v), l.span());
    }

    private BFormula bitLiteral(Formula.BitLiteral l) {
        BigInteger bits = BigInteger.ZERO;
        for (char c : l.beads().toUpperCase(Locale.ROOT).toCharArray()) {
            int d = Character.isDigit(c) ? c - '0' : c - 'A' + 10;
            bits = bits.shiftLeft(l.beadSize()).or(BigInteger.valueOf(d));
        }
        int size = l.beadSize() * l.beads().length();
        return new BFormula.Literal(new Value.Bits(bits, size), new Type.Bit(size), l.span());
    }

    private BFormula statusConstant(Formula.StatusConstant c, Scope s) {
        return new BFormula.Literal(new Value.Status(c.status(), 0), new Type.StatusConstant(c.status()), c.span());
    }

    private BFormula letter(Formula.Letter l) {
        ControlLetter cl = a.controlLetter(l.letter());
        if (cl == null) {
            // @constraint 6.2/C5
            return invalid(l.span(), "the letter " + l.letter() + " is not the control letter of an enclosing loop"
                    + " statement (6.2, 4.2)");
        }
        return new BFormula.LetterRef(cl, cl.type, l.span());
    }

    private BFormula parenthesized(Formula.Parenthesized p, Scope s) {
        BFormula inner = bind(p.inner(), s);
        return inner;
    }

    // ================================================================== names (6.1, 6.2, 6.3)

    /**
     * A name with optional parenthesized list and dereference.
     *
     * @param target whether it is the target of an assignment or an actual output parameter
     */
    BFormula ref(Formula.Ref r, Scope s, boolean target) {
        Symbol sym = s.lookup(r.name().key());
        if (sym == null) {
            if (MachineParameters.isParameter(r.name().key())) {
                return machineParameter(r, s);
            }
            // @constraint 2.0/C1
            return invalid(r.name().span(), r.name().text() + " is not declared (2.0)");
        }
        a.noteUse(sym, r.name());
        return switch (sym) {
            case Symbol.Item item -> itemRef(r, item, s);
            case Symbol.Table table -> tableRef(r, table, s);
            case Symbol.TableItem item -> tableItemRef(r, item, s);
            case Symbol.Block block -> {
                if (r.inputs() != null) {
                    yield invalid(r.span(), block.name() + " is a block; it cannot be subscripted (6.1)");
                }
                BFormula ptr = blockPointer(r, block.block, block.name(), s, "6.1");
                yield new BFormula.BlockRef(block, ptr, new Type.Block(block.shape), r.span());
            }
            case Symbol.Subroutine sub -> subroutineRef(r, sub, s, target);
            case Symbol.TypeName t -> typeNameConversion(r, t, s);
            case Symbol.Label l -> invalid(r.span(), l.name() + " is a statement name; it is not a formula (4.0)");
            case Symbol.Define d -> invalid(r.span(), d.name() + " is a define-name (2.4)");
            case Symbol.ModuleName mn -> invalid(r.span(), mn.name() + " is the name of a module or compool (1.3.2)");
        };
    }

    private BFormula itemRef(Formula.Ref r, Symbol.Item item, Scope s) {
        if (r.inputs() != null) {
            return invalid(r.span(), item.name() + " is an item; it has no subscript and is not a function (6.1)");
        }
        BFormula ptr = blockPointer(r, item.block, item.name(), s, "6.1");
        if (ptr instanceof BFormula.Invalid) {
            return ptr;
        }
        Value v = item.constant && !(item.type instanceof Type.Pointer) ? item.value : null;
        return new BFormula.ItemRef(item, ptr, item.type, v, r.span());
    }

    /**
     * The block dereference of a component of a block: required if the block is declared in a
     * block type (6.1), not allowed otherwise.
     */
    private BFormula blockPointer(Formula.Ref r, BlockShape block, String name, Scope s, String section) {
        boolean inType = block != null && block.inType();
        if (r.dereference() == null) {
            if (inType) {
                // @constraint 6.1/C6 6.1/C8 6.1/C9 2.1.4/C5
                return invalid(r.span(), name + " is declared in the block type " + block.outerType().name()
                        + "; it is reached only with a block dereference '@ pointer' (6.1, 2.1.4)");
            }
            return null;
        }
        if (!inType) {
            return invalid(r.dereference().span(), name + " is not a component of a block type or table type; it"
                    + " takes no dereference (6.1)");
        }
        BFormula p = pointerOperand(r.dereference(), s);
        if (p instanceof BFormula.Invalid) {
            return p;
        }
        Symbol.TypeName t = ((Type.Pointer) p.type()).target().type();
        if (t == null || t.block == null || t.block.contents() != block.outerType().contents()) {
            return invalid(r.dereference().span(), "the pointer " + p.type() + " does not point to the block type "
                    + block.outerType().name() + " (6.1)");
        }
        return p;
    }

    /** The pointer of a dereference: a typed pointer (2.1.1.7, 6.1). */
    private BFormula pointerOperand(Formula f, Scope s) {
        Formula inner = f instanceof Formula.Parenthesized p ? p.inner() : f;
        BFormula p = bindSettled(inner, s);
        if (p.type().isError()) {
            return new BFormula.Invalid(f.span());
        }
        if (!(p.type() instanceof Type.Pointer ptr)) {
            if (p.type() instanceof Type.NullPointer) {
                // @constraint 6.1/C18
                return invalid(f.span(), "NULL cannot be dereferenced (6.1)");
            }
            return invalid(f.span(), "a dereference needs a pointer; this formula has type " + p.type() + " (6.1)");
        }
        if (ptr.untyped()) {
            return invalid(f.span(), "an untyped pointer must be converted to a typed pointer before it is"
                    + " dereferenced (2.1.1.7, 6.1)");
        }
        if (ptr.target().unresolved()) {
            return invalid(f.span(), "the type name " + ptr.target().name() + " of the pointer is not declared"
                    + " (2.1.1.7)");
        }
        return p;
    }

    private BFormula tableRef(Formula.Ref r, Symbol.Table table, Scope s) {
        if (r.outputs() != null) {
            return invalid(r.span(), table.name() + " is a table, not a function (6.1)");
        }
        BFormula ptr = blockPointer(r, table.block, table.name(), s, "6.1");
        if (ptr instanceof BFormula.Invalid) {
            return ptr;
        }
        TableShape shape = table.shape;
        if (r.inputs() == null) {
            return new BFormula.TableRef(table, null, ptr, new Type.Table(shape), r.span());
        }
        if (!shape.dimensioned()) {
            return invalid(r.span(), table.name() + " is not dimensioned; it takes no subscript (6.1)");
        }
        List<BFormula> sub = subscript(r.inputs(), shape, table.name(), r.span(), s, table.constant);
        if (sub == null) {
            return new BFormula.Invalid(r.span());
        }
        return new BFormula.TableRef(table, sub, ptr, entryType(shape), r.span());
    }

    /** The type of an entry of a dimensioned table (6.1). */
    private static Type entryType(TableShape shape) {
        TableShape e = shape.entryShape();
        if (e.entryType != null) {
            return e.entryType;
        }
        return new Type.Table(shape.entry());
    }

    /**
     * A subscript: as many indices as dimensions, each convertible to the type of its dimension
     * and within its bounds if known (6.1, 6.2).
     */
    List<BFormula> subscript(List<Formula> indices, TableShape shape, String name, Span span, Scope s,
            boolean constantTable) {
        String section = constantTable ? "6.2" : "6.1";
        if (indices.size() != shape.dims.size()) {
            // @constraint 6.1/C2 6.2/C2
            a.error(span, "the subscript of " + name + " has " + indices.size() + " ind" + (indices.size() == 1 ? "ex"
                    : "ices") + ", but the table has " + shape.dims.size() + " dimension"
                    + (shape.dims.size() == 1 ? "" : "s") + " (" + section + ")");
            return null;
        }
        List<BFormula> out = new ArrayList<>();
        boolean ok = true;
        for (int i = 0; i < indices.size(); i++) {
            Dim d = shape.dims.get(i);
            BFormula b = bind(indices.get(i), s);
            if (d.star()) {
                b = settle(b, s);
                if (!(b.type() instanceof Type.Int) && !b.type().isError()) {
                    // @constraint 6.1/C4
                    a.error(b.span(), "an index of a * dimension is an integer formula (6.1)");
                    ok = false;
                }
            } else if (constantTable) {
                // the index of a constant table must have the type of its dimension (6.2)
                b = coerce(b, d.type(), ' ', Site.CONSTANT_INDEX, s);
                if (b instanceof BFormula.Implicit imp && !types.equivalent(imp.operand().type(), d.type())) {
                    // @constraint 6.2/C3
                    a.error(b.span(), "an index of the constant table " + name + " must have the type " + d.type()
                            + " of its dimension; this one has type " + imp.operand().type() + " (6.2)");
                    ok = false;
                }
                if (b.value() != null && !d.contains(b.value())) {
                    a.error(b.span(), "the index " + b.value() + " is outside the bounds " + d + " of dimension " + i
                            + " of " + name + " (6.2)");
                    ok = false;
                }
            } else {
                // @constraint 6.1/C3 6.2/C3
                b = coerce(b, d.type(), ' ', Site.INDEX, s);
                if (b.value() != null && !d.contains(b.value())) {
                    // @constraint 6.1/C7
                    a.error(b.span(), "the index " + b.value() + " is outside the bounds " + d + " of dimension " + i
                            + " of " + name + " (6.1)");
                    ok = false;
                }
            }
            if (b.type().isError()) {
                ok = false;
            }
            out.add(b);
        }
        return ok ? out : null;
    }

    private BFormula tableItemRef(Formula.Ref r, Symbol.TableItem item, Scope s) {
        if (r.outputs() != null) {
            return invalid(r.span(), item.name() + " is a table item, not a function (6.1)");
        }
        TableShape dimsOf;
        BFormula ptr = null;
        boolean inTableType = item.owner.isType;
        BlockShape block = item.table != null ? item.table.block : null;
        boolean inBlockType = block != null && block.inType();
        if (inTableType) {
            if (r.dereference() == null) {
                // @constraint 6.1/C5 2.1.2/C6
                return invalid(r.span(), item.name() + " is declared in the table type " + item.owner.name
                        + "; it is reached only with a table dereference '@ pointer' (6.1, 2.1.2)");
            }
            ptr = pointerOperand(r.dereference(), s);
            if (ptr instanceof BFormula.Invalid) {
                return ptr;
            }
            Symbol.TypeName t = ((Type.Pointer) ptr.type()).target().type();
            if (t.table == null || !t.table.hasItem(item)) {
                return invalid(r.dereference().span(), "the pointer " + ptr.type() + " does not point to a table whose"
                        + " entry contains " + item.name() + " (6.1)");
            }
            if (!t.table.dimensioned() && (t.table.parallel() || t.table.tight())) {
                // @constraint 6.1/C16
                return invalid(r.dereference().span(), "a pointer to an undimensioned parallel or tight table type"
                        + " cannot be dereferenced (6.1)");
            }
            dimsOf = t.table;
        } else if (inBlockType) {
            ptr = blockPointer(r, block, item.name(), s, "6.1");
            if (ptr instanceof BFormula.Invalid) {
                return ptr;
            }
            dimsOf = item.table.shape;
        } else {
            if (r.dereference() != null) {
                return invalid(r.dereference().span(), item.name() + " belongs to the table " + item.table.name()
                        + ", not to a table type; it takes no dereference (6.1)");
            }
            dimsOf = item.table.shape;
        }
        List<BFormula> sub = null;
        if (dimsOf.dimensioned()) {
            if (r.inputs() == null) {
                // @constraint 6.1/C1 6.2/C1
                return invalid(r.span(), "the table of " + item.name() + " is dimensioned; " + item.name()
                        + " needs a subscript (" + (item.table != null && item.table.constant ? "6.2" : "6.1") + ")");
            }
            sub = subscript(r.inputs(), dimsOf, item.name(), r.span(), s, item.table != null && item.table.constant);
            if (sub == null) {
                return new BFormula.Invalid(r.span());
            }
        } else if (r.inputs() != null) {
            // @constraint 6.1/C2
            return invalid(r.span(), "the table of " + item.name() + " is not dimensioned; " + item.name()
                    + " takes no subscript (6.1)");
        }
        return new BFormula.TableItemRef(item, sub, ptr, item.type, r.span());
    }

    private BFormula subroutineRef(Formula.Ref r, Symbol.Subroutine sub, Scope s, boolean target) {
        if (sub.machineSpecific) {
            return machineSpecificCall(r, sub, s);
        }
        a.ensureSignature(sub);
        Symbol.Subroutine current = s.subroutine();
        if (target && r.inputs() == null && r.dereference() == null) {
            if (sub.function && isWithin(s, sub)) {
                return new BFormula.FunctionResult(sub, sub.result, r.span());
            }
            // @constraint 6.1/C14
            return invalid(r.span(), sub.name() + " is a " + sub.kind() + "; a function name is a variable only within"
                    + " the body of that function (6.1, 3.2)");
        }
        if (!sub.function) {
            return invalid(r.span(), sub.name() + " is a procedure; only functions are called in formulas (6.3, 4.5)");
        }
        if (r.dereference() != null) {
            return invalid(r.dereference().span(), "a function call takes no dereference (6.3)");
        }
        if (isWithin(s, sub) && !sub.recursive()) {
            // @constraint 3.2/C5
            a.warning(r.span(), "this call of " + sub.name() + " within its own body is a recursive invocation, but "
                    + sub.name() + " is not declared REC (3.2)");
        }
        List<Formula> ins = r.inputs() == null ? List.of() : r.inputs();
        List<Formula> outs = r.outputs() == null ? List.of() : r.outputs();
        Parameters.Bound args = a.parameters.bind(sub, ins, outs, r.span(), s);
        a.noteCall(s, sub);
        if (args == null) {
            return new BFormula.Invalid(r.span());
        }
        return new BFormula.Call(sub, args.inputs(), args.outputs(), sub.result, r.span());
    }

    /**
     * A call of a machine-specific function (3.5): floating arguments of any precision; the result
     * has the type of the argument (both arguments of ARCTAN2 are converted to the greater
     * precision), or S MAXINTSIZE for FLOOR and CEILING (docs/runtime-io.md).
     */
    private BFormula machineSpecificCall(Formula.Ref r, Symbol.Subroutine sub, Scope s) {
        List<Formula> ins = r.inputs() == null ? List.of() : r.inputs();
        int arity = MachineSpecific.arity(sub.name());
        if (r.dereference() != null || r.outputs() != null || ins.size() != arity) {
            return invalid(r.span(), sub.name() + " is a machine-specific function of " + arity + " floating argument"
                    + (arity == 1 ? "" : "s") + " (3.5)");
        }
        List<BFormula> args = new ArrayList<>();
        int precision = 0;
        for (Formula f : ins) {
            BFormula b = bindSettled(f, s);
            if (b.type().isError()) {
                return new BFormula.Invalid(r.span());
            }
            if (!(b.type() instanceof Type.Float ft)) {
                return invalid(b.span(), "the argument of " + sub.name() + " is a floating formula; this one has type "
                        + b.type() + " (3.5)");
            }
            precision = Math.max(precision, ft.precision());
            args.add(b);
        }
        Type.Float common = new Type.Float(precision);
        for (int i = 0; i < args.size(); i++) {
            args.set(i, coerce(args.get(i), common, ' ', Site.PARAMETER, s));
        }
        Type result = MachineSpecific.INTEGER.contains(sub.name()) ? new Type.Int(true, m.maxIntSize) : common;
        return new BFormula.Call(sub, args, List.of(), result, r.span());
    }

    /** Whether scope {@code s} lies within the body of subroutine {@code sub}. */
    static boolean isWithin(Scope s, Symbol.Subroutine sub) {
        for (Scope x = s; x != null; x = x.parent) {
            if (x.kind == Scope.Kind.SUBROUTINE && x.owner == sub) {
                return true;
            }
        }
        return false;
    }

    /** {@code type-name ( formula )}: a conversion by a type name (7.0). */
    private BFormula typeNameConversion(Formula.Ref r, Symbol.TypeName t, Scope s) {
        if (r.inputs() == null || r.inputs().size() != 1 || r.outputs() != null || r.dereference() != null) {
            return invalid(r.span(), t.name() + " is a " + t.kind() + "; it is used in a formula only as a conversion"
                    + " '" + t.name() + "(formula)' (7.0)");
        }
        Type target = switch (t.typeKind) {
            case ITEM -> t.itemType;
            case TABLE -> new Type.Table(t.table);
            case BLOCK -> null;
        };
        if (target == null) {
            return invalid(r.span(), "a block cannot be the target of a conversion (7.0)");
        }
        return explicitConversion(target, t.rounding, r.inputs().getFirst(), r.span(), s);
    }

    // ================================================================== dereference

    private BFormula dereference(Formula.Dereference d, Scope s) {
        BFormula p = pointerOperand(d.pointer(), s);
        if (p instanceof BFormula.Invalid) {
            return p;
        }
        Symbol.TypeName t = ((Type.Pointer) p.type()).target().type();
        switch (t.typeKind) {
            case ITEM -> {
                if (d.subscript() != null) {
                    return invalid(d.span(), "the pointer points to an item of type " + t.name() + "; it takes no"
                            + " subscript (6.1)");
                }
                return new BFormula.Deref(p, null, t.itemType, d.span());
            }
            case BLOCK -> {
                if (d.subscript() != null) {
                    return invalid(d.span(), "a block takes no subscript (6.1)");
                }
                return new BFormula.Deref(p, null, new Type.Block(t.block), d.span());
            }
            default -> {
                TableShape shape = t.table;
                if (!shape.dimensioned() && (shape.parallel() || shape.tight())) {
                    // @constraint 6.1/C16
                    return invalid(d.span(), "a pointer to an undimensioned parallel or tight table type cannot be"
                            + " dereferenced (6.1)");
                }
                if (d.subscript() == null) {
                    return new BFormula.Deref(p, null, new Type.Table(shape), d.span());
                }
                if (!shape.dimensioned()) {
                    return invalid(d.span(), "the table type " + t.name() + " is not dimensioned; it takes no subscript"
                            + " (6.1)");
                }
                List<BFormula> sub = subscript(d.subscript(), shape, t.name(), d.span(), s, false);
                if (sub == null) {
                    return new BFormula.Invalid(d.span());
                }
                return new BFormula.Deref(p, sub, entryType(shape), d.span());
            }
        }
    }

    // ================================================================== operators (5.1, 5.2)

    private BFormula unary(Formula.Unary u, Scope s) {
        BFormula x = bind(u.operand(), s);
        Type t = x.type();
        if (t.isError()) {
            return x;
        }
        if (u.operator() == NOT) {
            x = settle(x, s);
            if (!(x.type() instanceof Type.Bit b)) {
                return invalid(u.span(), "NOT applies to a bit formula; this operand has type " + x.type() + " (5.2)");
            }
            Value v = x.value() instanceof Value.Bits bits
                    ? new Value.Bits(bits.bits().not(), b.size()) : null;
            return new BFormula.Unary(NOT, x, b, v, u.span());
        }
        Value xv = x.value();
        boolean minus = u.operator() == MINUS;
        return switch (t) {
            case Type.RealLiteral r -> new BFormula.Literal(new Value.Real(minus ? xv.asNumber().negate()
                    : xv.asNumber()), Type.REAL_LITERAL, u.span());
            case Type.Int i -> {
                Type.Int rt = types.signedOfSize(i.size());
                Value v = xv == null ? null : new Value.Int(minus ? xv.asInteger().negate() : xv.asInteger());
                yield checkedInteger(new BFormula.Unary(u.operator(), x, rt, v, u.span()));
            }
            case Type.Float f -> {
                Value v = xv == null ? null : new Value.Real(minus ? xv.asNumber().negate() : xv.asNumber());
                yield checkedFloat(new BFormula.Unary(u.operator(), x, f, v, u.span()));
            }
            case Type.Fixed f -> {
                Value v = xv == null ? null : new Value.Real(minus ? xv.asNumber().negate() : xv.asNumber());
                yield checkedFixed(new BFormula.Unary(u.operator(), x, f, v, u.span()), false);
            }
            default -> invalid(u.span(), "a sign applies to a numeric formula; this operand has type " + t + " (5.1)");
        };
    }

    private BFormula binary(Formula.Binary f, Scope s) {
        TokenKind op = f.operator();
        boolean inConversion = a.inFixedConversion;
        a.inFixedConversion = false;
        BFormula l = bind(f.left(), s);
        BFormula r = bind(f.right(), s);
        a.inFixedConversion = inConversion;
        if (l.type().isError() || r.type().isError()) {
            return new BFormula.Invalid(f.span());
        }
        return switch (op) {
            case PLUS, MINUS, STAR, SLASH, MOD, POWER -> arithmetic(op, l, r, f, s, inConversion);
            case EQ, NE, LT, GT, LE, GE -> relational(op, l, r, f, s);
            case AND, OR, XOR, EQV -> logical(op, l, r, f, s);
            default -> invalid(f.span(), "unknown operator " + op);
        };
    }

    /** Gives real-literal operands the type of the other operand (8.3.1). */
    private BFormula[] resolveLiterals(BFormula l, BFormula r, Scope s) {
        boolean lr = l.type() instanceof Type.RealLiteral;
        boolean rr = r.type() instanceof Type.RealLiteral;
        if (lr && rr) {
            return new BFormula[] {settle(l, s), settle(r, s)};
        }
        if (lr) {
            return new BFormula[] {literalTo(l, r.type(), roundingOf(r), Site.CONVERSION), r};
        }
        if (rr) {
            return new BFormula[] {l, literalTo(r, l.type(), roundingOf(l), Site.CONVERSION)};
        }
        return new BFormula[] {l, r};
    }

    /** The round-or-truncate attribute of a variable or constant, if the formula is one. */
    static char roundingOf(BFormula b) {
        return switch (b) {
            case BFormula.ItemRef i -> i.item().rounding;
            case BFormula.TableItemRef i -> i.item().rounding;
            default -> ' ';
        };
    }

    private BFormula arithmetic(TokenKind op, BFormula l0, BFormula r0, Formula.Binary f, Scope s,
            boolean inConversion) {
        BFormula[] lr = resolveLiterals(l0, r0, s);
        BFormula l = lr[0];
        BFormula r = lr[1];
        if (l.type().isError() || r.type().isError()) {
            return new BFormula.Invalid(f.span());
        }
        Type lt = l.type();
        Type rt = r.type();
        String sym = op == STAR ? "*" : op == SLASH ? "/" : op == POWER ? "**" : op == MOD ? "MOD"
                : op == PLUS ? "+" : "-";
        // integer operands
        if (lt instanceof Type.Int li && rt instanceof Type.Int ri) {
            Type.Int t = types.integerResult(li, ri);
            Value v = null;
            if (l.value() != null && r.value() != null) {
                v = integerValue(op, l.value().asInteger(), r.value().asInteger(), f.span());
                if (v == null) {
                    return new BFormula.Invalid(f.span());
                }
            }
            return checkedInteger(new BFormula.Binary(op, l, r, t, v, f.span()));
        }
        if (op == MOD) {
            // @constraint 5.1.1/C2
            return invalid(f.span(), "MOD is defined for integer operands only; the operands have types " + lt
                    + " and " + rt + " (5.1.1, 5.1.3)");
        }
        // floating operands
        if (lt instanceof Type.Float lf && rt instanceof Type.Float rf) {
            if (op == POWER && l.value() != null && l.value().asNumber().signum() < 0) {
                // @constraint 5.1.2/C4
                return invalid(f.span(), "the base of a floating exponentiation with a floating power must not be"
                        + " negative (5.1.2)");
            }
            Type.Float t = new Type.Float(Math.max(lf.precision(), rf.precision()));
            return checkedFloat(new BFormula.Binary(op, l, r, t, floatValue(op, l, r, t, f.span()), f.span()));
        }
        if (lt instanceof Type.Float lf && rt instanceof Type.Int && op == POWER) {
            return checkedFloat(new BFormula.Binary(op, l, r, lf, floatValue(op, l, r, lf, f.span()), f.span()));
        }
        if (lt instanceof Type.Int && rt instanceof Type.Float && op == POWER) {
            // @constraint 5.1.2/C5 5.1.2/C6
            return invalid(f.span(), "an integer base cannot be raised to a floating power; convert the base to floating"
                    + " or the power to integer (5.1.2)");
        }
        // fixed operands
        boolean lfx = lt instanceof Type.Fixed;
        boolean rfx = rt instanceof Type.Fixed;
        if ((lfx || rfx) && op == POWER) {
            return invalid(f.span(), "** is not defined for fixed operands (5.1.3)");
        }
        if (lfx && rfx) {
            Type.Fixed a1 = (Type.Fixed) lt;
            Type.Fixed a2 = (Type.Fixed) rt;
            switch (op) {
                case PLUS, MINUS -> {
                    if (a1.scale() != a2.scale()) {
                        // @constraint 5.1.3/C3
                        return invalid(f.span(), "the operands of fixed " + sym + " must have identical scales; they"
                                + " have types " + a1 + " and " + a2 + " (5.1.3)");
                    }
                    Type.Fixed t = new Type.Fixed(a1.scale(), Math.max(a1.fraction(), a2.fraction()));
                    return checkedFixed(new BFormula.Binary(op, l, r, t, fixedValue(op, l, r, t), f.span()), inConversion);
                }
                case STAR -> {
                    Type.Fixed t = new Type.Fixed(a1.scale() + a2.scale(), a1.fraction() + a2.fraction());
                    BFormula b = new BFormula.Binary(op, l, r, t, fixedValue(op, l, r, t), f.span());
                    if (!inConversion && !validFixed(t)) {
                        return invalid(f.span(), "the product has type " + t + ", which is no valid fixed type; it must"
                                + " be explicitly converted (5.1.3)");
                    }
                    return inConversion ? b : checkedFixed(b, false);
                }
                default -> {
                    return fixedQuotient(l, r, f, inConversion);
                }
            }
        }
        if (lfx && rt instanceof Type.Int) {
            Type.Fixed t = (Type.Fixed) lt;
            if (op == STAR || op == SLASH) {
                return checkedFixed(new BFormula.Binary(op, l, r, t, fixedValue(op, l, r, t), f.span()), inConversion);
            }
        }
        if (lt instanceof Type.Int && rfx) {
            if (op == STAR) {
                Type.Fixed t = (Type.Fixed) rt;
                return checkedFixed(new BFormula.Binary(op, l, r, t, fixedValue(op, l, r, t), f.span()), inConversion);
            }
            if (op == SLASH) {
                return fixedQuotient(l, r, f, inConversion);
            }
        }
        if (!lt.isNumeric() || !rt.isNumeric()) {
            Type bad = lt.isNumeric() ? rt : lt;
            // @constraint 5.1.2/C2 5.1.3/C2
            return invalid(f.span(), "the operands of " + sym + " are numeric; this one has type " + bad + " (5.1)");
        }
        // @constraint 5.1.2/C2 5.1.3/C2
        return invalid(f.span(), lt.className() + " and " + rt.className() + " operands cannot be combined by " + sym
                + "; one must be explicitly converted (5.1, 7.0)");
    }

    /** A fixed quotient with a fixed divisor, legal only as the operand of a fixed conversion (5.1.3). */
    private BFormula fixedQuotient(BFormula l, BFormula r, Formula.Binary f, boolean inConversion) {
        if (!inConversion) {
            return invalid(f.span(), "a quotient with a fixed divisor is exact and must be explicitly converted to a"
                    + " fixed type (5.1.3)");
        }
        Value v = null;
        if (l.value() != null && r.value() != null) {
            if (r.value().asNumber().signum() == 0) {
                // @constraint 5.1.3/C5
                return invalid(f.span(), "the divisor must be non-zero (5.1.3)");
            }
            v = ops.fixedQuotient(l.value().asNumber(), r.value().asNumber());
        }
        return new BFormula.Binary(SLASH, l, r, Type.FIXED_QUOTIENT, v, f.span());
    }

    /** Whether a fixed type is valid: precision in 1..MAXFIXEDPRECISION, scale in -127..127 (2.1.1.3). */
    boolean validFixed(Type.Fixed t) {
        return t.precision() > 0 && t.precision() <= m.maxFixedPrecision && t.scale() >= -127 && t.scale() <= 127;
    }

    private Value integerValue(TokenKind op, BigInteger x, BigInteger y, Span span) {
        try {
            return ops.integer(op, x, y);
        } catch (ValueOps.Violation e) {
            a.error(span, e.getMessage());
            return null;
        }
    }

    /** Reports an integer compile-time value outside the range of its type (5.1.1). */
    private BFormula checkedInteger(BFormula b) {
        if (b.value() instanceof Value.Int v && b.type() instanceof Type.Int t && !Machine.inRange(t, v.value())) {
            // @constraint 5.1.1/C1
            return invalid(b.span(), "the value " + v + " is outside the range of " + t + " (5.1.1)");
        }
        return b;
    }

    private Value floatValue(TokenKind op, BFormula l, BFormula r, Type.Float t, Span span) {
        if (l.value() == null || r.value() == null) {
            return null;
        }
        try {
            return ops.floating(op, l.value().asNumber(), r.value().asNumber(), r.type() instanceof Type.Int, t);
        } catch (ValueOps.Violation e) {
            a.error(span, e.getMessage());
            return null;
        }
    }

    /** Reports a floating compile-time value outside the value set of its precision (5.1.2). */
    private BFormula checkedFloat(BFormula b) {
        if (b.value() instanceof Value.Real v && b.type() instanceof Type.Float t && !m.inFloatRange(v.value(), t.precision())) {
            // @constraint 5.1.2/C1
            return invalid(b.span(), "the value " + v + " is outside the range of " + t + " (5.1.2)");
        }
        return b;
    }

    private Value fixedValue(TokenKind op, BFormula l, BFormula r, Type.Fixed t) {
        if (l.value() == null || r.value() == null) {
            return null;
        }
        try {
            return ops.fixed(op, l.value().asNumber(), r.value().asNumber(), t);
        } catch (ValueOps.Violation e) {
            a.error(r.span(), e.getMessage());
            return null;
        }
    }

    /** Reports a fixed compile-time value outside the range of its implemented precision (5.1.3). */
    private BFormula checkedFixed(BFormula b, boolean operandOfConversion) {
        if (!operandOfConversion && b.value() instanceof Value.Real v && b.type() instanceof Type.Fixed t) {
            int pp = Math.max(m.implFixed(t.scale(), t.fraction()), t.precision());
            int ff = pp - t.scale();
            if (v.value().compareTo(Machine.maxFixed(t.scale(), ff)) > 0
                    || v.value().compareTo(Machine.minFixed(t.scale(), ff)) < 0) {
                // @constraint 5.1.3/C1
                return invalid(b.span(), "the value " + v + " is outside the range of " + t + " (5.1.3)");
            }
        }
        return b;
    }

    private BFormula relational(TokenKind op, BFormula l0, BFormula r0, Formula.Binary f, Scope s) {
        BFormula l = l0;
        BFormula r = r0;
        // status constants take the type of the other operand if it is determined (7.0 (6))
        boolean la = ambiguousStatus(l);
        boolean ra = ambiguousStatus(r);
        if (la && ra) {
            BFormula ls = trySettleStatus(l, s);
            BFormula rs = trySettleStatus(r, s);
            if (ls == null && rs == null) {
                // @constraint 5.2.1/C1
                return invalid(f.span(), "when both operands are status constants, at least one must belong to a single"
                        + " status type (5.2.1)");
            }
            if (ls != null) {
                l = ls;
                r = coerce(r, l.type(), ' ', Site.RELATION, s);
            } else {
                r = rs;
                l = coerce(l, r.type(), ' ', Site.RELATION, s);
            }
        } else if (la) {
            l = r.type() instanceof Type.Status ? coerce(l, r.type(), ' ', Site.RELATION, s) : settle(l, s);
        } else if (ra) {
            r = l.type() instanceof Type.Status ? coerce(r, l.type(), ' ', Site.RELATION, s) : settle(r, s);
        }
        BFormula[] lr = resolveLiterals(l, r, s);
        l = lr[0];
        r = lr[1];
        if (l.type().isError() || r.type().isError()) {
            return new BFormula.Invalid(f.span());
        }
        Type lt = l.type();
        Type rt = r.type();
        boolean ok;
        String problem = null;
        switch (lt) {
            case Type.Int i -> ok = rt instanceof Type.Int;
            case Type.Float x -> ok = rt instanceof Type.Float;
            case Type.Fixed x -> {
                ok = rt instanceof Type.Fixed;
                if (ok) {
                    Type.Fixed y = (Type.Fixed) rt;
                    Type.Fixed common = new Type.Fixed(Math.max(x.scale(), y.scale()), Math.max(x.fraction(), y.fraction()));
                    if (!validFixed(common)) {
                        // @constraint 5.2.1/C4
                        return invalid(f.span(), "no fixed type exists to which both " + x + " and " + y + " are implicitly"
                                + " convertible (5.2.1)");
                    }
                }
            }
            case Type.Char c -> ok = rt instanceof Type.Char;
            case Type.Bit b -> {
                ok = rt instanceof Type.Bit;
                if (ok && op != EQ && op != NE) {
                    return invalid(f.span(), "bit strings are compared only with = and <> (5.2.1)");
                }
            }
            case Type.Status st -> {
                ok = rt instanceof Type.Status;
                if (ok && !types.equivalent(lt, rt)) {
                    // @constraint 5.2.1/C2
                    return invalid(f.span(), "the status operands have different types " + lt + " and " + rt + " (5.2.1)");
                }
            }
            case Type.Pointer p -> {
                ok = rt instanceof Type.Pointer || rt instanceof Type.NullPointer;
                if (rt instanceof Type.Pointer q && !p.untyped() && !q.untyped() && !types.equivalent(p, q)) {
                    // @constraint 5.2.1/C3
                    return invalid(f.span(), "the pointer operands have different types " + lt + " and " + rt
                            + "; one must be untyped (5.2.1)");
                }
            }
            case Type.NullPointer p -> ok = rt instanceof Type.Pointer || rt instanceof Type.NullPointer;
            default -> {
                ok = false;
                problem = "a " + lt.className() + " formula cannot be an operand of a relational expression (5.2.1)";
            }
        }
        if (!ok) {
            // @constraint 5.3/C1 5.3/C2 5.3/C3 5.4/C1 5.4/C2 5.4/C3 5.5/C1 5.5/C2 5.5/C3 5.6/C1 5.6/C2
            return invalid(f.span(), problem != null ? problem : "the operands of the relational expression have types "
                    + lt + " and " + rt + "; they must be of the same type class (5.2.1, 7.0)");
        }
        Value v = null;
        if (l.value() != null && r.value() != null) {
            Integer c = compare(l.value(), r.value());
            if (c != null) {
                boolean res = switch (op) {
                    case EQ -> c == 0;
                    case NE -> c != 0;
                    case LT -> c < 0;
                    case GT -> c > 0;
                    case LE -> c <= 0;
                    default -> c >= 0;
                };
                v = new Value.Bits(res ? BigInteger.ONE : BigInteger.ZERO, 1);
            }
        }
        return new BFormula.Binary(op, l, r, Type.BOOLEAN, v, f.span());
    }

    private BFormula trySettleStatus(BFormula b, Scope s) {
        List<Type.Status> c = s.statusTypesWith(((Type.StatusConstant) b.type()).constant());
        return c.size() == 1 ? coerce(b, c.getFirst(), ' ', Site.RELATION, s) : null;
    }

    /** Compares two compile-time values of the same class, or returns null. */
    static Integer compare(Value x, Value y) {
        return ValueOps.compare(x, y);
    }

    private static String pad(String s, int n) {
        return s.length() >= n ? s : s + " ".repeat(n - s.length());
    }

    private BFormula logical(TokenKind op, BFormula l0, BFormula r0, Formula.Binary f, Scope s) {
        BFormula l = settle(l0, s);
        BFormula r = settle(r0, s);
        if (!(l.type() instanceof Type.Bit lb) || !(r.type() instanceof Type.Bit rb)) {
            if (l.type().isError() || r.type().isError()) {
                return new BFormula.Invalid(f.span());
            }
            Type bad = l.type() instanceof Type.Bit ? r.type() : l.type();
            // @constraint 5.2/C1 5.2/C2 5.2/C3
            return invalid(f.span(), "the operands of " + op.name() + " are bit formulas; this one has type " + bad
                    + " (5.2)");
        }
        Type.Bit t = new Type.Bit(Math.max(lb.size(), rb.size()));
        Value v = null;
        if (l.value() instanceof Value.Bits x && r.value() instanceof Value.Bits y) {
            BigInteger bx = x.bits();
            BigInteger by = y.bits();
            BigInteger res = switch (op) {
                case AND -> bx.and(by);
                case OR -> bx.or(by);
                case XOR -> bx.xor(by);
                default -> bx.xor(by).not();
            };
            v = new Value.Bits(res, t.size());
        }
        return new BFormula.Binary(op, l, r, t, v, f.span());
    }

    // ================================================================== conversions (7.0)

    private BFormula conversion(Formula.Conversion c, Scope s) {
        if (c.letter() == 'R') {
            return rep(c, s);
        }
        Type target;
        char rounding = ' ';
        if (c.type() == null) {
            target = switch (c.letter()) {
                case 'S' -> new Type.Int(true, m.intPrecision);
                case 'U' -> new Type.Int(false, m.intPrecision);
                case 'F' -> new Type.Float(m.floatPrecision);
                case 'B' -> new Type.Bit(1);
                case 'C' -> new Type.Char(1);
                default -> new Type.Pointer(null);
            };
        } else {
            if (c.type() instanceof TypeDesc.StatusType) {
                return invalid(c.type().span(), "a status conversion names a status type: (* status-type-name *) (7.0)");
            }
            Declarations.TypeInfo info = a.declarations.conversionType(c.type(), s);
            if (info == null) {
                return new BFormula.Invalid(c.span());
            }
            target = info.type();
            rounding = info.rounding();
        }
        return explicitConversion(target, rounding, c.argument(), c.span(), s);
    }

    /** An explicit conversion of a formula to {@code target} (7.0). */
    BFormula explicitConversion(Type target, char rounding, Formula argument, Span span, Scope s) {
        boolean fixedTarget = target instanceof Type.Fixed;
        boolean saved = a.inFixedConversion;
        a.inFixedConversion = fixedTarget;
        Formula arg = argument;
        while (arg instanceof Formula.Parenthesized p && fixedTarget) {
            arg = p.inner();
        }
        BFormula x = bind(arg, s);
        a.inFixedConversion = saved;
        if (x.type().isError() || target.isError()) {
            return new BFormula.Invalid(span);
        }
        Type from = x.type();
        // a real literal is converted to an integer, fixed or floating type (8.3.1)
        if (from instanceof Type.RealLiteral) {
            if (target instanceof Type.Int t) {
                BigInteger v = Machine.roundInteger(x.value().asNumber(), rounding);
                if (!Machine.inRange(t, v)) {
                    return invalid(span, "the converted value " + v + " is outside the range of " + t + " (7.0)");
                }
                return new BFormula.Convert(target, rounding, x, target, new Value.Int(v), span);
            }
            if (target instanceof Type.Float || target instanceof Type.Fixed) {
                BFormula lit = literalTo(x, target, rounding, Site.CONVERSION);
                if (lit instanceof BFormula.Invalid) {
                    return lit;
                }
                return new BFormula.Convert(target, rounding, x, target, lit.value(), span);
            }
            x = settle(x, s);
            from = x.type();
        }
        if (from instanceof Type.StatusConstant sc) {
            if (target instanceof Type.Status t) {
                if (!t.list().contains(sc.constant())) {
                    return invalid(span, "V(" + sc.constant() + ") is not a status constant of " + t + " (7.0)");
                }
                Value v = new Value.Status(sc.constant(), t.list().rep(sc.constant()));
                return new BFormula.Convert(target, rounding, x, target, v, span);
            }
            x = settle(x, s);
            from = x.type();
            if (from.isError()) {
                return new BFormula.Invalid(span);
            }
        }
        if (from instanceof Type.FixedQuotient) {
            if (!fixedTarget) {
                return settle(x, s);
            }
            Type.Fixed t = (Type.Fixed) target;
            Value v = null;
            if (x.value() != null) {
                v = new Value.Real(Machine.roundFixed(x.value().asNumber(), fixedFraction(t), rounding));
                if (!inFixedRange(t, v.asNumber())) {
                    return invalid(span, "the converted value " + v + " is outside the range of " + t + " (7.0)");
                }
            }
            return new BFormula.Convert(target, rounding, x, target, v, span);
        }
        String problem = explicitProblem(from, target, x);
        if (problem != null) {
            return invalid(span, problem);
        }
        Value v = x.value() == null ? null : convertValue(x.value(), from, target, rounding, span, false);
        if (x.value() != null && v == null && !(target instanceof Type.Pointer) && !(target instanceof Type.Table)) {
            return new BFormula.Invalid(span);
        }
        return new BFormula.Convert(target, rounding, x, target, v, span);
    }

    private boolean inFixedRange(Type.Fixed t, BigDecimal v) {
        return v.compareTo(Machine.maxFixed(t.scale(), t.fraction())) <= 0
                && v.compareTo(Machine.minFixed(t.scale(), t.fraction())) >= 0;
    }

    /** Why an explicit conversion is illegal (7.0), or null. */
    private String explicitProblem(Type from, Type to, BFormula x) {
        String cls = from.className();
        long bits = from instanceof Type.Bit b ? b.size() : -1;
        return switch (to) {
            case Type.Bit t -> from instanceof Type.Block ? "a block cannot be converted to a bit string (7.0)" : null;
            case Type.Int t -> {
                if (from instanceof Type.Bit) {
                    yield bits <= types.bitSize(t) ? null : "a bit string of " + bits + " bits is longer than BITSIZE of "
                            + t + " (" + types.bitSize(t) + "), so it cannot be converted (7.0)";
                }
                yield from instanceof Type.Int || from instanceof Type.Fixed || from instanceof Type.Float
                        || from instanceof Type.Pointer || from instanceof Type.NullPointer ? null
                        : "a " + cls + " value cannot be converted to an integer type (7.0)";
            }
            case Type.Float t -> {
                if (from instanceof Type.Bit) {
                    yield bits == types.bitSize(t) ? null : sizeProblem(bits, t);
                }
                yield from instanceof Type.Int || from instanceof Type.Fixed || from instanceof Type.Float ? null
                        : "a " + cls + " value cannot be converted to a floating type (7.0)";
            }
            case Type.Fixed t -> {
                if (from instanceof Type.Bit) {
                    yield bits == types.bitSize(t) ? null : sizeProblem(bits, t);
                }
                yield from instanceof Type.Int || from instanceof Type.Fixed || from instanceof Type.Float ? null
                        : "a " + cls + " value cannot be converted to a fixed type (7.0)";
            }
            case Type.Char t -> {
                if (from instanceof Type.Bit) {
                    yield bits == types.bitSize(t) ? null : sizeProblem(bits, t);
                }
                yield from instanceof Type.Char ? null : "a " + cls + " value cannot be converted to a character type"
                        + " (7.0)";
            }
            case Type.Status t -> {
                if (from instanceof Type.Bit) {
                    yield bits == types.bitSize(t) ? null : sizeProblem(bits, t);
                }
                if (from instanceof Type.Status f) {
                    yield f.list().equivalent(t.list()) ? null : "a status value cannot be converted to a different status"
                            + " type without first converting it to a bit string (7.0)";
                }
                yield "a " + cls + " value cannot be converted to a status type (7.0)";
            }
            case Type.Pointer t -> {
                if (from instanceof Type.Bit) {
                    yield bits == types.bitSize(t) ? null : sizeProblem(bits, t);
                }
                yield from instanceof Type.Int || from instanceof Type.Pointer || from instanceof Type.NullPointer ? null
                        : "a " + cls + " value cannot be converted to a pointer type (7.0)";
            }
            case Type.Table t -> {
                if (from instanceof Type.Bit) {
                    long tb = types.tableBits(t.shape());
                    yield tb < 0 || bits == tb ? null : sizeProblem(bits, t);
                }
                if (from instanceof Type.Table) {
                    yield types.equivalent(from, to) ? null : "a table cannot be converted to a different table type"
                            + " without first converting it to a bit string (7.0)";
                }
                yield "a " + cls + " value cannot be converted to a table type (7.0)";
            }
            default -> "invalid conversion (7.0)";
        };
    }

    private String sizeProblem(long bits, Type t) {
        return "a bit string of " + bits + " bits converts to " + t + " only if its size equals BITSIZE of the type ("
                + types.bitSize(t) + ") (7.0)";
    }

    /**
     * The value of a compile-time value converted to another type (7.0); null if the value is not
     * known (or an error was reported).
     *
     * @param implicit whether the conversion is implicit
     */
    Value convertValue(Value v, Type from, Type to, char rounding, Span span, boolean implicit) {
        try {
            return ops.convert(v, from, to, rounding, implicit);
        } catch (ValueOps.Violation e) {
            a.error(span, e.getMessage());
            return null;
        }
    }

    /** The bit representation of a compile-time value (7.0), or null if it depends on the machine's formats. */
    Value.Bits representation(Value v, Type t) {
        return ops.representation(v, t);
    }

    private String decodeChars(Value.Bits b) {
        return ops.decodeChars(b);
    }

    /** {@code REP ( named-variable )} (7.0). */
    private BFormula rep(Formula.Conversion c, Scope s) {
        BFormula x = bind(c.argument(), s);
        if (x.type().isError()) {
            return x;
        }
        if (!(x instanceof BFormula.ItemRef || x instanceof BFormula.TableRef || x instanceof BFormula.TableItemRef
                || x instanceof BFormula.BlockRef || x instanceof BFormula.Deref)) {
            return invalid(c.span(), "REP applies to a named variable (7.0)");
        }
        if (x instanceof BFormula.TableRef t && t.table().shape.starDimensions()) {
            return invalid(c.span(), "REP cannot be applied to a table with * dimensions (7.0)");
        }
        if (x instanceof BFormula.TableRef t && t.subscript() != null && t.table().shape.parallel()
                || x instanceof BFormula.Deref d && d.subscript() != null
                && ((Type.Pointer) d.pointer().type()).target().type().table.parallel()) {
            return invalid(c.span(), "REP cannot be applied to an entry of a parallel table (7.0)");
        }
        long bits = a.layout.occupiedBits(x);
        if (bits > m.maxBits) {
            return invalid(c.span(), "REP cannot be applied to an object of more than MAXBITS bits (7.0)");
        }
        return new BFormula.Rep(x, new Type.Bit((int) Math.max(bits, 1)), c.span());
    }

    // ================================================================== intrinsic functions (6.3)

    private BFormula intrinsic(Formula.Intrinsic f, Scope s) {
        List<Formula> args = f.arguments();
        TokenKind fn = f.function();
        int arity = switch (fn) {
            case NEXT, SHIFTL, SHIFTR, LBOUND, UBOUND -> 2;
            case BIT, BYTE -> 3;
            default -> 1;
        };
        if (args.size() != arity) {
            return new BFormula.Invalid(f.span()); // reported by the parser
        }
        return switch (fn) {
            case LOC -> loc(f, s);
            case NEXT -> next(f, s);
            case BIT -> substring(f, s, true);
            case BYTE -> substring(f, s, false);
            case SHIFTL, SHIFTR -> shift(f, s);
            case ABS -> abs(f, s);
            case SGN -> sgn(f, s);
            case BITSIZE, BYTESIZE, WORDSIZE -> size(f, s);
            case LBOUND, UBOUND -> bounds(f, s);
            case NWDSEN -> nwdsen(f, s);
            case FIRST, LAST -> statusInverse(f, s);
            case NENT -> nent(f, s);
            default -> invalid(f.span(), "unknown function " + fn);
        };
    }

    private BFormula loc(Formula.Intrinsic f, Scope s) {
        Formula arg = f.arguments().getFirst();
        BFormula x;
        if (arg instanceof Formula.Ref r && r.inputs() == null && r.dereference() == null
                && s.lookup(r.name().key()) instanceof Symbol sym
                && (sym instanceof Symbol.Label || sym instanceof Symbol.Subroutine)) {
            a.noteUse(sym, r.name());
            if (sym instanceof Symbol.Subroutine sub) {
                a.ensureSignature(sub);
            }
            x = new BFormula.NameArg(sym, Type.ERROR, r.span());
            return new BFormula.Intrinsic(LOC, List.of(x), new Type.Pointer(null), null, f.span());
        }
        x = bind(arg, s);
        if (x.type().isError()) {
            return new BFormula.Invalid(f.span());
        }
        Symbol.TypeName t = switch (x) {
            case BFormula.ItemRef i -> i.item().typeName;
            case BFormula.TableItemRef i -> i.item().typeName;
            case BFormula.TableRef tr when tr.subscript() == null -> tr.table().node != null
                    && tr.table().node.dimensions().isEmpty() && tr.table().shape.describedBy != null
                    ? tr.table().typeName : null;
            case BFormula.TableRef tr -> entryPointerType(tr.table());
            case BFormula.Deref d when d.subscript() == null -> ((Type.Pointer) d.pointer().type()).target().type();
            case BFormula.Deref d -> {
                Symbol.TypeName pt = ((Type.Pointer) d.pointer().type()).target().type();
                yield pt.table != null && pt.table.describedBy != null ? pt.table.describedBy.typeSymbol : null;
            }
            case BFormula.BlockRef b -> null;
            default -> {
                a.error(arg.span(), "the argument of LOC is a named variable, statement name, subroutine name or block"
                        + " reference (6.3.1)");
                yield null;
            }
        };
        if (!(x instanceof BFormula.ItemRef || x instanceof BFormula.TableItemRef || x instanceof BFormula.TableRef
                || x instanceof BFormula.Deref || x instanceof BFormula.BlockRef)) {
            return new BFormula.Invalid(f.span());
        }
        Type ptr = t == null ? new Type.Pointer(null) : new Type.Pointer(new PointerTarget(t));
        return new BFormula.Intrinsic(LOC, List.of(x), ptr, null, f.span());
    }

    /**
     * The type of LOC of an entry of a table (6.3.1): typed if the declaration of the data table or
     * of its table type includes a dimension-list followed by a type-name.
     */
    private static Symbol.TypeName entryPointerType(Symbol.Table table) {
        TableShape type = table.shape.describedBy;
        if (type == null) {
            return null;
        }
        if (table.node != null && !table.node.dimensions().isEmpty()) {
            return table.typeName;
        }
        // the dimensions come from the table type: TYPE tt TABLE (dims) type-name
        if (type.describedBy != null && !type.dims.isEmpty() && type.like == null) {
            return type.describedBy.typeSymbol;
        }
        return null;
    }

    private BFormula next(Formula.Intrinsic f, Scope s) {
        BFormula x = bind(f.arguments().get(0), s);
        if (ambiguousStatus(x)) {
            List<Type.Status> c = s.statusTypesWith(((Type.StatusConstant) x.type()).constant());
            if (c.size() != 1) {
                // @constraint 6.3.2/C1
                return invalid(x.span(), "the argument of NEXT cannot be a status constant that belongs to more than one"
                        + " status type (6.3.2)");
            }
            x = coerce(x, c.getFirst(), ' ', Site.CONVERSION, s);
        }
        BFormula n = bindSettled(f.arguments().get(1), s);
        if (x.type().isError() || n.type().isError()) {
            return new BFormula.Invalid(f.span());
        }
        if (!(n.type() instanceof Type.Int)) {
            return invalid(n.span(), "the increment of NEXT is an integer formula (6.3.2)");
        }
        if (x.type() instanceof Type.NullPointer) {
            // @constraint 6.3.2/C1
            return invalid(x.span(), "the argument of NEXT cannot be NULL (6.3.2)");
        }
        if (x.type() instanceof Type.Pointer) {
            return new BFormula.Intrinsic(NEXT, List.of(x, n), x.type(), null, f.span());
        }
        if (x.type() instanceof Type.Status st) {
            if (!st.list().defaultRepresentation()) {
                // @constraint 6.3.2/C2
                return invalid(x.span(), "NEXT applies only to status types with default representation (6.3.2)");
            }
            Value v = null;
            if (x.value() instanceof Value.Status sv && n.value() != null) {
                long idx = st.list().indexOf(sv.constant()) + n.value().asInteger().longValue();
                if (idx < 0 || idx >= st.list().constants().size()) {
                    // @constraint 6.3.2/C3
                    return invalid(f.span(), "NEXT returns a value outside the status list (6.3.2)");
                }
                String c = st.list().constants().get((int) idx);
                v = new Value.Status(c, st.list().rep(c));
            }
            return new BFormula.Intrinsic(NEXT, List.of(x, n), st, v, f.span());
        }
        // @constraint 5.4/C1 5.5/C1
        return invalid(x.span(), "the argument of NEXT is a pointer or status formula (6.3.2)");
    }

    /** BIT and BYTE (6.3.3, 6.3.4), as functions; {@link #substringVariable} binds them as variables. */
    private BFormula substring(Formula.Intrinsic f, Scope s, boolean bit) {
        BFormula x = bindSettled(f.arguments().get(0), s);
        return substringTail(f, x, s, bit, false);
    }

    /** BIT or BYTE as the target of an assignment (6.1). */
    BFormula substringVariable(Formula.Intrinsic f, Scope s) {
        boolean bit = f.function() == BIT;
        BFormula x = a.statements.target(f.arguments().getFirst(), s);
        return substringTail(f, x, s, bit, true);
    }

    private BFormula substringTail(Formula.Intrinsic f, BFormula x, Scope s, boolean bit, boolean variable) {
        BFormula first = bindSettled(f.arguments().get(1), s);
        BFormula count = bindSettled(f.arguments().get(2), s);
        if (x.type().isError() || first.type().isError() || count.type().isError()) {
            return new BFormula.Invalid(f.span());
        }
        String section = variable ? "6.1" : bit ? "6.3.3" : "6.3.4";
        long size;
        if (bit) {
            if (!(x.type() instanceof Type.Bit b)) {
                return invalid(x.span(), "the first argument of BIT is a bit formula (" + section + ")");
            }
            size = b.size();
        } else {
            if (!(x.type() instanceof Type.Char c)) {
                // @constraint 5.3/C1
                return invalid(x.span(), "the first argument of BYTE is a character formula (" + section + ")");
            }
            size = c.size();
        }
        if (!(first.type() instanceof Type.Int) || !(count.type() instanceof Type.Int)) {
            return invalid(f.span(), "the position and length of " + (bit ? "BIT" : "BYTE") + " are integer formulas ("
                    + section + ")");
        }
        BigInteger fv = first.value() == null ? null : first.value().asInteger();
        BigInteger nv = count.value() == null ? null : count.value().asInteger();
        if (nv != null && nv.signum() <= 0) {
            // @constraint 6.3.3/C2 6.3.4/C2 6.1/C11 6.1/C13
            return invalid(count.span(), "the length of the substring must be greater than zero (" + section + ")");
        }
        if ((fv != null && (fv.signum() < 0 || fv.compareTo(BigInteger.valueOf(size)) >= 0))
                || (fv != null && nv != null && fv.add(nv).compareTo(BigInteger.valueOf(size)) > 0)) {
            // @constraint 6.3.3/C1 6.3.4/C1 6.1/C10 6.1/C12
            return invalid(f.span(), "the substring lies beyond the bounds of the " + size + "-" + (bit ? "bit" : "byte")
                    + " string (" + section + ")");
        }
        Value v = null;
        if (!variable && x.value() != null && fv != null && nv != null) {
            int fi = fv.intValue();
            int ni = nv.intValue();
            if (x.value() instanceof Value.Bits b) {
                BigInteger sub = b.bits().shiftRight((int) size - fi - ni).and(BigInteger.ONE.shiftLeft(ni)
                        .subtract(BigInteger.ONE));
                v = new Value.Bits(sub, (int) size);
            } else if (x.value() instanceof Value.Chars c) {
                String sub = c.value().substring(fi, fi + ni);
                v = new Value.Chars(sub + " ".repeat((int) size - ni));
            }
        }
        return new BFormula.Intrinsic(bit ? BIT : BYTE, List.of(x, first, count), x.type(), v, f.span());
    }

    private BFormula shift(Formula.Intrinsic f, Scope s) {
        BFormula x = bindSettled(f.arguments().get(0), s);
        BFormula n = bindSettled(f.arguments().get(1), s);
        if (x.type().isError() || n.type().isError()) {
            return new BFormula.Invalid(f.span());
        }
        if (!(x.type() instanceof Type.Bit b)) {
            return invalid(x.span(), "the first argument of " + f.function() + " is a bit formula (6.3.5)");
        }
        if (!(n.type() instanceof Type.Int)) {
            return invalid(n.span(), "the shift count is an integer formula (6.3.5)");
        }
        if (n.value() != null && (n.value().asInteger().signum() < 0
                || n.value().asInteger().compareTo(BigInteger.valueOf(m.maxBits)) > 0)) {
            // @constraint 6.3.5/C1
            return invalid(n.span(), "the shift count must be non-negative and at most MAXBITS (6.3.5)");
        }
        Value v = null;
        if (x.value() instanceof Value.Bits bits && n.value() != null) {
            int k = n.value().asInteger().intValue();
            BigInteger r = f.function() == SHIFTL ? bits.bits().shiftLeft(k) : bits.bits().shiftRight(k);
            v = new Value.Bits(r, b.size());
        }
        return new BFormula.Intrinsic(f.function(), List.of(x, n), b, v, f.span());
    }

    private BFormula abs(Formula.Intrinsic f, Scope s) {
        BFormula x = bind(f.arguments().getFirst(), s);
        if (x.type().isError()) {
            return x;
        }
        if (!x.type().isNumeric()) {
            return invalid(x.span(), "the argument of ABS is a numeric formula (6.3.6)");
        }
        if (x.type() instanceof Type.RealLiteral) {
            return new BFormula.Literal(new Value.Real(x.value().asNumber().abs()), Type.REAL_LITERAL, f.span());
        }
        // the result is that of -x or +x (6.3.6)
        Type t = x.type() instanceof Type.Int i ? types.signedOfSize(i.size()) : x.type();
        Value v = x.value() == null ? null : switch (x.value()) {
            case Value.Int i -> new Value.Int(i.value().abs());
            case Value.Real r -> new Value.Real(r.value().abs());
            default -> null;
        };
        BFormula b = new BFormula.Intrinsic(ABS, List.of(x), t, v, f.span());
        return t instanceof Type.Int ? checkedInteger(b) : t instanceof Type.Float ? checkedFloat(b)
                : checkedFixed(b, false);
    }

    private BFormula sgn(Formula.Intrinsic f, Scope s) {
        BFormula x = bindSettled(f.arguments().getFirst(), s);
        if (x.type().isError()) {
            return x;
        }
        if (!x.type().isNumeric()) {
            return invalid(x.span(), "the argument of SGN is a numeric formula (6.3.7)");
        }
        Value v = x.value() == null ? null : Value.Int.of(x.value().asNumber().signum());
        return new BFormula.Intrinsic(SGN, List.of(x), new Type.Int(true, 1), v, f.span());
    }

    /** A name used as the argument of a size, bounds, NWDSEN, NENT or status inverse function. */
    private Symbol nameArgument(Formula f, Scope s) {
        if (f instanceof Formula.Ref r && r.inputs() == null && r.dereference() == null) {
            Symbol sym = s.lookup(r.name().key());
            if (sym != null) {
                a.noteUse(sym, r.name());
            }
            return sym;
        }
        return null;
    }

    private BFormula size(Formula.Intrinsic f, Scope s) {
        Formula arg = f.arguments().getFirst();
        Symbol sym = nameArgument(arg, s);
        long bits;
        boolean known = true;
        BFormula x;
        if (sym instanceof Symbol.TypeName t) {
            Type tt = switch (t.typeKind) {
                case ITEM -> t.itemType;
                case TABLE -> new Type.Table(t.table);
                case BLOCK -> new Type.Block(t.block);
            };
            bits = types.bitSize(tt);
            x = new BFormula.NameArg(t, tt, arg.span());
        } else if (sym instanceof Symbol.Block b) {
            bits = types.bitSize(new Type.Block(b.shape));
            known = false; // the arguments of a compile-time size function are not blocks (5.0)
            x = new BFormula.BlockRef(b, null, new Type.Block(b.shape), arg.span());
        } else {
            x = bindSettled(arg, s);
            if (x.type().isError()) {
                return x;
            }
            bits = types.bitSize(x.type());
            if (x instanceof BFormula.TableRef tr && tr.table().shape.starDimensions()) {
                known = false;
            }
        }
        Type.Int t = new Type.Int(true, m.maxIntSize);
        if (bits < 0) {
            return new BFormula.Intrinsic(f.function(), List.of(x), t, null, f.span());
        }
        long words = types.words(bits);
        if (f.function() == BITSIZE && words > Machine.maxInt(m.maxIntSize).longValue() / m.bitsInWord) {
            // @constraint 6.3.8/C1
            return invalid(f.span(), "BITSIZE is applied to an object of more than MAXINT(MAXINTSIZE)/BITSINWORD words"
                    + " (6.3.8)");
        }
        if (f.function() == BYTESIZE && words > Machine.maxInt(m.maxIntSize).longValue() / m.bytesInWord) {
            // @constraint 6.3.8/C2
            return invalid(f.span(), "BYTESIZE is applied to an object of more than MAXINT(MAXINTSIZE)/BYTESINWORD words"
                    + " (6.3.8)");
        }
        long value = switch (f.function()) {
            case BITSIZE -> bits;
            case BYTESIZE -> (bits + m.bitsInByte - 1) / m.bitsInByte;
            default -> words;
        };
        return new BFormula.Intrinsic(f.function(), List.of(x), t, known ? Value.Int.of(value) : null, f.span());
    }

    /** The table shape a bounds, NWDSEN or NENT argument designates: a table name or table type name. */
    private TableShape tableArgument(Formula arg, Scope s, String fn, String section) {
        Symbol sym = nameArgument(arg, s);
        if (sym instanceof Symbol.Table t) {
            return t.shape;
        }
        if (sym instanceof Symbol.TypeName t && t.typeKind == Symbol.TypeName.Kind.TABLE) {
            return t.table;
        }
        if (sym == null && arg instanceof Formula.Ref r && r.inputs() == null) {
            a.error(arg.span(), r.name().text() + " is not declared (2.0)");
            return null;
        }
        a.error(arg.span(), "the argument of " + fn + " is a table name or table type name (" + section + ")");
        return null;
    }

    private BFormula bounds(Formula.Intrinsic f, Scope s) {
        TableShape shape = tableArgument(f.arguments().get(0), s, f.function().name(), "6.3.9");
        Integer n = compileTimeInt(f.arguments().get(1), s, "the dimension-number");
        if (shape == null || n == null) {
            return new BFormula.Invalid(f.span());
        }
        if (n < 0 || n >= shape.dims.size()) {
            // @constraint 6.3.9/C1
            return invalid(f.arguments().get(1).span(), "the dimension-number must be at least 0 and less than the number"
                    + " of dimensions (" + shape.dims.size() + ") of the table (6.3.9)");
        }
        Dim d = shape.dims.get(n);
        Value v;
        if (d.star()) {
            v = f.function() == LBOUND ? Value.Int.of(0) : null;
        } else {
            v = f.function() == LBOUND ? d.lower() : d.upper();
        }
        BFormula dim = new BFormula.Literal(Value.Int.of(n), m.literalType(BigInteger.valueOf(n)),
                f.arguments().get(1).span());
        BFormula table = v == null ? starTable(f.arguments().get(0), s) : null;
        return new BFormula.Intrinsic(f.function(), table == null ? List.of(dim) : List.of(table, dim), d.type(), v,
                f.span());
    }

    private BFormula nwdsen(Formula.Intrinsic f, Scope s) {
        TableShape shape = tableArgument(f.arguments().getFirst(), s, "NWDSEN", "6.3.10");
        if (shape == null) {
            return new BFormula.Invalid(f.span());
        }
        Value v = shape.laidOut || shape.entryShape().laidOut
                ? Value.Int.of(shape.wordsPerEntry > 0 ? shape.wordsPerEntry : shape.entryShape().wordsPerEntry) : null;
        return new BFormula.Intrinsic(NWDSEN, List.of(), new Type.Int(true, m.intPrecision), v, f.span());
    }

    private BFormula nent(Formula.Intrinsic f, Scope s) {
        TableShape shape = tableArgument(f.arguments().getFirst(), s, "NENT", "6.3.12");
        if (shape == null) {
            return new BFormula.Invalid(f.span());
        }
        long n = shape.entries();
        Type.Int t = types.signedOfSize(Machine.minSize(BigInteger.valueOf(n < 0 ? m.maxTableSize : n)));
        BFormula table = n < 0 ? starTable(f.arguments().getFirst(), s) : null;
        return new BFormula.Intrinsic(NENT, table == null ? List.of() : List.of(table), t,
                n < 0 ? null : Value.Int.of(n), f.span());
    }

    /**
     * The reference to a formal table with * dimensions, for a bounds or NENT function whose value is
     * known only at run time from the actual table (6.3.9, 6.3.12); null for any other argument.
     */
    private BFormula starTable(Formula arg, Scope s) {
        if (nameArgument(arg, s) instanceof Symbol.Table) {
            BFormula x = bindSettled(arg, s);
            return x instanceof BFormula.TableRef ? x : null;
        }
        return null;
    }

    private BFormula statusInverse(Formula.Intrinsic f, Scope s) {
        Formula arg = f.arguments().getFirst();
        Symbol sym = nameArgument(arg, s);
        Type.Status st;
        if (sym instanceof Symbol.TypeName t && t.typeKind == Symbol.TypeName.Kind.ITEM) {
            if (!(t.itemType instanceof Type.Status x)) {
                return invalid(arg.span(), "the argument of " + f.function() + " is a status formula or status type name"
                        + " (6.3.11)");
            }
            st = x;
        } else {
            BFormula x = bindSettled(arg, s);
            if (x.type().isError()) {
                return x;
            }
            if (!(x.type() instanceof Type.Status y)) {
                return invalid(arg.span(), "the argument of " + f.function() + " is a status formula or status type name"
                        + " (6.3.11)");
            }
            st = y;
        }
        String c = f.function() == FIRST ? st.list().first() : st.list().last();
        return new BFormula.Intrinsic(f.function(), List.of(), st, new Value.Status(c, st.list().rep(c)), f.span());
    }

    // ================================================================== machine parameters (1.4)

    private BFormula machineParameter(Formula.Ref r, Scope s) {
        return new MachineParameters(a, this).bind(r, s);
    }
}
