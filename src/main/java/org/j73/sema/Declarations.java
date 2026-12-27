package org.j73.sema;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.j73.ast.Decl;
import org.j73.ast.Formula;
import org.j73.ast.Name;
import org.j73.ast.Preset;
import org.j73.ast.TypeDesc;
import org.j73.lex.TokenKind;
import org.j73.sema.bound.BFormula;
import org.j73.sema.bound.BPreset;
import org.j73.source.Span;

/** Analyzes declarations (1589C 2): creates symbols, resolves types and checks the constraints. */
final class Declarations {

    /** A resolved item type description. */
    record TypeInfo(Type type, char rounding, Symbol.TypeName typeName) {}

    /**
     * Where declarations stand.
     *
     * @param block the block whose body contains them, or null
     * @param external "DEF" or "REF" within an external declaration, else null
     * @param inBlockType whether they are in the body of a block type
     * @param formals the names of the formal parameters of the subroutine whose declarations these are, or null
     * @param subroutineDeclaration whether they are the declarations of a subroutine-declaration
     */
    record Ctx(BlockShape block, String external, boolean inBlockType, Set<String> formals,
            boolean subroutineDeclaration) {

        static final Ctx TOP = new Ctx(null, null, false, null, false);

        Ctx inBlock(BlockShape b, boolean type) {
            return new Ctx(b, external, inBlockType || type, null, false);
        }

        Ctx external(String which) {
            return new Ctx(block, which, inBlockType, formals, subroutineDeclaration);
        }

        Symbol.Role role(String key) {
            return Symbol.Role.NONE;
        }
    }

    private final Analyzer a;
    private final Machine m;
    private final Formulas f;

    Declarations(Analyzer analyzer) {
        this.a = analyzer;
        this.m = analyzer.machine;
        this.f = analyzer.formulas;
    }

    // ================================================================== names

    /**
     * Declares a name in a scope; reports a name declared twice in one scope (1.3.2) and a function
     * name declared in its own body (3.2).
     */
    boolean declareName(Symbol sym, Name n, Scope s) {
        Symbol old = s.local(sym.key());
        if (old != null) {
            // @constraint 1.3.2/C1
            a.error(n.span(), n.text() + " is already declared in this scope as " + article(old.kind()) + " (1.3.2)");
            return false;
        }
        if (s.kind == Scope.Kind.SUBROUTINE && s.owner != null && s.owner.function
                && sym.key().equals(s.owner.key())) {
            // @constraint 3.2/C2
            a.error(n.span(), "the function name " + n.text() + " is not declarable within the function body (3.2)");
            return false;
        }
        s.add(sym);
        return true;
    }

    static String article(String kind) {
        return ("aeiou".indexOf(kind.charAt(0)) >= 0 ? "an " : "a ") + kind;
    }

    private Symbol.Role role(Name n, Ctx ctx, Scope s) {
        if (ctx.formals() == null || !ctx.formals().contains(n.key())) {
            return Symbol.Role.NONE;
        }
        Symbol.Subroutine sub = s.owner;
        if (sub != null) {
            for (Symbol.Subroutine.Param p : sub.outputs) {
                if (p.name.key().equals(n.key())) {
                    return Symbol.Role.OUTPUT;
                }
            }
        }
        return Symbol.Role.INPUT;
    }

    /** Records the symbol of a formal parameter in its subroutine. */
    private void bindParam(Symbol sym, Scope s) {
        Symbol.Subroutine sub = s.owner;
        if (sub == null) {
            return;
        }
        for (Symbol.Subroutine.Param p : sub.inputs) {
            if (p.name.key().equals(sym.key()) && p.symbol == null) {
                p.symbol = sym;
            }
        }
        for (Symbol.Subroutine.Param p : sub.outputs) {
            if (p.name.key().equals(sym.key()) && p.symbol == null) {
                p.symbol = sym;
            }
        }
    }

    private Symbol.Alloc alloc(Scope s, Ctx ctx, boolean explicitStatic, boolean constant) {
        if (constant || ctx.external() != null) {
            return Symbol.Alloc.STATIC;
        }
        if (ctx.block() != null) {
            return ctx.block().alloc;
        }
        if (s.kind == Scope.Kind.SUBROUTINE && !explicitStatic) {
            return Symbol.Alloc.AUTOMATIC;
        }
        return Symbol.Alloc.STATIC;
    }

    // ================================================================== declarations

    void declare(List<? extends Decl> decls, Scope s, Ctx ctx) {
        for (Decl d : decls) {
            declaration(d, s, ctx);
        }
    }

    void declaration(Decl d, Scope s, Ctx ctx) {
        a.atDeclaration(d, s);
        switch (d) {
            case Decl.Item i -> item(i, s, ctx);
            case Decl.Table t -> table(t, s, ctx);
            case Decl.Block b -> block(b, s, ctx);
            case Decl.ItemType t -> itemTypeDeclaration(t, s, ctx);
            case Decl.TableType t -> tableTypeDeclaration(t, s, ctx);
            case Decl.BlockType t -> blockTypeDeclaration(t, s, ctx);
            case Decl.StatementNames n -> statementNames(n, s, ctx);
            case Decl.Define x -> define(x, s);
            case Decl.External e -> external(e, s, ctx);
            case Decl.BlockInstance b -> blockInstance(b, s, ctx);
            case Decl.Overlay o -> a.overlays.overlay(o, s, ctx);
            case Decl.Inline i -> a.deferInline(i, s);
            case Decl.SubroutineDeclaration sd -> a.subroutineDeclaration(sd, s, ctx);
            case Decl.SubroutineDefinition sd -> {
                // handled with the body that contains it
            }
            case Decl.Null n -> {
            }
            case Decl.Group g -> declare(g.declarations(), s, ctx);
            case Decl.TableItem ti -> {
            }
        }
        if (ctx.subroutineDeclaration() && isDataDeclaration(d)) {
            for (Name n : declaredNames(d)) {
                if (ctx.formals() == null || !ctx.formals().contains(n.key())) {
                    // @constraint 3.1/C1 3.1/C2 3.2/C3 3.2/C4
                    a.error(n.span(), "a subroutine-declaration contains only declarations of its formal parameters; "
                            + n.text() + " is no formal parameter (3.1, 3.2)");
                }
            }
        }
    }

    private static boolean isDataDeclaration(Decl d) {
        return d instanceof Decl.Item || d instanceof Decl.Table || d instanceof Decl.Block
                || d instanceof Decl.StatementNames || d instanceof Decl.SubroutineDeclaration
                || d instanceof Decl.ItemType || d instanceof Decl.TableType || d instanceof Decl.BlockType;
    }

    static List<Name> declaredNames(Decl d) {
        return switch (d) {
            case Decl.Item i -> List.of(i.name());
            case Decl.Table t -> List.of(t.name());
            case Decl.Block b -> List.of(b.name());
            case Decl.ItemType t -> List.of(t.name());
            case Decl.TableType t -> List.of(t.name());
            case Decl.BlockType t -> List.of(t.name());
            case Decl.StatementNames n -> n.names();
            case Decl.SubroutineDeclaration sd -> List.of(sd.heading().name());
            case Decl.Group g -> g.declarations().stream().flatMap(x -> declaredNames(x).stream()).toList();
            default -> List.of();
        };
    }

    // ================================================================== defines (2.4)

    /** The define-names each define-string calls, by scope and define-name. */
    private final java.util.Map<Scope, java.util.Map<String, Set<String>>> defineCalls = new java.util.HashMap<>();

    private void define(Decl.Define x, Scope s) {
        Symbol.Define sym = new Symbol.Define(x.name().text(), x.name());
        declareName(sym, x.name(), s);
        java.util.Map<String, Set<String>> calls = defineCalls.computeIfAbsent(s, k -> new java.util.HashMap<>());
        calls.put(sym.key(), wordsOf(x.body()));
        // a define-string that calls itself, directly or through definitions of the same scope, is
        // circular in every call of the definition (2.4)
        if (reaches(sym.key(), sym.key(), calls, new HashSet<>())) {
            // @constraint 2.4/C2
            a.error(x.name().span(), "the define-declaration of " + x.name().text() + " is circular: its define-string"
                    + " calls " + x.name().text() + " (2.4)");
        }
    }

    private static boolean reaches(String from, String target, java.util.Map<String, Set<String>> calls,
            Set<String> seen) {
        for (String c : calls.getOrDefault(from, Set.of())) {
            if (c.equals(target)) {
                return true;
            }
            if (seen.add(c) && reaches(c, target, calls, seen)) {
                return true;
            }
        }
        return false;
    }

    /** The names in a define-string outside character literals and comments (8.1, 8.2.1). */
    private static Set<String> wordsOf(String body) {
        Set<String> words = new HashSet<>();
        int i = 0;
        while (i < body.length()) {
            char c = body.charAt(i);
            if (c == '\'' || c == '"' || c == '%') {
                int end = body.indexOf(c, i + 1);
                i = end < 0 ? body.length() : end + 1;
                continue;
            }
            if (c == '!' && i + 1 < body.length()) {
                i += 2;
                continue;
            }
            if (org.j73.lex.Names.isLetter(c) || c == '$') {
                int j = i + 1;
                while (j < body.length() && org.j73.lex.Names.isNamePart(body.charAt(j))) {
                    j++;
                }
                if (j - i >= 2) {
                    words.add(org.j73.lex.Names.key(body.substring(i, j)));
                }
                i = j;
                continue;
            }
            if (Character.isDigit(c)) {
                int j = i + 1;
                while (j < body.length() && (org.j73.lex.Names.isNamePart(body.charAt(j)))) {
                    j++;
                }
                i = j;
                continue;
            }
            i++;
        }
        return words;
    }

    // ================================================================== items (2.1.1, 2.1.3)

    private void item(Decl.Item d, Scope s, Ctx ctx) {
        Symbol.Item sym = new Symbol.Item(d.name().text(), d.name());
        sym.node = d;
        sym.constant = d.constant();
        sym.explicitStatic = d.isStatic();
        sym.preset = d.preset() != null;
        sym.block = ctx.block();
        sym.role = role(d.name(), ctx, s);
        sym.alloc = alloc(s, ctx, d.isStatic(), d.constant());
        sym.def = "DEF".equals(ctx.external());
        sym.ref = "REF".equals(ctx.external());
        TypeInfo t = itemType(d.type(), s);
        if (t != null) {
            sym.type = t.type();
            sym.rounding = t.rounding();
            sym.typeName = t.typeName();
        }
        dataChecks(sym, d.name(), d.isStatic(), d.preset() != null, s, ctx, "item", "2.1.1");
        if (ctx.block() != null) {
            ctx.block().components.add(sym);
        }
        if (declareName(sym, d.name(), s)) {
            bindParam(sym, s);
            a.checkExternalAgreement(sym, d.name(), s);
        }
        if (sym.type instanceof Type.Status st) {
            s.addStatusType(st);
        }
        if (d.preset() != null) {
            BFormula b = presetValue(d.preset(), sym.type, sym.rounding, s);
            sym.presetValue = b;
            if (sym.constant && !(sym.type instanceof Type.Pointer) && b.value() != null) {
                sym.value = b.value();
                if (sym.type instanceof Type.Fixed ft && b.value() instanceof Value.Real v) {
                    // a value of another fixed type may have more fraction bits than the constant (2.1.1.3)
                    sym.value = new Value.Real(Machine.roundFixed(v.value(), f.fixedFraction(ft), sym.rounding));
                }
            }
        }
    }

    /**
     * The constraints common to item, table and block declarations: allocation specifiers and
     * presets of formal parameters, blocks, automatic data and external declarations.
     */
    private void dataChecks(Symbol.Data sym, Name n, boolean explicitStatic, boolean preset, Scope s, Ctx ctx,
            String what, String section) {
        if (ctx.block() != null && explicitStatic) {
            // @constraint 2.1.1/C3 2.1.2/C3 2.1.4/C3
            a.error(n.span(), "a declaration within a block must not contain STATIC (" + section + ", 2.1.4)");
        }
        if (sym.formal()) {
            if (explicitStatic || preset) {
                // @constraint 2.1.1/C2 2.1.2/C2 2.1.2.3/C2 2.1.2.4/C10 2.1.4/C4 3.3/C4
                a.error(n.span(), "the declaration of the formal parameter " + n.text() + " must not contain "
                        + (explicitStatic ? "STATIC" : "a preset") + " (" + section + ", 3.3)");
            }
            if (sym.constant) {
                // @constraint 3.3/C8
                a.error(n.span(), "a formal parameter cannot be declared CONSTANT (3.3)");
            }
            if (ctx.external() != null) {
                // @constraint 2.5/C1 3.3/C5
                a.error(n.span(), "a formal parameter cannot be declared external (2.5, 3.3)");
            }
        } else if (preset && sym.alloc == Symbol.Alloc.AUTOMATIC) {
            if (ctx.block() != null) {
                // @constraint 2.1.4/C1
                a.error(n.span(), "only blocks with STATIC allocation may contain declarations with presets (2.1.4)");
            } else {
                // @constraint 2.1.1/C1 2.1.2/C1 2.1.2.3/C1 2.1.2.4/C9
                a.error(n.span(), "only " + what + "s with STATIC allocation may contain a preset; " + n.text()
                        + " is automatic (" + section + ", 2.1.5)");
            }
        }
        if (sym.constant && ctx.block() == null) {
            if ("DEF".equals(ctx.external())) {
                // @constraint 2.5.1/C3 2.5.1/C4
                a.error(n.span(), "the data-declaration in a DEF specification cannot be a constant-declaration (2.5.1)");
            } else if ("REF".equals(ctx.external())) {
                // @constraint 2.5.2/C5 2.5.2/C6
                a.error(n.span(), "the data-declaration in a REF specification cannot be a constant-declaration (2.5.2)");
            }
        }
        if ("REF".equals(ctx.external()) && preset && ctx.block() == null && !(sym instanceof Symbol.Block)) {
            // @constraint 2.5.2/C3
            a.error(n.span(), "presets are illegal in the item and table declarations of a REF specification (2.5.2)");
        }
        if (ctx.inBlockType()) {
            if (preset) {
                // @constraint 2.2/C1
                a.error(n.span(), "a type declaration must not contain a preset (2.2)");
            }
            if (sym.constant) {
                // @constraint 2.2/C2
                a.error(n.span(), "the body of a block type cannot contain constant-declarations (2.2)");
            }
        }
    }

    /** The bound value of an item-preset: a compile-time formula or a LOC function (2.1.6). */
    BFormula presetValue(Formula value, Type type, char rounding, Scope s) {
        if (value instanceof Formula.Intrinsic i && i.function() == TokenKind.LOC) {
            BFormula b = f.bind(value, s);
            if (b instanceof BFormula.Intrinsic loc && !loc.arguments().isEmpty()) {
                checkLocPreset(loc.arguments().getFirst(), value.span());
            }
            return f.coerce(b, type, rounding, Formulas.Site.PRESET, s);
        }
        // @constraint 2.1.6/C1
        BFormula b = f.coerce(f.bind(value, s), type, rounding, Formulas.Site.PRESET, s);
        f.requireCompileTime(b, "a preset value");
        return b;
    }

    private void checkLocPreset(BFormula arg, Span span) {
        Symbol.Data data = switch (arg) {
            case BFormula.ItemRef i -> i.item();
            case BFormula.TableRef t -> t.table();
            case BFormula.TableItemRef t -> t.item().table;
            case BFormula.BlockRef b -> b.block();
            default -> null;
        };
        if (data != null && data.alloc == Symbol.Alloc.AUTOMATIC) {
            // @constraint 2.1.6/C7
            a.error(span, "the argument of a LOC function used as a preset must not have automatic allocation (2.1.6)");
        }
        List<BFormula> sub = switch (arg) {
            case BFormula.TableRef t -> t.subscript();
            case BFormula.TableItemRef t -> t.subscript();
            default -> null;
        };
        if (sub != null && sub.stream().anyMatch(x -> x.value() == null)) {
            // @constraint 2.1.6/C7
            a.error(span, "the indices of a LOC function used as a preset must be constant indices (2.1.6)");
        }
    }

    // ================================================================== item types (2.1.1.x)

    /** Resolves an item-type-description (2.1.1); null after an error. */
    TypeInfo itemType(TypeDesc d, Scope s) {
        return switch (d) {
            case TypeDesc.IntegerType t -> {
                int size = m.intPrecision;
                if (t.size() != null) {
                    Integer v = f.compileTimeInt(t.size(), s, "the integer-size");
                    if (v == null) {
                        yield null;
                    }
                    if (v <= 0) {
                        // @constraint 2.1.1.1/C2
                        a.error(t.size().span(), "the integer-size must be greater than zero (2.1.1.1)");
                        yield null;
                    }
                    if (v > m.maxIntSize) {
                        // @constraint 2.1.1.1/C1
                        a.error(t.size().span(), "the integer-size " + v + " exceeds MAXINTSIZE = " + m.maxIntSize
                                + " (2.1.1.1)");
                        yield null;
                    }
                    size = v;
                }
                yield new TypeInfo(new Type.Int(t.signed(), size), t.rounding(), null);
            }
            case TypeDesc.FloatingType t -> {
                int p = m.floatPrecision;
                if (t.precision() != null) {
                    Integer v = f.compileTimeInt(t.precision(), s, "the precision");
                    if (v == null) {
                        yield null;
                    }
                    if (v <= 0) {
                        // @constraint 2.1.1.2/C2
                        a.error(t.precision().span(), "the precision must be greater than zero (2.1.1.2)");
                        yield null;
                    }
                    if (v > m.maxFloatPrecision) {
                        // @constraint 2.1.1.2/C1
                        a.error(t.precision().span(), "the precision " + v + " exceeds MAXFLOATPRECISION = "
                                + m.maxFloatPrecision + " (2.1.1.2)");
                        yield null;
                    }
                    p = v;
                }
                yield new TypeInfo(new Type.Float(p), t.rounding(), null);
            }
            case TypeDesc.FixedType t -> {
                Integer scale = f.compileTimeInt(t.scale(), s, "the scale-specifier");
                if (scale == null) {
                    yield null;
                }
                if (scale < -127 || scale > 127) {
                    // @constraint 2.1.1.3/C2
                    a.error(t.scale().span(), "the scale-specifier must lie in the range -127 through +127 (2.1.1.3)");
                    yield null;
                }
                int fraction = m.fixedPrecision - scale;
                if (t.fraction() != null) {
                    Integer v = f.compileTimeInt(t.fraction(), s, "the fraction-specifier");
                    if (v == null) {
                        yield null;
                    }
                    fraction = v;
                }
                if (scale + fraction <= 0 || scale + fraction > m.maxFixedPrecision) {
                    // @constraint 2.1.1.3/C1
                    a.error(t.span(), "the sum of scale and fraction (" + (scale + fraction) + ") must be greater than"
                            + " zero and not exceed MAXFIXEDPRECISION = " + m.maxFixedPrecision + " (2.1.1.3)");
                    yield null;
                }
                yield new TypeInfo(new Type.Fixed(scale, fraction), t.rounding(), null);
            }
            case TypeDesc.BitType t -> {
                int size = 1;
                if (t.size() != null) {
                    Integer v = f.compileTimeInt(t.size(), s, "the bit-size");
                    if (v == null) {
                        yield null;
                    }
                    if (v < 1 || v > m.maxBits) {
                        // @constraint 2.1.1.4/C1 2.1.1.4/C2
                        a.error(t.size().span(), "the bit-size must be at least one and at most MAXBITS = " + m.maxBits
                                + " (2.1.1.4)");
                        yield null;
                    }
                    size = v;
                }
                yield new TypeInfo(new Type.Bit(size), ' ', null);
            }
            case TypeDesc.CharacterType t -> {
                int size = 1;
                if (t.size() != null) {
                    Integer v = f.compileTimeInt(t.size(), s, "the character-size");
                    if (v == null) {
                        yield null;
                    }
                    if (v < 1 || v > m.maxBytes) {
                        // @constraint 2.1.1.5/C1 2.1.1.5/C2
                        a.error(t.size().span(), "the character-size must be at least one and at most MAXBYTES = "
                                + m.maxBytes + " (2.1.1.5)");
                        yield null;
                    }
                    size = v;
                }
                yield new TypeInfo(new Type.Char(size), ' ', null);
            }
            case TypeDesc.StatusType t -> {
                Type.Status st = statusType(t, s);
                yield st == null ? null : new TypeInfo(st, ' ', null);
            }
            case TypeDesc.PointerType t -> new TypeInfo(new Type.Pointer(t.typeName() == null ? null
                    : new PointerTarget(t.typeName(), s)), ' ', null);
            case TypeDesc.TypeName t -> {
                Symbol sym = s.lookup(t.name().key());
                if (sym == null) {
                    // @constraint 2.0/C1
                    a.error(t.span(), t.name().text() + " is not declared (2.0)");
                    yield null;
                }
                a.noteUse(sym, t.name());
                if (!(sym instanceof Symbol.TypeName tn) || tn.typeKind != Symbol.TypeName.Kind.ITEM) {
                    // @constraint 2.1.1.1/C3 2.1.1.2/C3 2.1.1.3/C3 2.1.1.4/C3 2.1.1.5/C3 2.1.1.6/C5 2.1.1.7/C1
                    a.error(t.span(), t.name().text() + " is " + article(sym.kind()) + ", not an item type name (2.1.1,"
                            + " 2.2)");
                    yield null;
                }
                yield new TypeInfo(tn.itemType, tn.rounding, tn);
            }
        };
    }

    /** The type of {@code (* type *)}: an item type, or a table type name (7.0). */
    TypeInfo conversionType(TypeDesc d, Scope s) {
        if (d instanceof TypeDesc.TypeName t && s.lookup(t.name().key()) instanceof Symbol.TypeName tn) {
            a.noteUse(tn, t.name());
            return switch (tn.typeKind) {
                case ITEM -> new TypeInfo(tn.itemType, tn.rounding, tn);
                case TABLE -> new TypeInfo(new Type.Table(tn.table), ' ', tn);
                case BLOCK -> {
                    a.error(t.span(), "a block type cannot be the target of a conversion (7.0)");
                    yield null;
                }
            };
        }
        return itemType(d, s);
    }

    /** A status-item-description (2.1.1.6). */
    private Type.Status statusType(TypeDesc.StatusType t, Scope s) {
        List<String> constants = new ArrayList<>();
        List<Long> reps = new ArrayList<>();
        boolean defaultRep = true;
        boolean ok = true;
        for (TypeDesc.StatusSublist sub : t.sublists()) {
            long next = 0;
            if (sub.index() != null) {
                defaultRep = false;
                BigInteger v = f.compileTimeInteger(sub.index(), s, "the status-list-index");
                if (v == null) {
                    return null;
                }
                next = v.longValue();
            }
            for (Formula.StatusConstant c : sub.constants()) {
                if (constants.contains(c.status())) {
                    // @constraint 2.1.1.6/C1
                    a.error(c.span(), "the status constant V(" + c.status() + ") occurs twice in the status list"
                            + " (2.1.1.6)");
                    ok = false;
                }
                if (reps.contains(next)) {
                    // @constraint 2.1.1.6/C2
                    a.error(c.span(), "V(" + c.status() + ") receives the representation " + next + ", which another"
                            + " status constant of the list already has (2.1.1.6)");
                    ok = false;
                }
                constants.add(c.status());
                reps.add(next);
                next++;
            }
        }
        if (!ok) {
            return null;
        }
        StatusList list = new StatusList(constants, reps, defaultRep);
        long limitMax = Machine.maxInt(m.bitsInWord - 1).longValue();
        long limitMin = Machine.minInt(m.bitsInWord - 1).longValue();
        if (list.maxRep() > limitMax || list.minRep() < limitMin) {
            // @constraint 2.1.1.6/C4
            a.error(t.span(), "a status representation lies outside MININT(BITSINWORD-1) .. MAXINT(BITSINWORD-1) ("
                    + limitMin + " .. " + limitMax + ") (2.1.1.6)");
            return null;
        }
        int min = Math.max(1, Math.max(Machine.minSize(BigInteger.valueOf(list.maxRep())),
                Machine.minSize(BigInteger.valueOf(list.minRep()))));
        int size = min;
        if (t.size() != null) {
            Integer v = f.compileTimeInt(t.size(), s, "the status-size");
            if (v == null) {
                return null;
            }
            if (v < min || v > m.maxIntSize) {
                // @constraint 2.1.1.6/C3
                a.error(t.size().span(), "the status-size must be at least " + min + " (the minimum for the"
                        + " representations) and at most MAXINTSIZE = " + m.maxIntSize + " (2.1.1.6)");
                return null;
            }
            size = v;
        }
        return new Type.Status(list, size);
    }

    // ================================================================== tables (2.1.2)

    private void table(Decl.Table d, Scope s, Ctx ctx) {
        Symbol.Table sym = new Symbol.Table(d.name().text(), d.name());
        TableShape shape = new TableShape(d.name().text(), false);
        sym.shape = shape;
        sym.node = d;
        sym.constant = d.constant();
        sym.explicitStatic = d.isStatic();
        sym.block = ctx.block();
        sym.role = role(d.name(), ctx, s);
        sym.alloc = alloc(s, ctx, d.isStatic(), d.constant());
        sym.def = "DEF".equals(ctx.external());
        sym.ref = "REF".equals(ctx.external());
        dimensions(d.dimensions(), shape, s, sym.formal());
        boolean declared = declareName(sym, d.name(), s);
        if (declared) {
            bindParam(sym, s);
        }
        if (ctx.block() != null) {
            ctx.block().components.add(sym);
        }
        Preset entryPreset = description(d.description(), shape, s, ctx, sym, false);
        if (declared) {
            // only now is the entry known, which the agreement of DEF and REF compares (2.5.1)
            a.checkExternalAgreement(sym, d.name(), s);
        }
        boolean hasPreset = entryPreset != null || shape.items.stream().anyMatch(i -> i.node != null
                && i.node.preset() != null);
        sym.preset = hasPreset;
        dataChecks(sym, d.name(), d.isStatic(), hasPreset, s, ctx, "table", "2.1.2");
        a.layout.table(shape, d.span());
        if (entryPreset != null) {
            sym.presetValue = tablePreset(entryPreset, shape, s);
            if (ctx.block() == null) {
                a.presetOverlaps.data(sym);
            }
        }
        for (Symbol.TableItem item : shape.items) {
            if (item.table == sym && item.node != null && item.node.preset() != null) {
                item.presetValue = itemPreset(item, shape, s);
            }
        }
        checkSpecifiedPresetOverlap(shape, entryPreset != null);
    }

    /** A dimension-list (2.1.2.1). */
    void dimensions(List<Decl.Dimension> ds, TableShape shape, Scope s, boolean formal) {
        if (ds.size() > 7) {
            // @constraint 2.1.2.1/C4
            a.error(ds.get(7).span(), "a table has at most seven dimensions (2.1.2.1)");
        }
        boolean anyStar = ds.stream().anyMatch(d -> d.upper() == null);
        if (anyStar && formal && ds.stream().anyMatch(d -> d.upper() != null)) {
            // @constraint 2.1.2.1/C6
            a.error(ds.getFirst().span(), "if any dimension of a formal table parameter is *, all must be * (2.1.2.1)");
        }
        for (Decl.Dimension d : ds) {
            if (d.upper() == null) {
                if (!formal) {
                    // @constraint 2.1.2.1/C5
                    a.error(d.span(), "a * dimension may appear only in the declaration of a formal table parameter"
                            + " (2.1.2.1)");
                }
                Type t = a.types.signedOfSize(Machine.minSize(BigInteger.valueOf(m.maxTableSize)));
                shape.dims.add(new Dim(Value.Int.of(0), null, t, true));
                continue;
            }
            Dim dim = dimension(d, s);
            shape.dims.add(dim == null ? new Dim(Value.Int.of(0), Value.Int.of(0), Type.ERROR, false) : dim);
        }
    }

    private Dim dimension(Decl.Dimension d, Scope s) {
        BFormula up = f.bind(d.upper(), s);
        BFormula lo = d.lower() == null ? null : f.bind(d.lower(), s);
        // status constants take the type of the other bound if that is determined independently (7.0 (8))
        if (lo != null && Formulas.ambiguousStatus(lo) && Formulas.ambiguousStatus(up)) {
            BFormula ls = trySettle(lo, s);
            BFormula us = trySettle(up, s);
            if (ls == null && us == null) {
                // @constraint 2.1.2.1/C8
                a.error(d.span(), "both bounds are status constants that belong to more than one status type; one must"
                        + " be disambiguated with a status conversion (2.1.2.1)");
                return null;
            }
            if (ls != null) {
                lo = ls;
                up = f.coerce(up, lo.type(), ' ', Formulas.Site.BOUND, s);
            } else {
                up = us;
                lo = f.coerce(lo, up.type(), ' ', Formulas.Site.BOUND, s);
            }
        } else if (lo != null && Formulas.ambiguousStatus(lo) && up.type() instanceof Type.Status) {
            lo = f.coerce(lo, up.type(), ' ', Formulas.Site.BOUND, s);
        } else if (lo != null && Formulas.ambiguousStatus(up) && lo.type() instanceof Type.Status) {
            up = f.coerce(up, lo.type(), ' ', Formulas.Site.BOUND, s);
        }
        up = f.settle(up, s);
        if (lo != null) {
            lo = f.settle(lo, s);
        }
        if (up.type().isError() || (lo != null && lo.type().isError())) {
            return null;
        }
        if (up.type() instanceof Type.Int) {
            if (lo != null && !(lo.type() instanceof Type.Int)) {
                // @constraint 2.1.2.1/C3
                a.error(d.span(), "the bounds must both be integer formulas or both status formulas of the same type"
                        + " (2.1.2.1)");
                return null;
            }
            if (!f.requireCompileTime(up, "a bound") || (lo != null && !f.requireCompileTime(lo, "a bound"))) {
                return null;
            }
            BigInteger u = up.value().asInteger();
            BigInteger l = lo == null ? BigInteger.ZERO : lo.value().asInteger();
            if (l.compareTo(u) > 0) {
                // @constraint 2.1.2.1/C2
                a.error(d.span(), "the lower bound " + l + " is greater than the upper bound " + u + " (2.1.2.1)");
                return null;
            }
            BigInteger maxbound = u.abs().max(l.abs());
            Type t = a.types.signedOfSize(Machine.minSize(u.abs().compareTo(l.abs()) >= 0 ? u : l));
            if (maxbound.bitLength() > 62) {
                a.error(d.span(), "the bound is too large");
                return null;
            }
            return new Dim(new Value.Int(l), new Value.Int(u), t, false);
        }
        if (up.type() instanceof Type.Status st) {
            if (!st.list().defaultRepresentation()) {
                // @constraint 2.1.2.1/C1
                a.error(d.span(), "only status types with default representation may be used in dimensions (2.1.2.1)");
                return null;
            }
            if (lo != null && !(lo.type() instanceof Type.Status lt && a.types.equivalent(lt, st))) {
                // @constraint 2.1.2.1/C3
                a.error(d.span(), "the bounds must both be status formulas of the same type or both integer formulas"
                        + " (2.1.2.1)");
                return null;
            }
            if (!f.requireCompileTime(up, "a bound") || (lo != null && !f.requireCompileTime(lo, "a bound"))) {
                return null;
            }
            Value l = lo == null ? new Value.Status(st.list().first(), st.list().rep(st.list().first())) : lo.value();
            if (Dim.ordinal(l) > Dim.ordinal(up.value())) {
                // @constraint 2.1.2.1/C2
                a.error(d.span(), "the lower bound " + l + " is greater than the upper bound " + up.value() + " (2.1.2.1)");
                return null;
            }
            return new Dim(l, up.value(), st, false);
        }
        a.error(d.upper().span(), "a bound is a compile-time integer or status formula; this one has type " + up.type()
                + " (2.1.2.1)");
        return null;
    }

    private BFormula trySettle(BFormula b, Scope s) {
        List<Type.Status> c = s.statusTypesWith(((Type.StatusConstant) b.type()).constant());
        return c.size() == 1 ? f.coerce(b, c.getFirst(), ' ', Formulas.Site.BOUND, s) : null;
    }

    /**
     * A table-description or table-type-specifier after the dimension list. Declares the items of
     * the entry and returns the entry preset, if any.
     */
    private Preset description(Decl.TableDescription desc, TableShape shape, Scope s, Ctx ctx, Symbol.Table table,
            boolean typeDecl) {
        if (desc.structure() != null) {
            Decl.Structure st = desc.structure();
            if (st.parallel()) {
                shape.structure = TableShape.Structure.PARALLEL;
            } else {
                shape.structure = TableShape.Structure.TIGHT;
                if (st.bitsPerEntry() != null) {
                    if (st.bitsPerEntry() instanceof Formula.Conversion c && c.type() == null
                            && (c.letter() == 'S' || c.letter() == 'U')
                            || st.bitsPerEntry() instanceof Formula.Conversion c2 && c2.type() instanceof TypeDesc.IntegerType) {
                        // @constraint 2.1.2.2/C2
                        a.error(st.bitsPerEntry().span(), "the bits-per-entry must not be an integer conversion"
                                + " (2.1.2.2)");
                    } else {
                        Integer v = f.compileTimeInt(st.bitsPerEntry(), s, "the bits-per-entry");
                        if (v != null) {
                            shape.bitsPerEntry = v;
                            shape.explicitBitsPerEntry = true;
                        }
                    }
                }
            }
        }
        if (desc.like() != null) {
            Symbol sym = s.lookup(desc.like().key());
            if (sym instanceof Symbol.TypeName tn && tn.typeKind == Symbol.TypeName.Kind.TABLE) {
                a.noteUse(sym, desc.like());
                shape.like = tn.table;
                shape.items.addAll(tn.table.entryItems());
                if (shape.dimensioned() && tn.table.dimensioned()) {
                    // @constraint 2.2/C3
                    a.error(desc.span(), "a table type specifier must not both contain a dimension list and reference a"
                            + " dimensioned table type (2.2)");
                } else if (!shape.dimensioned()) {
                    shape.dims.addAll(tn.table.dims);
                }
            } else {
                // @constraint 2.2/C8
                a.error(desc.like().span(), desc.like().text() + (sym == null ? " is not declared" : " is not a table"
                        + " type name") + " (2.2)");
            }
        }
        Preset preset = null;
        switch (desc.entry()) {
            case Decl.OrdinaryEntry e -> {
                shape.packing = e.packing();
                preset = e.preset();
                if (e.body() == null && e.type() instanceof TypeDesc.TypeName tn
                        && s.lookup(tn.name().key()) instanceof Symbol.TypeName type
                        && type.typeKind == Symbol.TypeName.Kind.TABLE) {
                    a.noteUse(type, tn.name());
                    describedByType(shape, type, desc, table, typeDecl, e);
                } else if (e.body() == null) {
                    TypeInfo t = itemType(e.type(), s);
                    if (t != null) {
                        shape.entryType = t.type();
                        shape.entryRounding = t.rounding();
                        if (t.type() instanceof Type.Status st) {
                            s.addStatusType(st);
                        }
                    } else {
                        shape.entryType = Type.ERROR;
                    }
                } else {
                    for (Decl item : e.body()) {
                        if (item instanceof Decl.TableItem ti) {
                            tableItem(ti, shape, table, s, false);
                            if (e.preset() != null && ti.preset() != null) {
                                // @constraint 2.1.2.3/C3
                                a.error(ti.span(), "a table preset precedes the table body, so the table item"
                                        + " declarations cannot contain presets (2.1.2.3)");
                            }
                        }
                    }
                    if (e.body().stream().noneMatch(x -> x instanceof Decl.TableItem)) {
                        // @constraint 2.1.2.3/C5
                        a.error(e.span(), "an ordinary table body must contain at least one table item declaration"
                                + " (2.1.2.3)");
                    }
                }
                if (typeDecl && hasAnyPreset(e.preset(), e.body())) {
                    // @constraint 2.1.2.3/C4 2.2/C1
                    a.error(e.span(), "an entry specifier in a table type declaration must not contain a table preset"
                            + " (2.1.2.3, 2.2)");
                }
            }
            case Decl.SpecifiedEntry e -> {
                shape.specified = true;
                shape.variable = e.variable();
                preset = e.preset();
                if (e.variable()) {
                    if (e.body() == null || e.preset() != null || desc.structure() != null
                            || (e.body() != null && e.body().stream().anyMatch(x -> x instanceof Decl.TableItem ti
                            && ti.preset() != null))) {
                        // @constraint 2.1.2.4/C19
                        a.error(e.span(), "a variable-length-entry specified table must contain a specified table body"
                                + " and cannot contain table presets or structure specifiers (2.1.2.4)");
                    }
                } else if (shape.tight()) {
                    if (e.wordsPerEntry() != null) {
                        // @constraint 2.1.2.4/C1
                        a.error(e.wordsPerEntry().span(), "the entry-size must be omitted on tightly structured tables"
                                + " (2.1.2.4)");
                    }
                } else if (e.wordsPerEntry() == null) {
                    // @constraint 2.1.2.4/C1
                    a.error(e.span(), "the entry-size must be present in a specified table that is not tightly structured"
                            + " (2.1.2.4)");
                } else {
                    Integer v = f.compileTimeInt(e.wordsPerEntry(), s, "the entry-size");
                    if (v != null) {
                        if (v <= 0 || v > m.maxBits / m.bitsInWord) {
                            // @constraint 2.1.2.4/C2
                            a.error(e.wordsPerEntry().span(), "the entry-size must be greater than zero and at most"
                                    + " MAXBITS/BITSINWORD = " + (m.maxBits / m.bitsInWord) + " (2.1.2.4)");
                        } else {
                            shape.entrySize = v;
                        }
                    }
                }
                if (e.body() == null) {
                    TypeInfo t = itemType(e.type(), s);
                    shape.entryType = t == null ? Type.ERROR : t.type();
                    shape.entryRounding = t == null ? ' ' : t.rounding();
                    if (e.location() != null) {
                        int[] loc = location(e.location(), s);
                        shape.entryStarBit = e.location().startingBit() == null;
                        shape.entryBit = loc[0];
                        shape.entryWord = loc[1];
                    }
                } else {
                    for (Decl item : e.body()) {
                        if (item instanceof Decl.TableItem ti) {
                            tableItem(ti, shape, table, s, true);
                            if (e.preset() != null && ti.preset() != null) {
                                // @constraint 2.1.2.4/C11
                                a.error(ti.span(), "a table preset precedes the table body, so the table item"
                                        + " declarations cannot contain presets (2.1.2.4)");
                            }
                        }
                    }
                    if (e.body().stream().noneMatch(x -> x instanceof Decl.TableItem)) {
                        // @constraint 2.1.2.4/C14
                        a.error(e.span(), "a specified table body must contain at least one table item declaration"
                                + " (2.1.2.4)");
                    }
                }
                if (typeDecl && hasAnyPreset(e.preset(), e.body())) {
                    // @constraint 2.1.2.4/C13 2.2/C1
                    a.error(e.span(), "an entry specifier in a table type declaration must not contain a table preset"
                            + " (2.1.2.4, 2.2)");
                }
            }
        }
        if (desc.structure() != null && !shape.dimensioned()) {
            // @constraint 2.1.2/C5
            a.error(desc.structure().span(), "a structure specifier in an undimensioned table is prohibited (2.1.2)");
            shape.structure = TableShape.Structure.SERIAL;
        }
        shape.order = a.directives.orderIn(desc.entry().span(), desc.entry() instanceof Decl.OrdinaryEntry o
                && o.body() != null ? o.body() : List.of());
        return preset;
    }

    private static boolean hasAnyPreset(Preset preset, List<Decl> body) {
        return preset != null || (body != null && body.stream().anyMatch(x -> x instanceof Decl.TableItem t
                && t.preset() != null));
    }

    private void describedByType(TableShape shape, Symbol.TypeName type, Decl.TableDescription desc,
            Symbol.Table table, boolean typeDecl, Decl.OrdinaryEntry e) {
        TableShape t = type.table;
        shape.describedBy = t;
        if (table != null) {
            table.typeName = type;
        }
        if (shape.dimensioned() && t.dimensioned()) {
            if (typeDecl) {
                // @constraint 2.2/C3
                a.error(desc.span(), "a table type specifier must not both contain a dimension list and reference a"
                        + " dimensioned table type (2.2)");
            } else {
                // @constraint 2.1.2/C4
                a.error(desc.span(), "the table has a dimension list, so its table type " + type.name() + " must not be"
                        + " dimensioned (2.1.2)");
            }
        }
        if (!shape.dimensioned() && t.dimensioned()) {
            shape.dims.addAll(t.dims);
            shape.structure = t.structure;
            shape.bitsPerEntry = t.bitsPerEntry;
        }
        if (e.packing() != ' ') {
            a.error(e.span(), "a packing specifier cannot precede a table type name (2.1.2)");
        }
    }

    /** {@code POS ( starting-bit , starting-word )} as {bit, word}; bit -1 for {@code *}. */
    private int[] location(Decl.Location loc, Scope s) {
        int bit = -1;
        if (loc.startingBit() != null) {
            Integer v = f.compileTimeInt(loc.startingBit(), s, "the starting-bit");
            bit = v == null ? 0 : v;
        }
        Integer w = f.compileTimeInt(loc.startingWord(), s, "the starting-word");
        return new int[] {bit, w == null ? 0 : w};
    }

    private Symbol.TableItem tableItem(Decl.TableItem d, TableShape owner, Symbol.Table table, Scope s,
            boolean specified) {
        Symbol.TableItem sym = new Symbol.TableItem(d.name().text(), d.name());
        sym.node = d;
        sym.owner = owner;
        sym.table = table;
        sym.packing = d.packing();
        TypeInfo t = itemType(d.type(), s);
        if (t != null) {
            sym.type = t.type();
            sym.rounding = t.rounding();
            sym.typeName = t.typeName();
        }
        if (specified && d.location() != null) {
            int[] loc = location(d.location(), s);
            sym.starBit = d.location().startingBit() == null;
            sym.bit = loc[0];
            sym.word = loc[1];
        }
        owner.items.add(sym);
        if (declareName(sym, d.name(), s) && sym.type instanceof Type.Status st) {
            s.addStatusType(st);
        }
        return sym;
    }

    // ================================================================== presets (2.1.6)

    /** The preset of a table entry: values for the items of each entry in turn. */
    private BPreset tablePreset(Preset p, TableShape shape, Scope s) {
        List<Type> slots = new ArrayList<>();
        List<Character> roundings = new ArrayList<>();
        List<Long> widths = new ArrayList<>();
        TableShape e = shape.entryShape();
        if (e.entryType != null) {
            slots.add(e.entryType);
            roundings.add(e.entryRounding);
            widths.add(a.types.entryWidth(shape));
        } else {
            for (Symbol.TableItem i : e.items) {
                slots.add(i.type);
                roundings.add(i.rounding);
                widths.add(a.types.itemWidth(i));
            }
        }
        return presetList(p, slots, roundings, widths, shape, s);
    }

    /** The preset of one item of a table: a value for the item in each entry. */
    private BPreset itemPreset(Symbol.TableItem item, TableShape shape, Scope s) {
        return presetList(item.node.preset(), List.of(item.type), List.of(item.rounding),
                List.of(a.types.itemWidth(item)), shape, s);
    }

    private BPreset presetList(Preset p, List<Type> slots, List<Character> roundings, List<Long> widths,
            TableShape shape, Scope s) {
        PresetWalk w = new PresetWalk(slots, roundings, widths, shape, s);
        List<BPreset.Option> options = new ArrayList<>();
        for (Preset.Option o : p.options()) {
            options.add(w.option(o));
        }
        long entries = shape.entries();
        if (entries >= 0 && slots.size() > 0 && w.maxPosition > entries * slots.size()) {
            // @constraint 2.1.6/C2
            a.error(p.span(), "the table preset has more values than the table has " + (slots.size() == 1 ? "entries"
                    : "items in its entries") + " (2.1.6)");
        }
        return new BPreset(options);
    }

    /** Walks a table preset, giving each value the type of the item it initializes. */
    private final class PresetWalk {
        final List<Type> slots;
        final List<Character> roundings;
        final List<Long> widths;
        final TableShape shape;
        final Scope s;
        long position;
        long maxPosition;
        final Set<Long> positioned = new HashSet<>();

        PresetWalk(List<Type> slots, List<Character> roundings, List<Long> widths, TableShape shape, Scope s) {
            this.slots = slots;
            this.roundings = roundings;
            this.widths = widths;
            this.shape = shape;
            this.s = s;
        }

        BPreset.Option option(Preset.Option o) {
            switch (o) {
                case Preset.Omitted x -> {
                    advance(x.span());
                    return new BPreset.Omitted();
                }
                case Preset.Value v -> {
                    int slot = slots.isEmpty() ? 0 : (int) (position % slots.size());
                    Type t = slots.isEmpty() ? Type.ERROR : slots.get(slot);
                    BFormula b = presetValue(v.value(), t, slots.isEmpty() ? ' ' : roundings.get(slot), s);
                    if (t instanceof Type.Fixed ft && b.value() != null && b.value().asNumber() != null) {
                        checkField(ft, b, widths.get(slot), roundings.get(slot));
                    }
                    advance(v.span());
                    return new BPreset.Item(b);
                }
                case Preset.Repetition r -> {
                    BigInteger count = f.compileTimeInteger(r.count(), s, "the repetition-count");
                    long n = count == null ? 0 : count.longValue();
                    if (count != null && count.signum() < 0) {
                        // @constraint 2.1.6/C3
                        a.error(r.count().span(), "the repetition-count must not be negative (2.1.6)");
                        n = 0;
                    }
                    List<BPreset.Option> inner = new ArrayList<>();
                    long start = position;
                    for (Preset.Option x : r.options()) {
                        inner.add(option(x));
                    }
                    long per = position - start;
                    position = start + per * n;
                    maxPosition = Math.max(maxPosition, position);
                    return new BPreset.Repetition(n, inner);
                }
                case Preset.Positioned pos -> {
                    if (pos.indexes().size() != shape.dims.size()) {
                        // @constraint 2.1.6/C6
                        a.error(pos.span(), "the preset index specifier has " + pos.indexes().size() + " constant"
                                + " indices, but the table has " + shape.dims.size() + " dimensions (2.1.6)");
                        return new BPreset.Positioned(List.of(), option(pos.option()));
                    }
                    List<Value> idx = new ArrayList<>();
                    long entry = 0;
                    for (int i = 0; i < pos.indexes().size(); i++) {
                        Dim d = shape.dims.get(i);
                        // @constraint 2.1.6/C5
                        BFormula b = f.coerce(f.bind(pos.indexes().get(i), s), d.type(), ' ', Formulas.Site.PRESET, s);
                        if (!f.requireCompileTime(b, "a constant index")) {
                            idx.add(Value.Int.of(0));
                            continue;
                        }
                        if (!d.contains(b.value())) {
                            // @constraint 2.1.6/C2
                            a.error(b.span(), "the preset index " + b.value() + " is outside the bounds " + d + " (2.1.6)");
                        }
                        idx.add(b.value());
                        long c = Math.max(d.count(), 1);
                        entry = entry * c + (Dim.ordinal(b.value()) - Dim.ordinal(d.lower()));
                    }
                    position = entry * Math.max(slots.size(), 1);
                    return new BPreset.Positioned(idx, option(pos.option()));
                }
                case Preset.Nested n -> {
                    a.error(n.span(), "a parenthesized preset list belongs to a block preset (2.1.6)");
                    return new BPreset.Omitted();
                }
            }
        }

        /** A preset is an assignment (4.1, note): the value must fit the field once it is rounded to it. */
        void checkField(Type.Fixed t, BFormula b, long width, char rounding) {
            try {
                ValueOps.fieldValue(t, b.value().asNumber(), (int) width, rounding);
            } catch (ValueOps.Violation x) {
                a.error(b.span(), x.getMessage());
            }
        }

        void advance(Span span) {
            if (!positioned.add(position) && shape.dimensioned()) {
                // @constraint 2.1.6/C2 2.1.6/C4
                a.error(span, "this preset value initializes an item that an earlier value of the preset already"
                        + " initializes (2.1.6)");
            }
            position++;
            maxPosition = Math.max(maxPosition, position);
        }
    }

    /** In a specified table body, of overlapping items only one may be preset (2.1.2.4). */
    private void checkSpecifiedPresetOverlap(TableShape shape, boolean entryPreset) {
        if (!shape.specified || entryPreset) {
            return;
        }
        List<Symbol.TableItem> preset = shape.items.stream().filter(i -> i.node != null && i.node.preset() != null)
                .toList();
        for (int i = 0; i < preset.size(); i++) {
            for (int j = i + 1; j < preset.size(); j++) {
                if (a.layout.overlap(preset.get(i), preset.get(j))) {
                    // @constraint 2.1.2.4/C12 2.1.6/C4
                    a.error(preset.get(j).declaration().span(), preset.get(j).name() + " overlaps " + preset.get(i).name()
                            + "; only one of overlapping items can be preset (2.1.2.4)");
                }
            }
        }
    }

    // ================================================================== blocks (2.1.4)

    private void block(Decl.Block d, Scope s, Ctx ctx) {
        Symbol.Block sym = new Symbol.Block(d.name().text(), d.name());
        BlockShape shape = new BlockShape(d.name().text(), false);
        shape.enclosing = ctx.block();
        sym.shape = shape;
        shape.symbol = sym;
        sym.node = d;
        sym.explicitStatic = d.isStatic();
        sym.block = ctx.block();
        sym.role = role(d.name(), ctx, s);
        sym.alloc = alloc(s, ctx, d.isStatic(), false);
        shape.alloc = sym.alloc;
        sym.def = "DEF".equals(ctx.external());
        sym.ref = "REF".equals(ctx.external());
        boolean declared = declareName(sym, d.name(), s);
        if (declared) {
            bindParam(sym, s);
        }
        if (ctx.block() != null) {
            ctx.block().components.add(sym);
        }
        if (d.typeName() != null) {
            Symbol t = s.lookup(d.typeName().key());
            if (t instanceof Symbol.TypeName tn && tn.typeKind == Symbol.TypeName.Kind.BLOCK) {
                a.noteUse(t, d.typeName());
                shape.describedBy = tn.block;
                sym.typeName = tn;
            } else {
                // @constraint 2.2/C9
                a.error(d.typeName().span(), d.typeName().text() + (t == null ? " is not declared" : " is not a block"
                        + " type name") + " (2.2)");
            }
        } else {
            shape.order = a.directives.orderIn(d.span(), d.body());
            Ctx inner = ctx.inBlock(shape, false);
            for (Decl x : d.body()) {
                declaration(x, s, inner);
                if (x instanceof Decl.Overlay) {
                    shape.hasOverlay = true;
                    shape.overlays.add(x.span().text().replaceAll("\\s+", " "));
                }
            }
        }
        if (declared) {
            // only now are the components known, which the agreement of DEF and REF compares (2.5.1)
            a.checkExternalAgreement(sym, d.name(), s);
        }
        boolean preset = d.preset() != null;
        boolean componentPresets = d.body() != null && d.body().stream().anyMatch(Declarations::hasPreset);
        if (sym.formal() && (d.isStatic() || preset || componentPresets)) {
            // @constraint 2.1.4/C4
            a.error(d.name().span(), "a formal block parameter must not contain STATIC, a block preset or data with"
                    + " presets (2.1.4)");
        } else if (sym.alloc == Symbol.Alloc.AUTOMATIC && (preset || componentPresets)) {
            // @constraint 2.1.4/C1
            a.error(d.name().span(), "only blocks with STATIC allocation may contain presets (2.1.4)");
        }
        if (d.body() != null && sym.alloc == Symbol.Alloc.AUTOMATIC
                && d.body().stream().anyMatch(x -> x instanceof Decl.Item i && i.constant()
                || x instanceof Decl.Table t && t.constant())) {
            // @constraint 2.1.4/C2
            a.error(d.name().span(), "a block containing a constant declaration must have STATIC allocation (2.1.4)");
        }
        if (ctx.block() != null && d.isStatic()) {
            // @constraint 2.1.4/C3
            a.error(d.name().span(), "a declaration within a block must not contain STATIC (2.1.4)");
        }
        if (ctx.inBlockType() && preset) {
            // @constraint 2.2/C1
            a.error(d.name().span(), "a type declaration must not contain a preset (2.2)");
        }
        if ("REF".equals(ctx.external()) && (preset || componentPresets)) {
            a.noteRefBlockPreset(sym);
        }
        if (sym.formal() && ctx.external() != null) {
            a.error(d.name().span(), "a formal parameter cannot be declared external (2.5, 3.3)");
        }
        a.layout.block(shape);
        if (preset) {
            if (shape.describedBy == null) {
                a.error(d.preset().span(), "a block preset is used only for a block declared with a block type name"
                        + " (2.1.6)");
            } else {
                sym.presetValue = blockPreset(d.preset().options(), shape.contents(), s);
            }
        }
        if (ctx.block() == null) {
            a.presetOverlaps.data(sym);
        }
    }

    private static boolean hasPreset(Decl d) {
        return switch (d) {
            case Decl.Item i -> i.preset() != null;
            case Decl.Table t -> t.description().entry() instanceof Decl.OrdinaryEntry o
                    ? hasAnyPreset(o.preset(), o.body())
                    : t.description().entry() instanceof Decl.SpecifiedEntry e && hasAnyPreset(e.preset(), e.body());
            case Decl.Block b -> b.preset() != null || (b.body() != null && b.body().stream().anyMatch(Declarations::hasPreset));
            default -> false;
        };
    }

    /** A block preset: values for the components in the order of their declaration (2.1.6). */
    private BPreset blockPreset(List<Preset.Option> options, BlockShape shape, Scope s) {
        List<BPreset.Option> out = new ArrayList<>();
        List<Symbol> comps = shape.components;
        for (int i = 0; i < options.size(); i++) {
            Preset.Option o = options.get(i);
            if (i >= comps.size()) {
                a.error(o.span(), "the block preset has more values than the block has components (2.1.6)");
                break;
            }
            Symbol c = comps.get(i);
            switch (o) {
                case Preset.Omitted x -> out.add(new BPreset.Omitted());
                case Preset.Value v when c instanceof Symbol.Item item -> out.add(new BPreset.Item(
                        presetValue(v.value(), item.type, item.rounding, s)));
                case Preset.Nested n when c instanceof Symbol.Table t -> out.add(new BPreset.Nested(
                        tablePreset(new Preset(n.options(), n.span()), t.shape, s).options()));
                case Preset.Nested n when c instanceof Symbol.Block b -> out.add(new BPreset.Nested(
                        blockPreset(n.options(), b.shape.contents(), s).options()));
                default -> {
                    // @constraint 2.1.6/C1
                    a.error(o.span(), "the preset value does not fit the component " + c.name() + " of the block; a"
                            + " table or block is preset with a parenthesized list (2.1.6)");
                    out.add(new BPreset.Omitted());
                }
            }
        }
        return new BPreset(out);
    }

    // ================================================================== type declarations (2.2)

    private void itemTypeDeclaration(Decl.ItemType d, Scope s, Ctx ctx) {
        Symbol.TypeName sym = new Symbol.TypeName(d.name().text(), d.name(), Symbol.TypeName.Kind.ITEM);
        if (ctx.formals() != null && ctx.formals().contains(d.name().key())) {
            // @constraint 3.3/C8
            a.error(d.name().span(), "a formal parameter cannot be declared in a type declaration (3.3)");
        }
        // the type name is known while its description is analyzed, for P TT within it
        boolean declared = declareName(sym, d.name(), s);
        TypeInfo t = itemType(d.type(), s);
        if (t != null) {
            sym.itemType = t.type();
            sym.rounding = t.rounding();
            if (t.type() instanceof Type.Status st) {
                s.addStatusType(st);
            }
        }
        if (!declared) {
            return;
        }
    }

    private void tableTypeDeclaration(Decl.TableType d, Scope s, Ctx ctx) {
        Symbol.TypeName sym = new Symbol.TypeName(d.name().text(), d.name(), Symbol.TypeName.Kind.TABLE);
        TableShape shape = new TableShape(d.name().text(), true);
        shape.typeSymbol = sym;
        sym.table = shape;
        if (ctx.formals() != null && ctx.formals().contains(d.name().key())) {
            // @constraint 3.3/C8
            a.error(d.name().span(), "a formal parameter cannot be declared in a type declaration (3.3)");
        }
        declareName(sym, d.name(), s);
        dimensions(d.dimensions(), shape, s, false);
        description(d.description(), shape, s, ctx, null, true);
        TableShape like = shape.like;
        if (like != null) {
            boolean same = like.structure == shape.structure && like.specified == shape.specified
                    && like.variable == shape.variable;
            if (!same) {
                // @constraint 2.2/C4 2.2/C5
                a.error(d.description().like().span(), "the table type " + like.name + " of the like-option is not"
                        + " characterized in the same way (parallel, serial, tight, ordinary, specified,"
                        + " variable-length-entry) as " + d.name().text() + " (2.2)");
            }
        }
        a.layout.table(shape, d.span());
        if (like != null && like.laidOut) {
            if (shape.specified && shape.entrySize >= 0 && shape.entrySize < like.wordsPerEntry) {
                // @constraint 2.2/C6
                a.error(d.description().span(), "the words-per-entry " + shape.entrySize + " is less than that of the"
                        + " like-option's type " + like.name + " (" + like.wordsPerEntry + ") (2.2)");
            }
            if (shape.tight() && shape.bitsPerEntry < like.entryBits) {
                // @constraint 2.2/C7
                a.error(d.description().span(), "the bits per entry " + shape.bitsPerEntry + " are fewer than those of"
                        + " an entry of " + like.name + " (" + like.entryBits + ") (2.2)");
            }
        }
    }

    private void blockTypeDeclaration(Decl.BlockType d, Scope s, Ctx ctx) {
        Symbol.TypeName sym = new Symbol.TypeName(d.name().text(), d.name(), Symbol.TypeName.Kind.BLOCK);
        BlockShape shape = new BlockShape(d.name().text(), true);
        shape.typeSymbol = sym;
        sym.block = shape;
        if (ctx.formals() != null && ctx.formals().contains(d.name().key())) {
            // @constraint 3.3/C8
            a.error(d.name().span(), "a formal parameter cannot be declared in a type declaration (3.3)");
        }
        declareName(sym, d.name(), s);
        shape.order = a.directives.orderIn(d.span(), d.body());
        Ctx inner = ctx.inBlock(shape, true);
        for (Decl x : d.body()) {
            declaration(x, s, inner);
            if (x instanceof Decl.Overlay) {
                shape.hasOverlay = true;
                shape.overlays.add(x.span().text().replaceAll("\\s+", " "));
            }
        }
        a.layout.block(shape);
    }

    // ================================================================== statement names, externals

    private void statementNames(Decl.StatementNames d, Scope s, Ctx ctx) {
        for (Name n : d.names()) {
            Symbol.Label l = new Symbol.Label(n.text(), n);
            l.declared = true;
            l.ref = "REF".equals(ctx.external());
            l.def = "DEF".equals(ctx.external());
            l.role = role(n, ctx, s);
            if (l.role != Symbol.Role.NONE && ctx.external() != null) {
                a.error(n.span(), "a formal parameter cannot be declared external (2.5, 3.3)");
            }
            if (declareName(l, n, s)) {
                bindParam(l, s);
                a.deferStatementName(l, s);
            }
        }
    }

    private void external(Decl.External e, Scope s, Ctx ctx) {
        Ctx inner = ctx.external(e.def() ? "DEF" : "REF");
        for (Decl d : e.choices()) {
            declaration(d, s, inner);
        }
    }

    private void blockInstance(Decl.BlockInstance d, Scope s, Ctx ctx) {
        Symbol sym = s.lookup(d.name().key());
        if (!(sym instanceof Symbol.Block b) || !b.ref) {
            a.error(d.name().span(), "a block instance needs a REF specification of a block " + d.name().text()
                    + " in this module or a compool it accesses (2.5.1)");
            return;
        }
        a.noteUse(sym, d.name());
        b.def = true;
        a.noteBlockInstance(b);
    }

    // ================================================================== subroutine signatures

    /**
     * How the signatures of two subroutines differ (3.0: identical attributes; parameters that agree
     * in number, type and order; identical result types), or null.
     */
    String signatureDifference(Symbol.Subroutine x, Symbol.Subroutine y) {
        if (x.function != y.function) {
            return "one is a function, the other a procedure";
        }
        if (!java.util.Objects.equals(x.attribute, y.attribute)) {
            return "the subroutine attributes " + (x.attribute == null ? "(none)" : x.attribute) + " and "
                    + (y.attribute == null ? "(none)" : y.attribute) + " differ";
        }
        if (x.function && !a.types.equivalent(x.result, y.result)) {
            return "the result types " + x.result + " and " + y.result + " differ";
        }
        if (x.inputs.size() != y.inputs.size() || x.outputs.size() != y.outputs.size()) {
            return "the numbers of parameters differ";
        }
        for (int i = 0; i < x.inputs.size() + x.outputs.size(); i++) {
            Symbol.Subroutine.Param p = i < x.inputs.size() ? x.inputs.get(i) : x.outputs.get(i - x.inputs.size());
            Symbol.Subroutine.Param q = i < y.inputs.size() ? y.inputs.get(i) : y.outputs.get(i - y.inputs.size());
            if (p.symbol == null || q.symbol == null) {
                continue;
            }
            Type tp = Types.typeOf(p.symbol);
            Type tq = Types.typeOf(q.symbol);
            if (tp != null && tq != null && !a.types.equivalent(tp, tq)) {
                return "parameter " + (i + 1) + " has type " + tp + " in one and " + tq + " in the other";
            }
            if ((tp == null) != (tq == null) || p.symbol.getClass() != q.symbol.getClass()) {
                return "parameter " + (i + 1) + " is " + article(p.symbol.kind()) + " in one and "
                        + article(q.symbol.kind()) + " in the other";
            }
            if (!bindingText(p.binding).equals(bindingText(q.binding))) {
                return "parameter " + (i + 1) + " has " + bindingText(p.binding) + " in one and "
                        + bindingText(q.binding) + " in the other";
            }
        }
        return null;
    }

    /** The parameter binding of a heading as written, for the comparison of headings (3.0, 3.3). */
    private static String bindingText(String binding) {
        return binding == null || binding.isEmpty() ? "no parameter binding" : "the binding " + binding;
    }
}
