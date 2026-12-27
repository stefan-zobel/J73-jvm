package org.j73.jvm;

import static java.lang.constant.ConstantDescs.CD_String;
import static java.lang.constant.ConstantDescs.CD_boolean;
import static java.lang.constant.ConstantDescs.CD_double;
import static java.lang.constant.ConstantDescs.CD_float;
import static java.lang.constant.ConstantDescs.CD_int;
import static java.lang.constant.ConstantDescs.CD_long;
import static java.lang.constant.ConstantDescs.CD_void;

import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import org.j73.interp.StaticStorage;
import org.j73.lex.TokenKind;
import org.j73.sema.ControlLetter;
import org.j73.sema.Dim;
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
import org.j73.sema.bound.BPreset;
import org.j73.sema.bound.BRoutine;
import org.j73.sema.bound.BStmt;
import org.j73.source.Position;
import org.j73.source.Span;

/**
 * Translates the bound tree of a complete program into one class, {@code j73.p.Program}: static
 * fields for the static data, a static method for the main program body and one for each
 * subroutine. Values have their JVM representation (see docs/bytecode-backend.md): integers,
 * status values, bit strings of at most 64 bits and pointers as {@code long}, floating values as
 * {@code float} or {@code double}, character strings as {@code byte[]}, tables as one array per
 * item. Every run-time rule the interpreter checks is checked here too, with the same message.
 */
final class Gen {

    static final String CLASS_NAME = "j73.p.Program";
    static final ClassDesc PROG = ClassDesc.of(CLASS_NAME);
    private static final ClassDesc LAUNCHER = ClassDesc.of("org.j73.jvm.Launcher");
    private static final ClassDesc SITE = ClassDesc.of("org.j73.rt.Site");
    private static final ClassDesc IO = ClassDesc.of("org.j73.rt.Io");
    private static final ClassDesc INTS = ClassDesc.of("org.j73.rt.Ints");
    private static final ClassDesc FLOATS = ClassDesc.of("org.j73.rt.Floats");
    private static final ClassDesc FLOATS1750 = ClassDesc.of("org.j73.rt.Floats1750");
    private static final ClassDesc FIXED = ClassDesc.of("org.j73.rt.Fixed");
    private static final ClassDesc CHARS = ClassDesc.of("org.j73.rt.Chars");
    private static final ClassDesc RT = ClassDesc.of("org.j73.rt.Rt");
    private static final ClassDesc TABLES = ClassDesc.of("org.j73.rt.Tables");
    private static final ClassDesc ERROR = ClassDesc.of("org.j73.rt.J73Error");
    private static final ClassDesc SIGNAL = ClassDesc.of("org.j73.rt.Signal");
    private static final ClassDesc ABORT = ClassDesc.of("org.j73.rt.Signal$Abort");
    private static final ClassDesc STOP = ClassDesc.of("org.j73.rt.Signal$Stop");
    private static final ClassDesc BIGDEC = ClassDesc.of("java.math.BigDecimal");
    private static final ClassDesc BIGINT = ClassDesc.of("java.math.BigInteger");
    private static final ClassDesc BYTES = java.lang.constant.ConstantDescs.CD_byte.arrayType();
    private static final ClassDesc MATH = ClassDesc.of("java.lang.Math");
    private static final ClassDesc PROC = ClassDesc.of("org.j73.rt.Proc");
    private static final ClassDesc MEMORY = ClassDesc.of("org.j73.rt.Memory");
    private static final ClassDesc GOTO = ClassDesc.of("org.j73.rt.Signal$Goto");
    private static final ClassDesc OBJECT = java.lang.constant.ConstantDescs.CD_Object;
    private static final ClassDesc OBJECTS = OBJECT.arrayType();

    /** The JVM representation of a value. */
    enum K {
        I, J, F, D, C;

        TypeKind tk() {
            return switch (this) {
                case I -> TypeKind.INT;
                case J -> TypeKind.LONG;
                case F -> TypeKind.FLOAT;
                case D -> TypeKind.DOUBLE;
                case C -> TypeKind.REFERENCE;
            };
        }

        ClassDesc cd() {
            return switch (this) {
                case I -> CD_int;
                case J -> CD_long;
                case F -> CD_float;
                case D -> CD_double;
                case C -> BYTES;
            };
        }
    }

    private final Machine m;
    /** Whether floating values have the MIL-STD-1750A formats (doubles truncated to 23 or 39 digits). */
    private final boolean mil1750a;
    private final Types types;
    private final ValueOps ops;
    private final ProgramIndex prog;
    private final boolean cancellable;
    private ClassBuilder clb;
    /** The initialization of static data, in the order the data was first used. */
    private final List<Consumer<CodeBuilder>> clinit = new ArrayList<>();
    /** The initialization of constants (sites, literals, status lists), which data may use. */
    private final List<Consumer<CodeBuilder>> constants = new ArrayList<>();
    private final Map<String, String> sites = new HashMap<>();
    /** The fields of the constants (name, descriptor), declared when the class initializer is made. */
    private final List<String[]> constFields = new ArrayList<>();
    private final List<String[]> dataFields = new ArrayList<>();
    private static final int CONSTANTS_IN_INITIALIZER = 800;
    private static final int CONSTANTS_PER_METHOD = 100;
    private static final int DATA_IN_INITIALIZER = 400;
    private static final int DATA_PER_METHOD = 100;
    private final Map<String, String> literals = new HashMap<>();
    private final Map<Object, String> statics = new HashMap<>();
    private final Map<Symbol.Subroutine, Meth> methods = new IdentityHashMap<>();
    private final Deque<Runnable> pending = new ArrayDeque<>();
    private SubroutineArguments subArgs;
    private Captures captures;
    private Counters counters;
    /** The data objects that live in the word memory (see {@link #findResidents}). */
    private final java.util.Set<Symbol> residents = new java.util.HashSet<>();
    private final java.util.function.Supplier<StaticStorage> storageMaker;
    private StaticStorage staticStorage;
    private boolean memUsed;
    /** Formulas evaluated after the body, each by a method {@code q$i()} that returns its value boxed. */
    private List<BFormula> queries = List.of();
    private int counter;

    /** A subroutine's method: its name, descriptor and what its callers need to know. */
    private record Meth(String name, MethodTypeDesc desc, BRoutine routine, Symbol.Subroutine def, List<String> outFields,
            String activeField, String unassignedField) {}

    Gen(Machine m, Types types, ValueOps ops, ProgramIndex prog, boolean cancellable,
            java.util.function.Supplier<StaticStorage> storage) {
        this.storageMaker = storage;
        this.m = m;
        this.mil1750a = "mil-std-1750a".equals(m.profile().values().get("FLOATFORMAT"));
        this.types = types;
        this.ops = ops;
        this.prog = prog;
        this.cancellable = cancellable;
    }

    /** The formulas to evaluate after the body (see {@link #query}). */
    Gen queries(List<BFormula> qs) {
        this.queries = qs;
        return this;
    }

    byte[] generate() {
        if (prog.main == null) {
            throw new Unsupported("no main program");
        }
        subArgs = new SubroutineArguments(prog);
        captures = new Captures(prog, subArgs);
        findResidents();
        counters = new Counters(Counters.all(prog), x -> x instanceof Symbol.Data d ? def(d) : x,
                it -> inMemory(it) || boxed(it));
        return ClassFile.of().build(PROG, b -> {
            clb = b;
            b.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            b.withField("$io", IO, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC);
            if (cancellable) {
                b.withField("$poll", CD_int, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC);
            }
            b.withMethodBody("main$", MethodTypeDesc.of(CD_void), ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                    cb -> routineBody(cb, prog.main, null));
            // the entry point of a program compiled ahead of time (j73 compile)
            b.withMethodBody("main", MethodTypeDesc.of(CD_void, CD_String.arrayType()),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, cb -> cb.ldc(PROG).aload(0)
                            .invokestatic(LAUNCHER, "main", MethodTypeDesc.of(CD_void,
                                    java.lang.constant.ConstantDescs.CD_Class, CD_String.arrayType()))
                            .return_());
            for (int i = 0; i < queries.size(); i++) {
                BFormula q = queries.get(i);
                b.withMethodBody("q$" + i, MethodTypeDesc.of(OBJECT), ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                        cb -> query(cb, q));
            }
            while (!pending.isEmpty()) {
                pending.poll().run();
            }
            // a large program initializes its constants and data in methods of their own, which
            // keep the class initializer within the limits of a method; the constants are then not
            // final, since only the class initializer can assign a final field
            int known = constants.size();
            boolean split = known > CONSTANTS_IN_INITIALIZER;
            for (String[] f : constFields) {
                b.withField(f[0], ClassDesc.ofDescriptor(f[1]), ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC
                        | (split ? 0 : ClassFile.ACC_FINAL));
            }
            List<String> helpers = new ArrayList<>();
            if (split) {
                for (int from = 0; from < known; from += CONSTANTS_PER_METHOD) {
                    List<Consumer<CodeBuilder>> part = List.copyOf(constants.subList(from, Math.min(known,
                            from + CONSTANTS_PER_METHOD)));
                    String name = "$c" + helpers.size();
                    helpers.add(name);
                    b.withMethodBody(name, MethodTypeDesc.of(CD_void), ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC,
                            cb -> {
                                part.forEach(x -> x.accept(cb));
                                cb.return_();
                            });
                }
            }
            List<String> dataHelpers = new ArrayList<>();
            boolean dataSplit = clinit.size() > DATA_IN_INITIALIZER;
            for (String[] f : dataFields) {
                b.withField(f[0], ClassDesc.ofDescriptor(f[1]), ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC
                        | (dataSplit ? 0 : ClassFile.ACC_FINAL));
            }
            if (dataSplit) {
                for (int from = 0; from < clinit.size(); from += DATA_PER_METHOD) {
                    List<Consumer<CodeBuilder>> part = List.copyOf(clinit.subList(from, Math.min(clinit.size(),
                            from + DATA_PER_METHOD)));
                    String name = "$d" + dataHelpers.size();
                    dataHelpers.add(name);
                    b.withMethodBody(name, MethodTypeDesc.of(CD_void), ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC,
                            cb -> {
                                part.forEach(x -> x.accept(cb));
                                cb.return_();
                            });
                }
            }
            if (constants.size() != known) {
                throw new IllegalStateException("a constant was made while initializing static data");
            }
            b.withMethodBody("<clinit>", MethodTypeDesc.of(CD_void), ClassFile.ACC_STATIC, cb -> {
                if (memUsed) {
                    initMemory(cb);
                }
                if (split) {
                    helpers.forEach(h -> cb.invokestatic(PROG, h, MethodTypeDesc.of(CD_void)));
                } else {
                    constants.forEach(x -> x.accept(cb));
                }
                if (!dataHelpers.isEmpty()) {
                    dataHelpers.forEach(h -> cb.invokestatic(PROG, h, MethodTypeDesc.of(CD_void)));
                } else {
                    clinit.forEach(x -> x.accept(cb));
                }
                if (constants.size() != known) {
                    throw new IllegalStateException("a constant was made while initializing static data");
                }
                cb.return_();
            });
        });
    }

    /**
     * The value of a formula in the scope of the body, after the body has run: a {@code Long},
     * {@code Float}, {@code Double} or (a copy of) the {@code byte[]} of characters.
     */
    private void query(CodeBuilder cb, BFormula q) {
        Ctx c = new Ctx(cb, prog.main, null);
        if (q.type() instanceof Type.Fixed) {
            // the exact value, as the interpreter evaluates a fixed formula
            cb.loadConstant(fixedExpr(c, q));
            cb.invokestatic(FIXED, "decimal", MethodTypeDesc.of(BIGDEC, CD_long, CD_int));
            cb.areturn();
            return;
        }
        K k = kind(q.type());
        expr(c, q);
        if (k == K.I) {
            cb.i2l();
            k = K.J;
        }
        switch (k) {
            case J -> cb.invokestatic(ClassDesc.of("java.lang.Long"), "valueOf", MethodTypeDesc.of(
                    ClassDesc.of("java.lang.Long"), CD_long));
            case F -> cb.invokestatic(ClassDesc.of("java.lang.Float"), "valueOf", MethodTypeDesc.of(
                    ClassDesc.of("java.lang.Float"), CD_float));
            case D -> cb.invokestatic(ClassDesc.of("java.lang.Double"), "valueOf", MethodTypeDesc.of(
                    ClassDesc.of("java.lang.Double"), CD_double));
            case C -> cb.invokestatic(CHARS, "copy", MethodTypeDesc.of(BYTES, BYTES));
        }
        cb.areturn();
    }

    // ================================================================== kinds

    K kind(Type t) {
        return switch (t) {
            // an integer type of at most 31 bits is an int (S 31 is exactly the range of an int)
            case Type.Int i -> i.size() <= 31 ? K.I : K.J;
            case Type.Status s -> K.J;
            case Type.StatusConstant s -> K.J;
            case Type.Pointer p -> K.J;
            case Type.NullPointer p -> K.J;
            case Type.Bit b -> {
                if (b.size() > 64) {
                    throw new Unsupported("bit strings of more than 64 bits");
                }
                yield K.J;
            }
            case Type.Float f -> {
                if (mil1750a) {
                    // both formats (23 and 39 digits, exponents -128 .. 127) are held exactly in a double
                    yield K.D;
                }
                if (!"ieee754".equals(m.profile().values().get("FLOATFORMAT"))) {
                    throw new Unsupported("floating format " + m.profile().values().get("FLOATFORMAT"));
                }
                int d = ops.floatDigits(f);
                if (d == 24) {
                    yield K.F;
                }
                if (d == 53) {
                    yield K.D;
                }
                throw new Unsupported("floating precision " + d);
            }
            case Type.Char c -> K.C;
            // a fixed value is a long V with a fraction e known for each formula: V x 2**-e
            case Type.Fixed x -> K.J;
            default -> throw new Unsupported("values of type " + t);
        };
    }

    private int digits(K k) {
        return k == K.F ? 24 : 53;
    }

    /** The digits to which values of a floating type are rounded. */
    private int digits(Type t) {
        return ops.floatDigits((Type.Float) t);
    }

    // ================================================================== constants and sites

    private void constField(String name, ClassDesc type) {
        constFields.add(new String[] {name, type.descriptorString()});
    }

    /**
     * A static field that the class initializer assigns once, an array of a table or a box:
     * final, so that the JIT treats the array as a constant, unless the data is initialized in
     * methods of their own.
     */
    private void dataField(String name, ClassDesc type) {
        dataFields.add(new String[] {name, type.descriptorString()});
    }

    private String fresh(String prefix) {
        return prefix + (counter++);
    }

    /** A static final field holding a check site, made once for each distinct site. */
    private String site(String constraint, String prefix, String suffix, String where) {
        return site(constraint, prefix, suffix, where, null);
    }

    private String site(String constraint, String prefix, String suffix, String where, StatusList names) {
        String key = constraint + "\u0000" + prefix + "\u0000" + suffix + "\u0000" + where + "\u0000"
                + (names == null ? "" : names.toString());
        String known = sites.get(key);
        if (known != null) {
            return known;
        }
        String f = fresh("S");
        sites.put(key, f);
        constField(f, SITE);
        constants.add(cb -> {
            cb.new_(SITE);
            cb.dup();
            loadStringOrNull(cb, constraint);
            cb.loadConstant(prefix);
            cb.loadConstant(suffix);
            loadStringOrNull(cb, where);
            if (names == null) {
                cb.aconst_null();
                cb.aconst_null();
            } else {
                int n = names.constants().size();
                cb.loadConstant(n);
                cb.anewarray(CD_String);
                for (int i = 0; i < n; i++) {
                    cb.dup();
                    cb.loadConstant(i);
                    cb.loadConstant(names.constants().get(i));
                    cb.aastore();
                }
                cb.loadConstant(n);
                cb.newarray(TypeKind.LONG);
                for (int i = 0; i < n; i++) {
                    cb.dup();
                    cb.loadConstant(i);
                    cb.loadConstant(names.reps().get(i));
                    cb.lastore();
                }
            }
            cb.invokespecial(SITE, "<init>", MethodTypeDesc.of(CD_void, CD_String, CD_String, CD_String, CD_String,
                    CD_String.arrayType(), CD_long.arrayType()));
            cb.putstatic(PROG, f, SITE);
        });
        return f;
    }

    private static void loadStringOrNull(CodeBuilder cb, String s) {
        if (s == null) {
            cb.aconst_null();
        } else {
            cb.loadConstant(s);
        }
    }

    private void loadSite(CodeBuilder cb, String field) {
        cb.getstatic(PROG, field, SITE);
    }

    /** A static final field with the characters of a literal. */
    private String literal(String s) {
        String known = literals.get(s);
        if (known != null) {
            return known;
        }
        String f = fresh("L");
        literals.put(s, f);
        constField(f, BYTES);
        constants.add(cb -> {
            cb.loadConstant(s);
            cb.invokestatic(CHARS, "of", MethodTypeDesc.of(BYTES, CD_String));
            cb.putstatic(PROG, f, BYTES);
        });
        return f;
    }

    static String where(Span s) {
        if (s == null) {
            return null;
        }
        Span root = s.root();
        Position p = root.position();
        return root.source().name() + ":" + p.line() + ":" + p.column();
    }

    // ================================================================== static data

    private record TableData(String[] fields, K[] kinds, long entries) {}

    /** The key of a table's array for an item (null: the unnamed item of the entries). */
    private record ItemKey(Symbol.Table table, Symbol.TableItem item) {}

    private Symbol.Data def(Symbol.Data d) {
        return prog.definition(d);
    }

    private static boolean automatic(Symbol.Data d) {
        return d.alloc == Symbol.Alloc.AUTOMATIC && !d.formal() && d.scope() != null && d.scope().subroutine() != null;
    }

    /** The static field of a static item, made (and preset) when first used. */
    private String staticItem(Symbol.Item it0) {
        Symbol.Item it = (Symbol.Item) def(it0);
        String known = statics.get(it);
        if (known != null) {
            return known;
        }
        if (it.block != null) {
            throw new Unsupported("items of blocks");
        }
        K k = kind(it.type);
        String f = fresh("s$" + it.name() + "$");
        statics.put(it, f);
        boolean box = boxed(it);
        if (box) {
            dataField(f, tableArray(it.type));
        } else {
            clb.withField(f, k.cd(), ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC);
        }
        if (it.presetValue != null && k == K.C) {
            literal(((Value.Chars) convertedConstant(it.presetValue, it.type)).value());
        }
        Long locPreset = it.presetValue != null && k == K.J ? locConstant(it.presetValue) : null;
        clinit.add(cb -> {
            if (k == K.C) {
                cb.loadConstant(((Type.Char) it.type).size());
                cb.newarray(TypeKind.BYTE);
                cb.putstatic(PROG, f, BYTES);
            } else if (box) {
                newTableArray(cb, k, 1, it.type);
                cb.putstatic(PROG, f, tableArray(it.type));
            }
            if (locPreset != null) {
                // LOC of a static data object: its address is known at compile time (2.1.6)
                if (box) {
                    cb.getstatic(PROG, f, arrayOf(k));
                    cb.iconst_0();
                    cb.loadConstant(locPreset);
                    cb.arrayStore(k.tk());
                } else {
                    cb.loadConstant(locPreset);
                    cb.putstatic(PROG, f, k.cd());
                }
            } else if (it.presetValue != null) {
                Value v = constant(it.presetValue);
                if (k == K.C) {
                    cb.getstatic(PROG, f, BYTES);
                    pushConstant(cb, convertedConstant(it.presetValue, it.type), it.type, k);
                    cb.invokestatic(CHARS, "assign", MethodTypeDesc.of(CD_void, BYTES, BYTES));
                } else if (box) {
                    cb.getstatic(PROG, f, tableArray(it.type));
                    cb.iconst_0();
                    pushConstantAs(cb, v, it.presetValue.type(), it.type);
                    storeElement(cb, it.type);
                } else {
                    pushConstantAs(cb, v, it.presetValue.type(), it.type);
                    cb.putstatic(PROG, f, k.cd());
                }
            }
        });
        return f;
    }

    /**
     * Whether an item lives in a box, an array of one element: an item that a formal parameter
     * bound by reference can denote, or that a nested subroutine uses. The element has the form of
     * the elements of a table of the item's type, so that a formal parameter can denote either.
     */
    private boolean boxed(Symbol.Item it) {
        return kind(it.type) != K.C && (captures.passedByReference(it) || captures.isCaptured(it));
    }

    /**
     * The value of a preset of the form {@code LOC(name)}, where the name denotes a static data
     * object in the memory, whose address is known at compile time; null for other presets.
     */
    private Long locConstant(BFormula f) {
        if (f instanceof BFormula.Implicit i) {
            f = i.operand();
        }
        if (!(f instanceof BFormula.Intrinsic i) || i.function() != org.j73.lex.TokenKind.LOC
                || i.arguments().size() != 1) {
            return null;
        }
        Symbol.Data d = switch (i.arguments().getFirst()) {
            case BFormula.ItemRef r when r.pointer() == null -> r.item();
            case BFormula.TableRef r when r.pointer() == null && r.subscript() == null -> r.table();
            default -> null;
        };
        if (d == null || !inMemory(d) || d.block != null || d.formal() || automatic(def(d))) {
            return null;
        }
        try {
            // the address of the word that contains the first bit (6.3.1)
            return storage().dataWord(d) * m.locsInWord;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** The value of a formula known at compile time (presets, 2.1.6). */
    private Value constant(BFormula f) {
        Value v = f.value();
        if (v == null && f instanceof BFormula.Implicit i) {
            v = i.operand().value();
        }
        if (v == null) {
            throw new Unsupported("a preset whose value is not known at compile time");
        }
        return v;
    }

    /** The value of a preset converted implicitly to the type of its object. */
    private Value convertedConstant(BFormula f, Type to) {
        Value v = constant(f);
        if (types.equivalent(f.type(), to)) {
            return v;
        }
        Value x = ops.convert(v, f.type(), to, ' ', true);
        if (x == null) {
            throw new Unsupported("a preset that needs a machine-dependent conversion");
        }
        return x;
    }

    /** Pushes a constant of type {@code from} converted implicitly to {@code to}. */
    private void pushConstantAs(CodeBuilder cb, Value v, Type from, Type to) {
        Value c = v;
        if (!types.equivalent(from, to)) {
            Value x = ops.convert(v, from, to, ' ', true);
            if (x == null) {
                throw new Unsupported("a preset that needs a machine-dependent conversion");
            }
            c = x;
        }
        pushConstant(cb, c, to, kind(to));
    }

    private void pushConstant(CodeBuilder cb, Value v, Type t, K k) {
        if (t instanceof Type.Fixed ft) {
            // a preset is stored as the interpreter stores it: truncated to the fraction of the item
            cb.loadConstant(fixedUnits(v.asNumber(), ff(ft), java.math.RoundingMode.FLOOR));
            return;
        }
        switch (k) {
            case I -> cb.loadConstant((int) longOf(v));
            case J -> cb.loadConstant(longOf(v));
            case F -> cb.loadConstant(v.asNumber().floatValue());
            case D -> cb.loadConstant(v.asNumber().doubleValue());
            case C -> {
                String s = ((Value.Chars) v).value();
                cb.getstatic(PROG, literal(s), BYTES);
            }
        }
    }

    private static long longOf(Value v) {
        return switch (v) {
            case Value.Int i -> {
                if (i.value().bitLength() > 63) {
                    throw new Unsupported("an integer beyond 64 bits");
                }
                yield i.value().longValue();
            }
            case Value.Bits b -> {
                if (b.size() > 64) {
                    throw new Unsupported("bit strings of more than 64 bits");
                }
                yield b.bits().longValue();
            }
            case Value.Status s -> s.rep();
            case Value.Null n -> 0;
            case Value.Pointer p -> p.address();
            default -> throw new Unsupported("the constant " + v);
        };
    }

    /** The arrays of a table, made (and preset) when first used: one per item, or one for the unnamed item. */
    private TableData staticTable(Symbol.Table t0) {
        Symbol.Table t = (Symbol.Table) def(t0);
        String known = statics.get(t);
        TableShape s = t.shape;
        List<Symbol.TableItem> items = s.entryShape().entryType != null ? null : s.entryItems();
        int n = items == null ? 1 : items.size();
        if (known == null) {
            if (t.block != null) {
                throw new Unsupported("tables in blocks");
            }
            long entries = entries(s);
            String[] fields = new String[n];
            K[] kinds = new K[n];
            for (int i = 0; i < n; i++) {
                Type it = items == null ? s.entryShape().entryType : items.get(i).type;
                kinds[i] = kind(it);
                fields[i] = fresh("t$" + t.name() + "$");
                dataField(fields[i], tableArray(it));
                int index = i;
                clinit.add(cb -> {
                    newTableArray(cb, kinds[index], entries, it);
                    cb.putstatic(PROG, fields[index], tableArray(it));
                });
            }
            statics.put(t, String.join(",", fields));
            for (int i = 0; i < n; i++) {
                statics.put(new ItemKey(t, items == null ? null : items.get(i)), fields[i] + ":" + kinds[i]);
            }
            presetStaticTable(t, items, fields, kinds, entries);
        }
        String[] fields = statics.get(t).split(",");
        K[] kinds = new K[n];
        for (int i = 0; i < n; i++) {
            kinds[i] = K.valueOf(statics.get(new ItemKey(t, items == null ? null : items.get(i))).split(":")[1]);
        }
        return new TableData(fields, kinds, entries(s));
    }

    static ClassDesc arrayOf(K k) {
        return k.cd().arrayType();
    }

    /** Whether the items of a table type are stored narrower than their values: bit strings of at most 8 bits in a byte[]. */
    private static boolean narrow(Type t) {
        return t instanceof Type.Bit b && b.size() <= 8;
    }

    /** The array that holds an item of the entries of a table. */
    private ClassDesc tableArray(Type t) {
        return narrow(t) ? BYTES : arrayOf(kind(t));
    }

    /** Loads an element of a table's array (array and index on the stack) as a value of its type. */
    private void loadElement(CodeBuilder cb, Type t) {
        if (narrow(t)) {
            cb.baload();
            cb.i2l();
            if (((Type.Bit) t).size() == 8) {
                cb.loadConstant(0xFFL);
                cb.land();
            }
            return;
        }
        K k = kind(t);
        cb.arrayLoad(k == K.C ? TypeKind.REFERENCE : k.tk());
    }

    /** Stores a value of its type (array, index and value on the stack) in an element of a table's array. */
    private void storeElement(CodeBuilder cb, Type t) {
        if (narrow(t)) {
            cb.l2i();
            cb.bastore();
            return;
        }
        cb.arrayStore(kind(t).tk());
    }

    private void newTableArray(CodeBuilder cb, K k, long entries, Type t) {
        if (narrow(t)) {
            cb.loadConstant((int) entries);
            cb.newarray(TypeKind.BYTE);
            return;
        }
        cb.loadConstant((int) entries);
        switch (k) {
            case I -> cb.newarray(TypeKind.INT);
            case J -> cb.newarray(TypeKind.LONG);
            case F -> cb.newarray(TypeKind.FLOAT);
            case D -> cb.newarray(TypeKind.DOUBLE);
            case C -> {
                cb.loadConstant(((Type.Char) t).size());
                cb.invokestatic(TABLES, "chars", MethodTypeDesc.of(BYTES.arrayType(), CD_int, CD_int));
            }
        }
    }

    private static long entries(TableShape s) {
        long n = 1;
        for (Dim d : s.dims) {
            long c = d.count();
            if (c < 0) {
                throw new Unsupported("tables with * dimensions");
            }
            n *= c;
        }
        if (n > Integer.MAX_VALUE - 8) {
            throw new Unsupported("a table of more than 2**31 entries");
        }
        return n;
    }

    /** Applies the presets of a static table (2.1.6) at compile time, and stores the values in its arrays. */
    private void presetStaticTable(Symbol.Table t, List<Symbol.TableItem> items, String[] fields, K[] kinds, long entries) {
        TableShape s = t.shape;
        int n = fields.length;
        Value[][] values = new Value[n][];
        Type[] itemTypes = new Type[n];
        FixedField[] narrow = new FixedField[n];
        for (int i = 0; i < n; i++) {
            itemTypes[i] = items == null ? s.entryShape().entryType : items.get(i).type;
            if (itemTypes[i] instanceof Type.Fixed ft) {
                narrow[i] = items == null ? narrowField(ft, storage().entryWidth(s), s.entryShape().entryRounding)
                        : narrowField(ft, storage().itemWidth(items.get(i)), items.get(i).rounding);
            }
        }
        boolean any = false;
        if (t.presetValue != null) {
            new Preset(s, values, itemTypes, entries, null).apply(t.presetValue.options());
            any = true;
        }
        if (items != null) {
            for (int i = 0; i < n; i++) {
                Symbol.TableItem item = items.get(i);
                if (item.presetValue != null && item.table == t) {
                    new Preset(s, values, itemTypes, entries, i).apply(item.presetValue.options());
                    any = true;
                }
            }
        }
        if (!any) {
            return;
        }
        for (int i = 0; i < n; i++) {
            if (values[i] == null) {
                continue;
            }
            String field = fields[i];
            K k = kinds[i];
            Value[] vs = values[i];
            Type it = itemTypes[i];
            FixedField nf = narrow[i];
            if (k == K.C) {
                int len = ((Type.Char) it).size();
                StringBuilder sb = new StringBuilder();
                for (int e = 0; e < vs.length; e++) {
                    String x = vs[e] == null ? "" : ((Value.Chars) vs[e]).value();
                    for (int ch = 0; ch < len; ch++) {
                        sb.append(ch < x.length() ? x.charAt(ch) : vs[e] == null ? '\0' : ' ');
                    }
                }
                String all = sb.toString();
                for (int at = 0; at < all.length(); at += org.j73.rt.Tables.CHUNK) {
                    String part = all.substring(at, Math.min(all.length(), at + org.j73.rt.Tables.CHUNK));
                    int offset = at;
                    clinit.add(cb -> {
                        cb.getstatic(PROG, field, arrayOf(k));
                        cb.loadConstant(offset);
                        cb.loadConstant(part);
                        cb.invokestatic(TABLES, "fill", MethodTypeDesc.of(CD_void, BYTES.arrayType(), CD_int, CD_String));
                    });
                }
                continue;
            }
            long[] a = new long[vs.length];
            for (int e = 0; e < vs.length; e++) {
                if (vs[e] != null) {
                    a[e] = switch (k) {
                        case F -> Float.floatToRawIntBits(vs[e].asNumber().floatValue());
                        case D -> Double.doubleToRawLongBits(vs[e].asNumber().doubleValue());
                        default -> nf != null ? fieldUnits(vs[e].asNumber(), nf)
                                : it instanceof Type.Fixed ft ? fixedUnits(vs[e].asNumber(), ff(ft),
                                        java.math.RoundingMode.FLOOR) : longOf(vs[e]);
                    };
                }
            }
            for (int at = 0; at < a.length; at += org.j73.rt.Tables.LONGS) {
                String part = org.j73.rt.Tables.encode(a, at, Math.min(a.length, at + org.j73.rt.Tables.LONGS));
                int offset = at;
                clinit.add(cb -> {
                    cb.getstatic(PROG, field, tableArray(it));
                    cb.loadConstant(offset);
                    cb.loadConstant(part);
                    cb.invokestatic(TABLES, "fill", MethodTypeDesc.of(CD_void, tableArray(it), CD_int, CD_String));
                });
            }
        }
    }

    /** Walks a table preset as the interpreter does: values for the slots of entry after entry. */
    private final class Preset {
        final TableShape s;
        final Value[][] values;
        final Type[] itemTypes;
        final long n;
        final Integer only;
        long position;

        Preset(TableShape s, Value[][] values, Type[] itemTypes, long n, Integer only) {
            this.s = s;
            this.values = values;
            this.itemTypes = itemTypes;
            this.n = n;
            this.only = only;
        }

        int slotCount() {
            return only != null ? 1 : Math.max(1, values.length);
        }

        void apply(List<BPreset.Option> options) {
            for (BPreset.Option o : options) {
                option(o);
            }
        }

        void option(BPreset.Option o) {
            switch (o) {
                case BPreset.Omitted x -> position++;
                case BPreset.Item v -> {
                    long k = position / slotCount();
                    int slot = only != null ? only : (int) (position % slotCount());
                    if (k < n) {
                        if (values[slot] == null) {
                            values[slot] = new Value[(int) n];
                        }
                        Value c = constant(v.value());
                        Type from = v.value().type();
                        if (!types.equivalent(from, itemTypes[slot])) {
                            Value x = ops.convert(c, from, itemTypes[slot], ' ', true);
                            if (x == null) {
                                throw new Unsupported("a preset that needs a machine-dependent conversion");
                            }
                            c = x;
                        }
                        values[slot][(int) k] = c;
                    }
                    position++;
                }
                case BPreset.Repetition r -> {
                    for (long i = 0; i < r.count(); i++) {
                        apply(r.options());
                    }
                }
                case BPreset.Positioned pos -> {
                    long k = 0;
                    for (int i = 0; i < pos.indexes().size(); i++) {
                        Dim d = s.dims.get(i);
                        k = k * Math.max(d.count(), 1) + (Dim.ordinal(pos.indexes().get(i)) - Dim.ordinal(d.lower()));
                    }
                    position = k * slotCount();
                    option(pos.option());
                }
                case BPreset.Nested x -> throw new Unsupported("nested presets");
            }
        }
    }

    // ================================================================== methods

    /** The state of the method being generated. */
    private final class Ctx {
        final CodeBuilder cb;
        final BRoutine routine;
        final Symbol.Subroutine sub;
        final Meth meth;
        /** The local slots of formal subroutines (a Proc) and formal statement names (a Goto). */
        final Map<Symbol, Integer> slots = new HashMap<>();
        /** Formulas of the places of actual output parameters, evaluated before the invocation. */
        final Map<BFormula, Integer> spills = new java.util.IdentityHashMap<>();
        final Map<BFormula, List<BFormula>> placeParts = new java.util.IdentityHashMap<>();
        /** Where the items of the routine (and those it uses from enclosing subroutines) are. */
        final Map<Symbol, Loc> locs = new HashMap<>();
        /** The local slots (a long) of the first words of the actual parameters of formal parameters bound by reference in the memory. */
        final Map<Symbol, Integer> memRefs = new HashMap<>();
        /** The local slots (a long) of the first words of the actual parameters of tables bound by value or result in the memory. */
        final Map<Symbol, Integer> memArgs = new HashMap<>();
        /** The local slots (a long) of the numbers of entries of the * dimensions of formal tables in the memory. */
        final Map<TableShape, int[]> memCounts = new java.util.IdentityHashMap<>();
        final Map<ItemKey, Integer> tableSlots = new HashMap<>();
        /** The statement names of this routine passed as actual parameters, in the order of their numbers. */
        final List<Symbol.Label> passed = new ArrayList<>();
        /** The locals allocated while the body is generated, which a GOTO from outside must find initialized. */
        final List<int[]> allocated = new ArrayList<>();
        boolean tracking;
        int envSlot = -1;
        int frameSlot = -1;
        int tokenSlot = -1;
        final Map<Symbol.Table, TableParam> tableParams = new HashMap<>();
        final Map<ControlLetter, Integer> letters = new java.util.LinkedHashMap<>();
        /** Whether this method is a run of statements cut out of the body (see {@link Cuts}). */
        boolean cutRun;
        /** The statement names defined in the run. */
        Map<Symbol.Label, Boolean> runLabels = Map.of();
        /** The static items kept in locals in this run: field, kind, local slot. */
        List<Object[]> promoted = List.of();
        final Map<Symbol.Label, Label> labels = new HashMap<>();
        final Deque<Label> exits = new ArrayDeque<>();
        final Label epilogue;
        int resultSlot = -1;
        int flagSlot = -1;
        /** The first word of the frame of storage of this invocation, and the stack mark to restore. */
        int baseSlot = -1;
        int markSlot = -1;
        /** Whether the call whose actual parameters are being pushed has an abort-phrase (4.5). */
        boolean abortCall;
        String where;

        Ctx(CodeBuilder cb, BRoutine routine, Meth meth) {
            this.cb = cb;
            this.routine = routine;
            this.sub = meth == null ? null : meth.def();
            this.meth = meth;
            this.epilogue = cb.newLabel();
        }

        Label label(Symbol.Label l) {
            return labels.computeIfAbsent(l, x -> cb.newLabel());
        }

        int local(TypeKind tk) {
            int s = cb.allocateLocal(tk);
            if (tracking) {
                allocated.add(new int[] {s, tk.ordinal()});
            }
            return s;
        }
    }

    /** Where an item is. */
    private sealed interface Loc permits Slot, Field, Ref, FieldBox {}

    /** The value in a local slot (a {@code byte[]} for characters). */
    private record Slot(int slot) implements Loc {}

    /** The value in a static field (a {@code byte[]} for characters). */
    private record Field(String name) implements Loc {}

    /** An element of the array in local slot {@code array}, at the index in slot {@code index} (-1: element 0). */
    private record Ref(int array, int index) implements Loc {}

    /** Element 0 of the array in a static field. */
    private record FieldBox(String name) implements Loc {}

    private Meth meth(Symbol.Subroutine sub) {
        BRoutine r = prog.routine(sub);
        if (r == null) {
            return null;
        }
        Symbol.Subroutine def = r.subroutine();
        Meth known = methods.get(def);
        if (known != null) {
            return known;
        }
        List<ClassDesc> params = new ArrayList<>();
        List<String> outFields = new ArrayList<>();
        String base = fresh("p$" + def.name() + "$");
        if (captures.nested(def)) {
            // the frame of the invocation of the enclosing subroutine
            params.add(OBJECTS);
        }
        for (Symbol.Subroutine.Param p : def.inputs) {
            params.addAll(paramDescs(def, p.symbol));
        }
        for (Symbol.Subroutine.Param p : def.outputs) {
            params.addAll(paramDescs(def, p.symbol));
            if (p.symbol instanceof Symbol.Item it && !"BYREF".equals(p.binding)) {
                String f = base + "$o" + outFields.size();
                outFields.add(f);
                clb.withField(f, kind(it.type).cd(), ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC);
            } else {
                // a table or an item bound by reference is written in place, or copied back by the
                // subroutine itself
                outFields.add(null);
            }
        }
        ClassDesc ret = def.function ? kind(def.result).cd() : CD_void;
        String active = null;
        if (!def.recursive()) {
            active = base + "$a";
            clb.withField(active, CD_int, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC);
        }
        String unassigned = null;
        if (def.function) {
            unassigned = base + "$u";
            clb.withField(unassigned, CD_boolean, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC);
        }
        Meth mt = new Meth(base, MethodTypeDesc.of(ret, params.toArray(new ClassDesc[0])), r, def, outFields, active,
                unassigned);
        methods.put(def, mt);
        pending.add(() -> clb.withMethodBody(mt.name(), mt.desc(), ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC,
                cb -> routineBody(cb, r, mt)));
        return mt;
    }

    /**
     * The JVM parameters of a formal parameter: an item is one value; a table is the array of each
     * item of its entries (in their order), then the number of entries of each * dimension.
     */
    private List<ClassDesc> paramDescs(Symbol.Subroutine def, Symbol formal) {
        if (formal instanceof Symbol.Table t && inMemory(t) || formal instanceof Symbol.Item i && residentRef(i)) {
            // a formal parameter in the memory: the first word of the actual parameter (a long), and
            // the number of entries of each * dimension
            List<ClassDesc> out = new ArrayList<>();
            out.add(CD_long);
            if (formal instanceof Symbol.Table t) {
                for (Dim d : t.shape.dims) {
                    if (d.star()) {
                        out.add(CD_long);
                    }
                }
            }
            return out;
        }
        if (formal instanceof Symbol.Item it) {
            K k = kind(it.type);
            if ("BYREF".equals(binding(def, formal)) && k != K.C) {
                // an element of an array: a box, or an item of a table
                return List.of(tableArray(it.type), CD_int);
            }
            // characters are a byte[], which reference binding passes itself
            return List.of(k.cd());
        }
        if (formal instanceof Symbol.Label) {
            return List.of(GOTO);
        }
        if (formal instanceof Symbol.Table t) {
            List<ClassDesc> out = new ArrayList<>();
            for (Type it : entryTypes(t.shape)) {
                out.add(tableArray(it));
            }
            for (Dim d : t.shape.dims) {
                if (d.star()) {
                    out.add(CD_long);
                }
            }
            return out;
        }
        if (formal instanceof Symbol.Subroutine) {
            // the actual subroutine: its id (SubroutineArguments) and its environment
            return List.of(PROC);
        }
        throw new Unsupported("parameters of kind " + formal.kind());
    }

    /** The types of the items of a table's entries, or the type of its unnamed item. */
    private static List<Type> entryTypes(TableShape s) {
        TableShape e = s.entryShape();
        if (e.entryType != null) {
            return List.of(e.entryType);
        }
        List<Type> out = new ArrayList<>();
        for (Symbol.TableItem it : e.items) {
            out.add(it.type);
        }
        return out;
    }

    /** The items of a table's entries (a list with null for the unnamed item). */
    private static List<Symbol.TableItem> entryItemList(TableShape s) {
        TableShape e = s.entryShape();
        if (e.entryType != null) {
            List<Symbol.TableItem> one = new ArrayList<>();
            one.add(null);
            return one;
        }
        return e.items;
    }

    /** A formal table in the method of its subroutine: the slots of its arrays and of its * counts. */
    private record TableParam(int[] slots, int[] originals, int[] counts) {}

    static String binding(Symbol.Subroutine sub, Symbol formal) {
        for (Symbol.Subroutine.Param p : sub.inputs) {
            if (p.symbol == formal) {
                return p.binding;
            }
        }
        for (Symbol.Subroutine.Param p : sub.outputs) {
            if (p.symbol == formal) {
                return p.binding;
            }
        }
        return null;
    }

    private void routineBody(CodeBuilder cb, BRoutine r, Meth mt) {
        Ctx c = new Ctx(cb, r, mt);
        Symbol.Subroutine def = mt == null ? null : mt.def();
        // parameters
        if (mt != null) {
            int slot = 0;
            if (captures.nested(def)) {
                c.envSlot = slot++;
            }
            List<Symbol.Subroutine.Param> all = new ArrayList<>(def.inputs);
            all.addAll(def.outputs);
            for (Symbol.Subroutine.Param p : all) {
                switch (p.symbol) {
                    case Symbol.Table t when inMemory(t) -> {
                        // the first word of the actual parameter in the memory
                        (residentRef(t) ? c.memRefs : c.memArgs).put(def(t), slot);
                        slot += 2;
                        int[] counts = new int[t.shape.dims.size()];
                        for (int i = 0; i < counts.length; i++) {
                            if (t.shape.dims.get(i).star()) {
                                counts[i] = slot;
                                slot += 2;
                            }
                        }
                        c.memCounts.put(t.shape, counts);
                    }
                    case Symbol.Table t -> {
                        List<Type> its = entryTypes(t.shape);
                        int[] slots = new int[its.size()];
                        for (int i = 0; i < slots.length; i++) {
                            slots[i] = slot++;
                        }
                        int[] counts = new int[t.shape.dims.size()];
                        java.util.Arrays.fill(counts, -1);
                        for (int i = 0; i < counts.length; i++) {
                            if (t.shape.dims.get(i).star()) {
                                counts[i] = slot;
                                slot += 2;
                            }
                        }
                        c.tableParams.put(t, new TableParam(slots, slots.clone(), counts));
                    }
                    case Symbol.Subroutine s -> c.slots.put(s, slot++);
                    case Symbol.Label l -> c.slots.put(l, slot++);
                    case Symbol.Item it -> {
                        K k = kind(it.type);
                        if (residentRef(it)) {
                            c.memRefs.put(def(it), slot);
                            slot += 2;
                        } else if ("BYREF".equals(p.binding) && k != K.C) {
                            c.locs.put(it, new Ref(slot, slot + 1));
                            slot += 2;
                        } else {
                            c.locs.put(it, new Slot(slot));
                            slot += k.tk().slotSize();
                        }
                    }
                    default -> throw new Unsupported("parameters of kind " + p.symbol.kind());
                }
            }
            // a table bound by value or result has storage of its own (3.3)
            for (Symbol.Subroutine.Param p : all) {
                if (!(p.symbol instanceof Symbol.Table t) || inMemory(t)) {
                    continue;
                }
                String bnd = binding(def, t);
                if (!"BYVAL".equals(bnd) && !"BYRES".equals(bnd)) {
                    continue;
                }
                TableParam tp = c.tableParams.get(t);
                List<Type> its = entryTypes(t.shape);
                for (int i = 0; i < its.size(); i++) {
                    ClassDesc ad = tableArray(its.get(i));
                    int s = p.input ? tp.slots()[i] : c.local(TypeKind.REFERENCE);
                    cb.aload(tp.originals()[i]);
                    cb.invokestatic(TABLES, "BYRES".equals(bnd) ? "blank" : "copy", MethodTypeDesc.of(ad, ad));
                    cb.astore(s);
                    tp.slots()[i] = s;
                }
            }
            for (Symbol.Subroutine.Param p : all) {
                if (!(p.symbol instanceof Symbol.Item it) || "BYREF".equals(p.binding) || residentValue(it)) {
                    // a value in the memory is stored in the frame of storage of the invocation below
                    continue;
                }
                K k = kind(it.type);
                int s = ((Slot) c.locs.get(it)).slot();
                if (k == K.C) {
                    // a parameter bound by value or value-result has storage of its own (3.3)
                    cb.aload(s);
                    cb.invokestatic(CHARS, "copy", MethodTypeDesc.of(BYTES, BYTES));
                    cb.astore(s);
                } else if (boxed(it)) {
                    int box = c.local(TypeKind.REFERENCE);
                    newTableArray(cb, k, 1, it.type);
                    cb.dup();
                    cb.iconst_0();
                    cb.loadLocal(k.tk(), s);
                    storeElement(cb, it.type);
                    cb.astore(box);
                    c.locs.put(it, new Ref(box, -1));
                }
            }
            if (def.function) {
                K k = kind(def.result);
                c.resultSlot = c.local(k.tk());
                zero(cb, k, def.result);
                cb.storeLocal(k.tk(), c.resultSlot);
                c.flagSlot = c.local(TypeKind.INT);
                cb.iconst_0();
                cb.istore(c.flagSlot);
            }
            if (mt.activeField() != null) {
                cb.getstatic(PROG, mt.activeField(), CD_int);
                cb.iconst_1();
                cb.iadd();
                cb.putstatic(PROG, mt.activeField(), CD_int);
            }
            unpackOuter(c, r);
        }
        // automatic data
        Scope scope = r.scope();
        if (mt != null && scope != null) {
            for (Symbol sym : scope.symbols()) {
                if (sym.scope() != scope || !(sym instanceof Symbol.Data d) || !automatic(d) || d.block != null) {
                    continue;
                }
                if (inMemory(d) && !(d instanceof Symbol.Item it0 && it0.presetValue != null)) {
                    // in the frame of storage of the invocation
                    continue;
                }
                switch (d) {
                    case Symbol.Item it -> {
                        if (it.constant) {
                            continue;
                        }
                        K k = kind(it.type);
                        if (it.presetValue != null) {
                            throw new Unsupported("presets of automatic items");
                        }
                        if (boxed(it)) {
                            int box = c.local(TypeKind.REFERENCE);
                            newTableArray(cb, k, 1, it.type);
                            cb.astore(box);
                            c.locs.put(it, new Ref(box, -1));
                            continue;
                        }
                        int s = c.local(k.tk());
                        c.locs.put(it, new Slot(s));
                        zero(cb, k, it.type);
                        cb.storeLocal(k.tk(), s);
                    }
                    case Symbol.Table t -> {
                        if (t.constant) {
                            continue;
                        }
                        List<Symbol.TableItem> items = t.shape.entryShape().entryType != null ? null
                                : t.shape.entryItems();
                        int n = items == null ? 1 : items.size();
                        long entries = entries(t.shape);
                        for (int i = 0; i < n; i++) {
                            Type it = items == null ? t.shape.entryShape().entryType : items.get(i).type;
                            K k = kind(it);
                            int s = c.local(TypeKind.REFERENCE);
                            newTableArray(cb, k, entries, it);
                            cb.astore(s);
                            c.tableSlots.put(new ItemKey(t, items == null ? null : items.get(i)), s);
                        }
                    }
                    default -> throw new Unsupported("automatic " + d.kind());
                }
            }
        }
        AutoFrame af = mt == null ? null : autoFrame(def);
        if (af != null) {
            c.markSlot = c.local(TypeKind.LONG);
            mem(cb);
            cb.invokevirtual(MEMORY, "stackMark", MethodTypeDesc.of(CD_long));
            cb.lstore(c.markSlot);
            c.baseSlot = c.local(TypeKind.LONG);
            mem(cb);
            cb.loadConstant(af.words());
            cb.invokevirtual(MEMORY, "push", MethodTypeDesc.of(CD_long, CD_long));
            cb.lstore(c.baseSlot);
            // formal parameters in the memory with storage of their own receive the value of the
            // actual parameter, unless they are bound by result (3.3)
            List<Symbol.Subroutine.Param> params = new ArrayList<>(def.inputs);
            params.addAll(def.outputs);
            for (Symbol.Subroutine.Param p : params) {
                if (!(p.symbol instanceof Symbol.Data d) || !residentValue(d) || "BYRES".equals(binding(def, d))) {
                    continue;
                }
                switch (d) {
                    case Symbol.Item it -> {
                        K k = kind(it.type);
                        int s = ((Slot) c.locs.get(it)).slot();
                        memStore(c, ownPlace(c, it), () -> cb.loadLocal(k.tk(), s));
                    }
                    case Symbol.Table tb -> memCopy(c, actualTablePlace(c, tb), List.of(ownPlace(c, tb)));
                    default -> throw new Unsupported("parameters of kind " + d.kind());
                }
            }
        }
        if (captures.framed(r)) {
            makeFrame(c, def);
        }
        if (captures.passesLabels(r)) {
            if (c.frameSlot >= 0) {
                c.tokenSlot = c.frameSlot;
            } else {
                c.tokenSlot = c.local(TypeKind.REFERENCE);
                cb.new_(OBJECT);
                cb.dup();
                cb.invokespecial(OBJECT, "<init>", MethodTypeDesc.of(CD_void));
                cb.astore(c.tokenSlot);
            }
        }
        // a GOTO to a formal statement name can enter the body anywhere: every local it then
        // finds must have a value, so the locals the body allocates are given one before it
        Label init = c.tokenSlot >= 0 ? cb.newLabel() : null;
        if (init != null) {
            cb.goto_(init);
            c.tracking = true;
        }
        Label start = cb.newBoundLabel();
        if (mt != null && (mt.activeField() != null || c.baseSlot >= 0) && !needsCode(r.statements())) {
            // the range of the handler below must not be empty
            cb.nop();
        }
        statements(c, r.statements());
        for (Symbol.Label l : r.labels()) {
            cb.labelBinding(c.label(l));
        }
        Label end = cb.newBoundLabel();
        cb.labelBinding(c.epilogue);
        if (mt == null) {
            cb.return_();
        } else {
            // normal exit: value-result and result parameters are assigned (3.3)
            for (int i = 0; i < def.outputs.size(); i++) {
                Symbol formal = def.outputs.get(i).symbol;
                if (formal instanceof Symbol.Table t && inMemory(t)) {
                    if (residentValue(t)) {
                        memCopy(c, ownPlace(c, t), List.of(actualTablePlace(c, t)));
                    }
                    continue;
                }
                if (formal instanceof Symbol.Table t) {
                    TableParam tp = c.tableParams.get(t);
                    List<Type> its = entryTypes(t.shape);
                    for (int j = 0; j < its.size(); j++) {
                        if (tp.slots()[j] != tp.originals()[j]) {
                            ClassDesc ad = tableArray(its.get(j));
                            cb.aload(tp.slots()[j]);
                            cb.aload(tp.originals()[j]);
                            cb.invokestatic(TABLES, "into", MethodTypeDesc.of(CD_void, ad, ad));
                        }
                    }
                    continue;
                }
                if (mt.outFields().get(i) == null) {
                    continue;
                }
                Symbol.Item it = (Symbol.Item) formal;
                K k = kind(it.type);
                if (residentValue(it)) {
                    memLoadRaw(c, ownPlace(c, it));
                } else {
                    loadItem(c, c.locs.get(it), it.type);
                }
                cb.putstatic(PROG, mt.outFields().get(i), k.cd());
            }
            leave(c, mt);
            if (def.function) {
                cb.iload(c.flagSlot);
                Label assigned = cb.newLabel();
                cb.ifne(assigned);
                cb.iconst_1();
                cb.putstatic(PROG, mt.unassignedField(), CD_boolean);
                cb.labelBinding(assigned);
                K k = kind(def.result);
                cb.loadLocal(k.tk(), c.resultSlot);
                cb.return_(k.tk());
            } else {
                cb.return_();
            }
        }
        if (init != null) {
            if (!c.passed.isEmpty()) {
                // a GOTO to one of the statement names this invocation passed (3.3, 4.7)
                Label handler = cb.newBoundLabel();
                Label mine = cb.newLabel();
                cb.dup();
                cb.getfield(GOTO, "frame", OBJECT);
                cb.aload(c.tokenSlot);
                cb.if_acmpeq(mine);
                if (mt != null) {
                    // the jump leaves this invocation: it ends here, outside the range of the
                    // handler below
                    leave(c, mt);
                }
                cb.athrow();
                cb.labelBinding(mine);
                cb.getfield(GOTO, "label", CD_int);
                List<java.lang.classfile.instruction.SwitchCase> cases = new ArrayList<>();
                for (int i = 0; i < c.passed.size(); i++) {
                    cases.add(java.lang.classfile.instruction.SwitchCase.of(i, c.label(c.passed.get(i))));
                }
                Label none = cb.newLabel();
                cb.tableswitch(0, c.passed.size() - 1, none, cases);
                cb.labelBinding(none);
                cb.aconst_null();
                cb.athrow();
                cb.exceptionCatch(start, end, handler, GOTO);
            }
            cb.labelBinding(init);
            c.tracking = false;
            for (int[] a : c.allocated) {
                TypeKind tk = TypeKind.values()[a[1]];
                switch (tk) {
                    case LONG -> cb.lconst_0();
                    case DOUBLE -> cb.dconst_0();
                    case FLOAT -> cb.fconst_0();
                    case REFERENCE -> cb.aconst_null();
                    default -> cb.iconst_0();
                }
                cb.storeLocal(tk, a[0]);
            }
            cb.goto_(start);
        }
        if (mt != null && (mt.activeField() != null || c.baseSlot >= 0)) {
            // an ABORT or a jump out of the invocation ends it too
            Label handler = cb.newBoundLabel();
            leave(c, mt);
            cb.athrow();
            cb.exceptionCatch(start, end, handler, SIGNAL);
        }
    }

    // ================================================================== frames of enclosing subroutines

    /** The positions of the captured names of a subroutine in the frames of its invocations. */
    private record FrameLayout(Map<Symbol, Integer> index, int size, int baseAt) {}

    private final Map<Symbol.Subroutine, FrameLayout> frameLayouts = new IdentityHashMap<>();

    /** Whether a name of a subroutine lives in its frames when a nested subroutine uses it. */
    private boolean inFrame(Symbol sym) {
        return switch (sym) {
            case Symbol.Item it -> (it.formal() || automatic(it)) && !it.constant && !autoResident(it);
            case Symbol.Table t -> (t.formal() || automatic(t)) && !t.constant && !autoResident(t);
            case Symbol.Subroutine s -> s.role == Symbol.Role.INPUT;
            case Symbol.Label l -> l.role == Symbol.Role.INPUT;
            default -> false;
        };
    }

    private FrameLayout frameLayout(Symbol.Subroutine owner) {
        FrameLayout known = frameLayouts.get(owner);
        if (known != null) {
            return known;
        }
        Map<Symbol, Integer> index = new HashMap<>();
        int at = 1;
        for (Symbol sym : captures.captured(owner)) {
            if (sym instanceof Symbol.Data d && residentRef(d)) {
                throw new Unsupported("the formal parameter " + sym.name() + " in storage of an enclosing subroutine");
            }
            if (!inFrame(sym)) {
                if (sym instanceof Symbol.Data d && autoResident(d)) {
                    // found through the first word of the frame of storage of the invocation
                    continue;
                }
                if (sym instanceof Symbol.Label || sym instanceof Symbol.Block || (sym instanceof Symbol.Data d
                        && d.block != null)) {
                    throw new Unsupported("the " + sym.kind() + " " + sym.name() + " of an enclosing subroutine");
                }
                continue;
            }
            index.put(sym, at);
            at += switch (sym) {
                case Symbol.Item it -> "BYREF".equals(binding(owner, it)) && kind(it.type) != K.C ? 2 : 1;
                case Symbol.Table t -> entryTypes(t.shape).size() + (int) t.shape.dims.stream().filter(Dim::star).count();
                default -> 1;
            };
        }
        int baseAt = -1;
        if (autoFrame(owner) != null) {
            baseAt = at++;
        }
        FrameLayout l = new FrameLayout(index, at, baseAt);
        frameLayouts.put(owner, l);
        return l;
    }

    /** Makes the frame of this invocation: the frame it received, then the names nested subroutines use. */
    private void makeFrame(Ctx c, Symbol.Subroutine def) {
        CodeBuilder cb = c.cb;
        FrameLayout layout = frameLayout(def);
        c.frameSlot = c.local(TypeKind.REFERENCE);
        cb.loadConstant(layout.size());
        cb.anewarray(OBJECT);
        cb.astore(c.frameSlot);
        if (c.envSlot >= 0) {
            cb.aload(c.frameSlot);
            cb.iconst_0();
            cb.aload(c.envSlot);
            cb.aastore();
        }
        if (layout.baseAt() >= 0) {
            frameStore(cb, c.frameSlot, layout.baseAt(), () -> {
                cb.lload(c.baseSlot);
                cb.invokestatic(java.lang.constant.ConstantDescs.CD_Long, "valueOf", MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_Long, CD_long));
            });
        }
        for (Map.Entry<Symbol, Integer> e : layout.index().entrySet()) {
            Symbol sym = e.getKey();
            int at = e.getValue();
            switch (sym) {
                case Symbol.Item it -> {
                    Loc l = c.locs.get(it);
                    switch (l) {
                        case Ref ref -> {
                            frameStore(cb, c.frameSlot, at, () -> cb.aload(ref.array()));
                            if (ref.index() >= 0) {
                                frameStore(cb, c.frameSlot, at + 1, () -> {
                                    cb.iconst_1();
                                    cb.newarray(TypeKind.INT);
                                    cb.dup();
                                    cb.iconst_0();
                                    cb.iload(ref.index());
                                    cb.iastore();
                                });
                            }
                        }
                        case Slot s -> frameStore(cb, c.frameSlot, at, () -> cb.aload(s.slot()));
                        default -> throw new IllegalStateException("the item " + it.name() + " is not in the frame");
                    }
                }
                case Symbol.Table t -> {
                    Access x = access(c, t);
                    int k = at;
                    for (int i = 0; i < x.kinds.length; i++) {
                        int index = i;
                        frameStore(cb, c.frameSlot, k++, () -> x.load(cb, index));
                    }
                    for (int d = 0; d < t.shape.dims.size(); d++) {
                        if (x.star(d)) {
                            int dim = d;
                            frameStore(cb, c.frameSlot, k++, () -> {
                                cb.iconst_1();
                                cb.newarray(TypeKind.LONG);
                                cb.dup();
                                cb.iconst_0();
                                x.count(cb, dim);
                                cb.lastore();
                            });
                        }
                    }
                }
                default -> frameStore(cb, c.frameSlot, at, () -> cb.aload(c.slots.get(sym)));
            }
        }
    }

    private static void frameStore(CodeBuilder cb, int frame, int at, Runnable value) {
        cb.aload(frame);
        cb.loadConstant(at);
        value.run();
        cb.aastore();
    }

    /** Pushes the frame of the current invocation of an enclosing (or the current) subroutine. */
    private void loadFrame(Ctx c, Symbol.Subroutine owner) {
        CodeBuilder cb = c.cb;
        if (c.sub == owner) {
            if (c.frameSlot < 0) {
                throw new IllegalStateException("no frame in " + owner.name());
            }
            cb.aload(c.frameSlot);
            return;
        }
        if (c.envSlot < 0) {
            throw new Unsupported("a name of an enclosing subroutine here");
        }
        cb.aload(c.envSlot);
        BRoutine p = captures.parent(c.sub);
        while (p.subroutine() != owner) {
            cb.iconst_0();
            cb.aaload();
            cb.checkcast(OBJECTS);
            p = captures.parent(p.subroutine());
            if (p == null || p.subroutine() == null) {
                throw new IllegalStateException(owner.name() + " does not enclose " + c.sub.name());
            }
        }
    }

    /** Gives the names a nested subroutine uses from enclosing subroutines slots of its own. */
    private void unpackOuter(Ctx c, BRoutine r) {
        CodeBuilder cb = c.cb;
        for (Symbol sym : captures.outer(r)) {
            if (!inFrame(sym)) {
                if (sym instanceof Symbol.Label) {
                    throw new Unsupported("the statement name " + sym.name() + " of an enclosing subroutine");
                }
                continue;
            }
            Symbol.Subroutine owner = Captures.owner(sym);
            int at = frameLayout(owner).index().get(sym);
            switch (sym) {
                case Symbol.Item it -> {
                    K k = kind(it.type);
                    if (k == K.C) {
                        int s = frameLoad(c, owner, at, BYTES);
                        c.locs.put(it, new Slot(s));
                    } else if ("BYREF".equals(binding(owner, it))) {
                        int a = frameLoad(c, owner, at, tableArray(it.type));
                        loadFrame(c, owner);
                        cb.loadConstant(at + 1);
                        cb.aaload();
                        cb.checkcast(CD_int.arrayType());
                        cb.iconst_0();
                        cb.iaload();
                        int idx = c.local(TypeKind.INT);
                        cb.istore(idx);
                        c.locs.put(it, new Ref(a, idx));
                    } else {
                        c.locs.put(it, new Ref(frameLoad(c, owner, at, tableArray(it.type)), -1));
                    }
                }
                case Symbol.Table t -> {
                    List<Type> its = entryTypes(t.shape);
                    int[] slots = new int[its.size()];
                    int k = at;
                    for (int i = 0; i < slots.length; i++) {
                        slots[i] = frameLoad(c, owner, k++, tableArray(its.get(i)));
                    }
                    int[] counts = new int[t.shape.dims.size()];
                    java.util.Arrays.fill(counts, -1);
                    for (int d = 0; d < counts.length; d++) {
                        if (t.shape.dims.get(d).star()) {
                            loadFrame(c, owner);
                            cb.loadConstant(k++);
                            cb.aaload();
                            cb.checkcast(CD_long.arrayType());
                            cb.iconst_0();
                            cb.laload();
                            counts[d] = c.local(TypeKind.LONG);
                            cb.lstore(counts[d]);
                        }
                    }
                    c.tableParams.put(t, new TableParam(slots, slots.clone(), counts));
                }
                case Symbol.Subroutine s -> c.slots.put(s, frameLoad(c, owner, at, PROC));
                case Symbol.Label l -> c.slots.put(l, frameLoad(c, owner, at, GOTO));
                default -> throw new Unsupported("the " + sym.kind() + " " + sym.name() + " of an enclosing subroutine");
            }
        }
    }

    private int frameLoad(Ctx c, Symbol.Subroutine owner, int at, ClassDesc type) {
        loadFrame(c, owner);
        c.cb.loadConstant(at);
        c.cb.aaload();
        c.cb.checkcast(type);
        int s = c.local(TypeKind.REFERENCE);
        c.cb.astore(s);
        return s;
    }

    private void decrementActive(CodeBuilder cb, Meth mt) {
        cb.getstatic(PROG, mt.activeField(), CD_int);
        cb.iconst_1();
        cb.isub();
        cb.putstatic(PROG, mt.activeField(), CD_int);
    }

    /** Ends an invocation: it is no longer active, and its frame of storage is released. */
    private void leave(Ctx c, Meth mt) {
        CodeBuilder cb = c.cb;
        if (mt.activeField() != null) {
            decrementActive(cb, mt);
        }
        if (c.baseSlot >= 0) {
            mem(cb);
            cb.lload(c.markSlot);
            cb.invokevirtual(MEMORY, "pop", MethodTypeDesc.of(CD_void, CD_long));
        }
    }

    // ================================================================== automatic data in storage

    /**
     * The automatic data of a subroutine that live in the word memory, in a frame that each
     * invocation pushes on the stack of the memory: the word offset of each object in the frame and
     * the number of words of the frame. The overlay-declarations that name such objects come first,
     * as the interpreter lays out its frames.
     */
    private record AutoFrame(Map<Symbol, Long> offsets, long words) {}

    private final Map<Symbol.Subroutine, Optional<AutoFrame>> autoFrames = new IdentityHashMap<>();

    /** Whether a data object is automatic data of a subroutine, or a component of such a block, in the memory. */
    private boolean autoResident(Symbol.Data d) {
        Symbol.Data outer = def(d);
        while (outer.block != null && outer.block.symbol != null) {
            outer = outer.block.symbol;
        }
        return outer.block == null && inMemory(outer) && (outer.formal() ? residentValue(outer) : automatic(outer));
    }

    /** The frame of storage of the invocations of a subroutine, or null if it has no automatic data in the memory. */
    private AutoFrame autoFrame(Symbol.Subroutine sub) {
        BRoutine r = prog.routine(sub);
        if (r == null) {
            return null;
        }
        Symbol.Subroutine def = r.subroutine();
        return autoFrames.computeIfAbsent(def, k -> {
            Scope scope = r.scope();
            if (scope == null) {
                return Optional.empty();
            }
            Map<Symbol, Long> offsets = new HashMap<>();
            long at = 0;
            if (!scope.overlays.isEmpty()) {
                Map<Symbol, long[]> ov = storage().overlayPlaces(scope);
                long[] sizes = ov.get(null);
                long[] starts = new long[sizes.length];
                java.util.Arrays.fill(starts, -1);
                for (int i = 0; i < sizes.length; i++) {
                    for (Map.Entry<Symbol, long[]> e : ov.entrySet()) {
                        if (e.getKey() instanceof Symbol.Data x && e.getValue()[0] == i && autoResident(x)) {
                            starts[i] = at;
                            at += sizes[i];
                            break;
                        }
                    }
                }
                for (Map.Entry<Symbol, long[]> e : ov.entrySet()) {
                    if (e.getKey() instanceof Symbol.Data x && starts[(int) e.getValue()[0]] >= 0 && autoResident(x)) {
                        offsets.put(x, starts[(int) e.getValue()[0]] + e.getValue()[1]);
                    }
                }
            }
            for (Symbol sym : scope.symbols()) {
                if (sym.scope() != scope || !(sym instanceof Symbol.Data d) || d.block != null
                        || offsets.containsKey(d) || !autoResident(d)) {
                    continue;
                }
                offsets.put(d, at);
                at += storage().words(d);
            }
            return offsets.isEmpty() ? Optional.empty() : Optional.of(new AutoFrame(offsets, at));
        }).orElse(null);
    }

    /** The place in the frame of storage of the invocation of a formal parameter with storage of its own in the memory. */
    private MemPlace ownPlace(Ctx c, Symbol.Data d) {
        if (d instanceof Symbol.Item it) {
            return at(c, it.type, types.storageBits(it.type), () -> autoWord(c, d), 0);
        }
        Symbol.Table t = (Symbol.Table) d;
        return new MemPlace(null, tableBits(t), () -> {
            autoWord(c, d);
            wordToBit(c.cb);
        });
    }

    /** The place of the actual parameter of a formal table with storage of its own in the memory. */
    private MemPlace actualTablePlace(Ctx c, Symbol.Table t) {
        int slot = c.memArgs.get(def(t));
        return new MemPlace(null, tableBits(t), () -> {
            c.cb.lload(slot);
            wordToBit(c.cb);
        });
    }

    /** The number of bits of a table in the memory. */
    private long tableBits(Symbol.Table t) {
        for (Dim dim : t.shape.dims) {
            if (dim.star()) {
                throw new Unsupported("a table with * dimensions in storage");
            }
        }
        return storage().tableBits(t.shape);
    }

    /** Pushes the first word (a long) of automatic data in the memory, or of a component of such a block. */
    private void autoWord(Ctx c, Symbol.Data d) {
        CodeBuilder cb = c.cb;
        if (d.block != null) {
            autoWord(c, d.block.symbol);
            addConstant(cb, storage().componentOffset(d));
            return;
        }
        Symbol.Subroutine owner = Captures.owner(d);
        AutoFrame af = owner == null ? null : autoFrame(owner);
        Long off = af == null ? null : af.offsets().get(d);
        if (off == null) {
            throw new IllegalStateException("no place in a frame of storage for " + d.name());
        }
        if (c.sub == owner || (c.sub != null && prog.routine(c.sub) == prog.routine(owner))) {
            if (c.baseSlot < 0) {
                throw new Unsupported("automatic data in storage here");
            }
            cb.lload(c.baseSlot);
        } else {
            loadFrame(c, prog.routine(owner).subroutine());
            cb.loadConstant(frameLayout(prog.routine(owner).subroutine()).baseAt());
            cb.aaload();
            cb.checkcast(java.lang.constant.ConstantDescs.CD_Long);
            cb.invokevirtual(java.lang.constant.ConstantDescs.CD_Long, "longValue", MethodTypeDesc.of(CD_long));
        }
        addConstant(cb, off);
    }

    private void zero(CodeBuilder cb, K k, Type t) {
        switch (k) {
            case I -> cb.iconst_0();
            case J -> cb.lconst_0();
            case F -> cb.fconst_0();
            case D -> cb.dconst_0();
            case C -> {
                cb.loadConstant(((Type.Char) t).size());
                cb.newarray(TypeKind.BYTE);
            }
        }
    }

    // ================================================================== statements (4)

    private void poll(CodeBuilder cb) {
        if (!cancellable) {
            return;
        }
        cb.getstatic(PROG, "$poll", CD_int);
        cb.iconst_1();
        cb.iadd();
        cb.dup();
        cb.putstatic(PROG, "$poll", CD_int);
        cb.loadConstant(0xFFF);
        cb.iand();
        Label skip = cb.newLabel();
        cb.ifne(skip);
        cb.invokestatic(RT, "poll", MethodTypeDesc.of(CD_void));
        cb.labelBinding(skip);
    }

    private void statement(Ctx c, BStmt s) {
        CodeBuilder cb = c.cb;
        for (Symbol.Label l : s.labels()) {
            cb.labelBinding(c.label(l));
        }
        c.where = where(s.span());
        Position p = s.span() == null ? null : s.span().root().position();
        if (p != null) {
            cb.lineNumber(p.line());
        }
        switch (s) {
            case BStmt.Assign a -> assign(c, a);
            case BStmt.Call call -> call(c, call.procedure(), call.inputs(), call.outputs(), call.abortLabel(), false);
            case BStmt.If i -> {
                Label otherwise = cb.newLabel();
                condition(c, i.condition(), otherwise);
                statements(c, List.of(i.then()));
                if (i.otherwise() != null) {
                    Label end = cb.newLabel();
                    cb.goto_(end);
                    cb.labelBinding(otherwise);
                    statements(c, List.of(i.otherwise()));
                    cb.labelBinding(end);
                } else {
                    cb.labelBinding(otherwise);
                }
            }
            case BStmt.While w -> {
                Label top = cb.newBoundLabel();
                Label end = cb.newLabel();
                c.where = where(w.span());
                condition(c, w.condition(), end);
                c.exits.push(end);
                statements(c, List.of(w.body()));
                c.exits.pop();
                poll(cb);
                cb.goto_(top);
                cb.labelBinding(end);
            }
            case BStmt.For f -> forLoop(c, f);
            case BStmt.Case k -> caseStatement(c, k);
            case BStmt.Return r -> {
                if (c.cutRun) {
                    runReturn(c, RUN_RETURN);
                } else {
                    cb.goto_(c.epilogue);
                }
            }
            case BStmt.Goto g -> {
                if (g.target() != null && g.target().role == Symbol.Role.INPUT) {
                    // the GOTO that the actual parameter denotes ends the invocations in between (3.3, 4.7)
                    Integer slot = c.slots.get(g.target());
                    if (slot == null) {
                        throw new Unsupported("the formal statement name " + g.target().name() + " here");
                    }
                    cb.aload(slot);
                    cb.athrow();
                    return;
                }
                jump(c, g.target());
            }
            case BStmt.Exit e -> {
                if (!c.exits.isEmpty()) {
                    cb.goto_(c.exits.peek());
                } else if (c.cutRun) {
                    runReturn(c, RUN_EXIT);
                }
            }
            case BStmt.Stop st -> {
                cb.new_(STOP);
                cb.dup();
                if (st.code() == null) {
                    cb.iconst_0();
                } else {
                    exprLong(c, st.code());
                    cb.loadConstant(m.minStop);
                    cb.loadConstant(m.maxStop);
                    loadSite(cb, site("4.9/C1", "the value ", " of the STOP statement is outside MINSTOP .. MAXSTOP ("
                            + m.minStop + " .. " + m.maxStop + ") (4.9)", c.where));
                    cb.invokestatic(SITE, "check", MethodTypeDesc.of(CD_long, CD_long, CD_long, CD_long, SITE));
                    cb.l2i();
                }
                cb.invokespecial(STOP, "<init>", MethodTypeDesc.of(CD_void, CD_int));
                cb.athrow();
            }
            case BStmt.Abort a -> {
                cb.getstatic(ABORT, "INSTANCE", ABORT);
                cb.athrow();
            }
            case BStmt.Null n -> {
                for (Symbol.Label l : n.endLabels()) {
                    cb.labelBinding(c.label(l));
                }
            }
            case BStmt.Compound k -> {
                statements(c, k.statements());
                for (Symbol.Label l : k.endLabels()) {
                    cb.labelBinding(c.label(l));
                }
            }
        }
    }

    // ================================================================== runs of statements as methods (Cuts)

    /** The status a run method returns: it ended normally, executed RETURN or EXIT, or a GOTO (codes from RUN_GOTO on). */
    private static final int RUN_NORMAL = 0;
    private static final int RUN_RETURN = 1;
    private static final int RUN_EXIT = 2;
    private static final int RUN_GOTO = 3;

    /** The first statement of each run of statements that becomes a method of its own, and the run's length. */
    private Map<BStmt, Integer> cuts = Map.of();
    private final Map<Symbol.Label, Integer> labelCodes = new HashMap<>();

    Gen cuts(Map<BStmt, Integer> plan) {
        this.cuts = plan;
        return this;
    }

    private int labelCode(Symbol.Label l) {
        return labelCodes.computeIfAbsent(l, k -> RUN_GOTO + labelCodes.size());
    }

    /** Whether code is certainly generated for some statement of a list; not, for example, if all are null statements. */
    private static boolean needsCode(List<BStmt> list) {
        return list.stream().anyMatch(s -> switch (s) {
            case BStmt.Null n -> false;
            case BStmt.If i -> false;
            case BStmt.Case k -> false;
            case BStmt.Compound b -> needsCode(b.statements());
            default -> true;
        });
    }

    /** Generates a list of statements, invoking the methods of the runs cut out of it. */
    private void statements(Ctx c, List<BStmt> list) {
        boolean cuttable = c.meth == null && c.tokenSlot < 0 && c.routine == prog.main;
        for (int i = 0; i < list.size();) {
            Integer n = cuttable ? cuts.get(list.get(i)) : null;
            if (n != null && n > 0 && i + n <= list.size()) {
                run(c, List.copyOf(list.subList(i, i + n)));
                i += n;
            } else {
                statement(c, list.get(i));
                i++;
            }
        }
    }

    /** Leaves a run method with a status, after storing the static items it keeps in locals. */
    private void runReturn(Ctx c, int code) {
        writeBack(c);
        c.cb.loadConstant(code);
        c.cb.ireturn();
    }

    private static void reload(CodeBuilder cb, List<Object[]> promoted) {
        for (Object[] p : promoted) {
            K k = (K) p[1];
            cb.getstatic(PROG, (String) p[0], k.cd());
            cb.storeLocal(k.tk(), (int) p[2]);
        }
    }

    private void writeBack(Ctx c) {
        writeBack(c.cb, c.promoted);
    }

    private static void writeBack(CodeBuilder cb, List<Object[]> promoted) {
        for (Object[] p : promoted) {
            K k = (K) p[1];
            cb.loadLocal(k.tk(), (int) p[2]);
            cb.putstatic(PROG, (String) p[0], k.cd());
        }
    }

    /**
     * The static items kept in locals of {@code c} that a nested run can use: those it names, or
     * all of them if it invokes a subroutine of the program.
     */
    private List<Object[]> synced(Ctx c, List<BStmt> run) {
        if (c.promoted.isEmpty()) {
            return c.promoted;
        }
        java.util.Set<String> fields = new java.util.HashSet<>();
        boolean[] all = {false};
        Walk w = new Walk() {
            @Override
            void name(Symbol sym, BFormula where) {
                if (sym instanceof Symbol.Subroutine sub && !sub.machineSpecific
                        && (sub.role == Symbol.Role.INPUT || prog.routine(sub) != null)) {
                    all[0] = true;
                }
                if (sym instanceof Symbol.Item it0 && def(it0) instanceof Symbol.Item it && !it.formal()
                        && !automatic(it) && !it.constant && it.block == null && !inMemory(it) && !boxed(it)) {
                    fields.add(staticItem(it));
                }
            }
        };
        for (BStmt s : run) {
            w.statement(s);
        }
        if (all[0]) {
            return c.promoted;
        }
        List<Object[]> r = new ArrayList<>();
        for (Object[] p : c.promoted) {
            if (fields.contains((String) p[0])) {
                r.add(p);
            }
        }
        return r;
    }

    /**
     * The static items a run can keep in locals: scalars that are not in storage or in a box, in
     * a run that invokes no subroutine of the program (which could use them). A run nested in it
     * gets the current values before it is invoked and gives them back after (see run).
     */
    private List<Symbol.Item> promotable(List<BStmt> run) {
        java.util.Set<Symbol.Item> items = new java.util.LinkedHashSet<>();
        boolean[] blocked = {false};
        Walk w = new Walk() {

            @Override
            void name(Symbol sym, BFormula where) {
                if (sym instanceof Symbol.Subroutine sub && !sub.machineSpecific
                        && (sub.role == Symbol.Role.INPUT || prog.routine(sub) != null)) {
                    blocked[0] = true;
                }
                if (sym instanceof Symbol.Item it0 && where instanceof BFormula.ItemRef r && r.pointer() == null) {
                    Symbol.Item it = (Symbol.Item) def(it0);
                    if (!it.formal() && !automatic(it) && !it.constant && it.block == null && !inMemory(it)
                            && !boxed(it) && kind(it.type) != K.C) {
                        items.add(it);
                    }
                }
            }
        };
        for (BStmt s : run) {
            w.statement(s);
        }
        return blocked[0] ? List.of() : new ArrayList<>(items);
    }

    /** A jump to a statement name: a branch, or the status of a GOTO when the name lies outside this run. */
    private void jump(Ctx c, Symbol.Label l) {
        if (c.cutRun && !c.runLabels.containsKey(l)) {
            runReturn(c, labelCode(l));
            return;
        }
        c.cb.goto_(c.label(l));
    }

    /**
     * Invokes the method of a run of statements, passing the control letters in scope, and acts on
     * the status it returns.
     */
    private void run(Ctx c, List<BStmt> run) {
        CodeBuilder cb = c.cb;
        String name = fresh("run$");
        List<ControlLetter> letters = new ArrayList<>(c.letters.keySet());
        List<ClassDesc> params = new ArrayList<>();
        for (ControlLetter l : letters) {
            params.add(kind(l.type).cd());
        }
        MethodTypeDesc desc = MethodTypeDesc.of(CD_int, params.toArray(new ClassDesc[0]));
        Map<Symbol.Label, Boolean> defined = new HashMap<>();
        for (BStmt s : run) {
            Cuts.defineLabels(s, defined);
        }
        BRoutine routine = c.routine;
        pending.add(() -> clb.withMethodBody(name, desc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, rb -> {
            Ctx rc = new Ctx(rb, routine, null);
            rc.cutRun = true;
            rc.runLabels = defined;
            int slot = 0;
            for (ControlLetter l : letters) {
                rc.letters.put(l, slot);
                slot += kind(l.type).tk().slotSize();
            }
            // the static items the run uses live in locals while it runs (see promotable)
            List<Object[]> promoted = new ArrayList<>();
            for (Symbol.Item it : promotable(run)) {
                K k = kind(it.type);
                int local = rc.local(k.tk());
                String field = staticItem(it);
                rb.getstatic(PROG, field, k.cd());
                rb.storeLocal(k.tk(), local);
                rc.locs.put(it, new Slot(local));
                promoted.add(new Object[] {field, k, local});
            }
            rc.promoted = promoted;
            Label start = rb.newBoundLabel();
            for (BStmt s : run) {
                statement(rc, s);
            }
            runReturn(rc, RUN_NORMAL);
            Label end = rb.newBoundLabel();
            if (!promoted.isEmpty()) {
                // an exception leaves the run too: STOP in a fragment, whose values are queried after it
                Label handler = rb.newBoundLabel();
                writeBack(rc);
                rb.athrow();
                rb.exceptionCatchAll(start, end, handler);
            }
        }));
        // the static items this run keeps in locals go to their fields for the nested run and are
        // read back after it, also when an exception leaves it (the handler of this run then
        // stores the current values)
        List<Object[]> synced = synced(c, run);
        writeBack(cb, synced);
        Label callStart = cb.newBoundLabel();
        for (ControlLetter l : letters) {
            cb.loadLocal(kind(l.type).tk(), c.letters.get(l));
        }
        cb.invokestatic(PROG, name, desc);
        Label callEnd = cb.newBoundLabel();
        if (!synced.isEmpty()) {
            reload(cb, synced);
            Label after = cb.newLabel();
            cb.goto_(after);
            Label handler = cb.newBoundLabel();
            reload(cb, synced);
            cb.athrow();
            cb.exceptionCatchAll(callStart, callEnd, handler);
            cb.labelBinding(after);
        }
        // the statuses the run can return
        Map<Integer, Runnable> actions = new java.util.TreeMap<>();
        new Walk() {
            int loops;

            @Override
            void statement(BStmt s) {
                boolean loop = s instanceof BStmt.While || s instanceof BStmt.For;
                if (loop) {
                    loops++;
                }
                switch (s) {
                    case BStmt.Return r -> actions.put(RUN_RETURN, () -> {
                        if (c.cutRun) {
                            runReturn(c, RUN_RETURN);
                        } else {
                            cb.goto_(c.epilogue);
                        }
                    });
                    case BStmt.Exit e when loops == 0 -> actions.put(RUN_EXIT, () -> {
                        if (!c.exits.isEmpty()) {
                            cb.goto_(c.exits.peek());
                        } else if (c.cutRun) {
                            runReturn(c, RUN_EXIT);
                        }
                    });
                    default -> {
                    }
                }
                super.statement(s);
                if (loop) {
                    loops--;
                }
            }

            @Override
            void name(Symbol sym, BFormula where) {
                if (sym instanceof Symbol.Label l && where == null && !defined.containsKey(l)
                        && l.role != Symbol.Role.INPUT) {
                    actions.put(labelCode(l), () -> jump(c, l));
                }
            }
        }.routine(new BRoutine(null, null, run, List.of(), List.of()));
        if (actions.isEmpty()) {
            cb.pop();
            return;
        }
        int status = c.local(TypeKind.INT);
        cb.istore(status);
        Label next = cb.newLabel();
        List<java.lang.classfile.instruction.SwitchCase> cases = new ArrayList<>();
        Map<Integer, Label> targets = new HashMap<>();
        for (int code : actions.keySet()) {
            Label l = cb.newLabel();
            targets.put(code, l);
            cases.add(java.lang.classfile.instruction.SwitchCase.of(code, l));
        }
        cb.iload(status);
        cb.lookupswitch(next, cases);
        for (Map.Entry<Integer, Runnable> e : actions.entrySet()) {
            cb.labelBinding(targets.get(e.getKey()));
            e.getValue().run();
            cb.goto_(next);
        }
        cb.labelBinding(next);
    }

    private void assign(Ctx c, BStmt.Assign a) {
        CodeBuilder cb = c.cb;
        BFormula src = a.source();
        BFormula base = src instanceof BFormula.Implicit imp ? imp.operand() : src;
        if (base.type() instanceof Type.Table || base.type() instanceof Type.Block) {
            assignTable(c, base, a.targets());
            return;
        }
        if (base.type() instanceof Type.Fixed bt) {
            // the exact value, rounded once to each target, as the interpreter stores it
            int e = fixedExpr(c, base);
            int tmp = c.local(TypeKind.LONG);
            cb.lstore(tmp);
            for (BFormula t : a.targets()) {
                store(c, t, () -> {
                    cb.lload(tmp);
                    fixedStoreValue(c, e, bt, t);
                });
            }
            return;
        }
        if (base.type() instanceof Type.Char bc && bc.size() == 1 && a.targets().size() == 1
                && a.targets().get(0) instanceof BFormula.Intrinsic ti && ti.function() == TokenKind.BYTE
                && memPlace(c, ti.arguments().get(0)) == null) {
            // BYTE(S, F, N) = V with V of one character: the character by its code, no string
            charCode(c, base);
            int code = c.local(TypeKind.INT);
            cb.istore(code);
            BFormula var = ti.arguments().get(0);
            expr(c, var);
            exprLong(c, ti.arguments().get(1));
            exprLong(c, ti.arguments().get(2));
            cb.iload(code);
            substringSites(c, ((Type.Char) var.type()).size(), false, true);
            cb.invokestatic(CHARS, "put", MethodTypeDesc.of(CD_void, BYTES, CD_long, CD_long, CD_int, SITE, SITE));
            return;
        }
        K k = kind(base.type());
        expr(c, base);
        int tmp = c.local(k.tk());
        cb.storeLocal(k.tk(), tmp);
        for (BFormula t : a.targets()) {
            // a substring takes a string of any length: BYTE(S, F, N) = V pads or truncates V itself
            boolean substring = k == K.C && t instanceof BFormula.Intrinsic ti && ti.function() == TokenKind.BYTE;
            store(c, t, () -> {
                cb.loadLocal(k.tk(), tmp);
                if (!substring) {
                    convert(c, base.type(), t.type(), ' ', true);
                }
            });
        }
    }

    /** A table or table entry as a whole: the value of a table name or of an entry (TABLE(I)). */
    private record Whole(Access access, int indexSlot) {}

    private Whole whole(Ctx c, BFormula f) {
        if (!(f instanceof BFormula.TableRef r) || r.pointer() != null) {
            throw new Unsupported("a table value of the form " + f.getClass().getSimpleName());
        }
        Access x = access(c, r.table());
        if (r.subscript() == null && x.table.shape.dims.isEmpty()) {
            // a table without a dimension is a single entry, which an entry may be assigned to
            int slot = c.local(TypeKind.INT);
            c.cb.iconst_0().istore(slot);
            return new Whole(x, slot);
        }
        if (r.subscript() == null) {
            return new Whole(x, -1);
        }
        index(c, x, r.subscript());
        int slot = c.local(TypeKind.INT);
        c.cb.istore(slot);
        return new Whole(x, slot);
    }

    /** Assigns a table or an entry to tables or entries of equivalent types (4.1). */
    private void assignTable(Ctx c, BFormula source, List<BFormula> targets) {
        CodeBuilder cb = c.cb;
        MemPlace sp = memPlace(c, source);
        List<MemPlace> tps = new ArrayList<>();
        for (BFormula t : targets) {
            MemPlace tp = memPlace(c, t);
            if (tp != null) {
                tps.add(tp);
            }
        }
        if (sp != null || !tps.isEmpty()) {
            if (sp == null || tps.size() != targets.size()) {
                throw new Unsupported("an assignment between a table in storage and one that is not");
            }
            memCopy(c, sp, tps);
            return;
        }
        Whole s = whole(c, source);
        for (BFormula t : targets) {
            Whole d = whole(c, t);
            if (d.access().kinds.length != s.access().kinds.length || (d.indexSlot() < 0) != (s.indexSlot() < 0)) {
                throw new Unsupported("assignment between tables of different shapes");
            }
            for (int i = 0; i < s.access().kinds.length; i++) {
                K k = s.access().kinds[i];
                if (d.access().kinds[i] != k) {
                    throw new Unsupported("assignment between tables of different shapes");
                }
                if (!tableArray(s.access().types[i]).equals(tableArray(d.access().types[i]))) {
                    throw new Unsupported("assignment between tables of different shapes");
                }
                if (s.indexSlot() < 0) {
                    ClassDesc ad = tableArray(s.access().types[i]);
                    s.access().load(cb, i);
                    d.access().load(cb, i);
                    cb.invokestatic(TABLES, "into", MethodTypeDesc.of(CD_void, ad, ad));
                    continue;
                }
                d.access().load(cb, i);
                cb.iload(d.indexSlot());
                if (k == K.C) {
                    cb.aaload();
                    s.access().load(cb, i);
                    cb.iload(s.indexSlot());
                    cb.aaload();
                    cb.invokestatic(CHARS, "assign", MethodTypeDesc.of(CD_void, BYTES, BYTES));
                } else {
                    s.access().load(cb, i);
                    cb.iload(s.indexSlot());
                    TypeKind et = narrow(s.access().types[i]) ? TypeKind.BYTE : k.tk();
                    cb.arrayLoad(et);
                    cb.arrayStore(et);
                }
            }
        }
    }

    private void forLoop(Ctx c, BStmt.For f) {
        CodeBuilder cb = c.cb;
        String where = where(f.span());
        c.where = where;
        Type ct = f.letter() != null ? f.letter().type : f.variable().type();
        K k = kind(ct);
        if (k == K.C) {
            throw new Unsupported("character control variables");
        }
        int letterSlot = -1;
        if (f.letter() != null) {
            letterSlot = c.local(k.tk());
            c.letters.put(f.letter(), letterSlot);
        }
        int ls = letterSlot;
        BFormula init = f.initial();
        BFormula ib = init instanceof BFormula.Implicit imp ? imp.operand() : init;
        expr(c, ib);
        convert(c, ib.type(), ct, ' ', true);
        setControl(c, f, ls, k);
        Label top = cb.newBoundLabel();
        Label end = cb.newLabel();
        if (f.whilePhrase() != null) {
            c.where = where;
            condition(c, f.whilePhrase(), end);
        }
        c.exits.push(end);
        statements(c, List.of(f.body()));
        c.exits.pop();
        c.where = where;
        if (f.by() != null && countedStep(f, ct) != 0) {
            // a counted loop: the step cannot leave the range of the control letter (see countedStep)
            loadControl(c, f, ls, k);
            if (k == K.I) {
                cb.iconst_1();
                if (countedStep(f, ct) > 0) {
                    cb.iadd();
                } else {
                    cb.isub();
                }
            } else {
                cb.loadConstant(1L);
                if (countedStep(f, ct) > 0) {
                    cb.ladd();
                } else {
                    cb.lsub();
                }
            }
            setControl(c, f, ls, k);
        } else if (f.by() != null) {
            Type bt = f.by().type();
            switch (ct) {
                case Type.Int it -> {
                    Type.Int st = types.integerResult(it, bt instanceof Type.Int bi ? bi : it);
                    K sk = kind(st);
                    loadControl(c, f, ls, k);
                    toKind(cb, k, sk);
                    expr(c, f.by());
                    convert(c, bt, st, ' ', true);
                    String s7 = conversionSite(st, ct, where);
                    loadSite(cb, s7);
                    cb.invokestatic(INTS, "add", MethodTypeDesc.of(sk.cd(), sk.cd(), sk.cd(), SITE));
                    convert(c, st, ct, ' ', true);
                }
                case Type.Float ft -> {
                    Type.Float st = new Type.Float(Math.max(ft.precision(), ((Type.Float) bt).precision()));
                    K sk = kind(st);
                    loadControl(c, f, ls, k);
                    widen(cb, k, sk);
                    expr(c, f.by());
                    widen(cb, kind(bt), sk);
                    if (mil1750a) {
                        cb.loadConstant(digits(st));
                        loadSite(cb, conversionSite(st, ct, where));
                        cb.invokestatic(FLOATS1750, "add", MethodTypeDesc.of(CD_double, CD_double, CD_double, CD_int,
                                SITE));
                    } else {
                        loadSite(cb, conversionSite(st, ct, where));
                        cb.invokestatic(FLOATS, "add", MethodTypeDesc.of(sk.cd(), sk.cd(), sk.cd(), SITE));
                    }
                    convert(c, st, ct, ' ', true);
                }
                default -> throw new Unsupported("BY on a control variable of type " + ct);
            }
            setControl(c, f, ls, k);
        } else if (f.then() != null) {
            BFormula tb = f.then() instanceof BFormula.Implicit imp ? imp.operand() : f.then();
            expr(c, tb);
            convert(c, tb.type(), ct, ' ', true);
            setControl(c, f, ls, k);
        }
        poll(cb);
        cb.goto_(top);
        cb.labelBinding(end);
        if (f.letter() != null) {
            c.letters.remove(f.letter());
        }
    }

    /**
     * +1 or -1 when a loop steps its control letter by that constant and its while-phrase keeps
     * the next value within the range of the letter's type, else 0. With {@code L < X} the next
     * value L + 1 is at most X, which is within the range when the type of X is; {@code L <= X}
     * needs a type of X whose largest value is below the letter's. The body cannot assign the
     * letter, and the test before the body bounds it.
     */
    private int countedStep(BStmt.For f, Type ct) {
        if (f.letter() == null || !(ct instanceof Type.Int lt) || !(f.by().value() instanceof Value.Int step)
                || step.value().abs().intValue() != 1 || step.value().bitLength() > 1
                || !(strip(f.whilePhrase()) instanceof BFormula.Binary b) || !relational(b.operator())) {
            return 0;
        }
        int dir = step.value().signum();
        BFormula l = strip(b.left());
        BFormula r = strip(b.right());
        TokenKind op = b.operator();
        BFormula x;
        if (l instanceof BFormula.LetterRef lr && lr.letter() == f.letter()) {
            x = r;
        } else if (r instanceof BFormula.LetterRef rr && rr.letter() == f.letter()) {
            x = l;
            // X op L is L op' X
            op = switch (op) {
                case LT -> TokenKind.GT;
                case GT -> TokenKind.LT;
                case LE -> TokenKind.GE;
                case GE -> TokenKind.LE;
                default -> op;
            };
        } else {
            return 0;
        }
        java.math.BigInteger xmax;
        java.math.BigInteger xmin;
        if (x.value() instanceof Value.Int xv) {
            xmax = xv.value();
            xmin = xv.value();
        } else if (x.type() instanceof Type.Int xt) {
            xmax = Machine.maxInt(xt.size());
            xmin = xt.signed() ? Machine.minInt(xt.size()) : java.math.BigInteger.ZERO;
        } else {
            return 0;
        }
        java.math.BigInteger max = Machine.maxInt(lt.size());
        java.math.BigInteger min = lt.signed() ? Machine.minInt(lt.size()) : java.math.BigInteger.ZERO;
        if (dir > 0) {
            if (op == TokenKind.LT && xmax.compareTo(max) <= 0 || op == TokenKind.LE && xmax.compareTo(max) < 0) {
                return 1;
            }
        } else {
            if (op == TokenKind.GT && xmin.compareTo(min) >= 0 || op == TokenKind.GE && xmin.compareTo(min) > 0) {
                return -1;
            }
        }
        return 0;
    }

    private static BFormula strip(BFormula f) {
        return f instanceof BFormula.Implicit i ? strip(i.operand()) : f;
    }

    private void widen(CodeBuilder cb, K from, K to) {
        if (from == to) {
            return;
        }
        if (from == K.I) {
            switch (to) {
                case J -> cb.i2l();
                case F -> cb.i2f();
                case D -> cb.i2d();
                default -> throw new Unsupported("widening " + from + " to " + to);
            }
            return;
        }
        if (from == K.F && to == K.D) {
            cb.f2d();
        } else if (from == K.J && to == K.F) {
            cb.l2f();
        } else if (from == K.J && to == K.D) {
            cb.l2d();
        } else {
            throw new Unsupported("widening " + from + " to " + to);
        }
    }

    private void setControl(Ctx c, BStmt.For f, int letterSlot, K k) {
        if (f.letter() != null) {
            c.cb.storeLocal(k.tk(), letterSlot);
        } else {
            int tmp = c.local(k.tk());
            c.cb.storeLocal(k.tk(), tmp);
            store(c, f.variable(), () -> c.cb.loadLocal(k.tk(), tmp));
        }
    }

    private void loadControl(Ctx c, BStmt.For f, int letterSlot, K k) {
        if (f.letter() != null) {
            c.cb.loadLocal(k.tk(), letterSlot);
        } else {
            expr(c, f.variable());
        }
    }

    /** A case statement on an integer of at most 31 bits: a tableswitch or lookupswitch (4.4). */
    private void intCase(Ctx c, BStmt.Case k) {
        CodeBuilder cb = c.cb;
        expr(c, k.selector());
        int sel = c.local(TypeKind.INT);
        cb.istore(sel);
        List<BStmt.Alternative> alts = k.alternatives();
        Label[] targets = new Label[alts.size()];
        Label deflt = null;
        java.util.TreeMap<Integer, Label> values = new java.util.TreeMap<>();
        for (int i = 0; i < alts.size(); i++) {
            targets[i] = cb.newLabel();
            BStmt.Alternative alt = alts.get(i);
            if (alt.isDefault()) {
                deflt = targets[i];
            }
            for (BStmt.CaseRange r : alt.ranges()) {
                long lo = longOf(r.lower());
                long hi = longOf(r.upper());
                if (hi - lo < 256) {
                    for (long v = lo; v <= hi; v++) {
                        values.putIfAbsent((int) v, targets[i]);
                    }
                } else {
                    // a wide range is tested before the switch
                    Label skip = cb.newLabel();
                    cb.iload(sel);
                    cb.loadConstant((int) lo);
                    cb.if_icmplt(skip);
                    cb.iload(sel);
                    cb.loadConstant((int) hi);
                    cb.if_icmple(targets[i]);
                    cb.labelBinding(skip);
                }
            }
        }
        Label none = cb.newLabel();
        if (!values.isEmpty()) {
            List<java.lang.classfile.instruction.SwitchCase> cases = new ArrayList<>();
            values.forEach((v, l) -> cases.add(java.lang.classfile.instruction.SwitchCase.of(v, l)));
            cb.iload(sel);
            long span = (long) values.lastKey() - values.firstKey() + 1;
            if (span <= 2L * values.size() + 16) {
                cb.tableswitch(values.firstKey(), values.lastKey(), none, cases);
            } else {
                cb.lookupswitch(none, cases);
            }
        }
        cb.labelBinding(none);
        if (deflt != null) {
            cb.goto_(deflt);
        } else {
            StatusList names = k.selector().type() instanceof Type.Status st ? st.list() : null;
            cb.iload(sel);
            cb.i2l();
            loadSite(cb, site("4.4/C2", "the case selector has the value ", ", which no case index represents, and"
                    + " there is no default option (4.4)", c.where, names));
            cb.invokestatic(SITE, "range", MethodTypeDesc.of(ERROR, CD_long, SITE));
            cb.athrow();
        }
        Label end = cb.newLabel();
        for (int i = 0; i < alts.size(); i++) {
            cb.labelBinding(targets[i]);
            statements(c, List.of(alts.get(i).body()));
            if (!alts.get(i).fallthru()) {
                cb.goto_(end);
            }
        }
        for (Symbol.Label l : k.endLabels()) {
            cb.labelBinding(c.label(l));
        }
        cb.labelBinding(end);
    }

    private void caseStatement(Ctx c, BStmt.Case k) {
        CodeBuilder cb = c.cb;
        K sk = kind(k.selector().type());
        if (sk == K.I) {
            intCase(c, k);
            return;
        }
        if (sk != K.J && sk != K.C) {
            throw new Unsupported("CASE on " + k.selector().type());
        }
        boolean chars = sk == K.C;
        boolean bits = k.selector().type() instanceof Type.Bit;
        expr(c, k.selector());
        int sel = c.local(chars ? TypeKind.REFERENCE : TypeKind.LONG);
        cb.storeLocal(chars ? TypeKind.REFERENCE : TypeKind.LONG, sel);
        List<BStmt.Alternative> alts = k.alternatives();
        Label[] targets = new Label[alts.size()];
        Label deflt = null;
        for (int i = 0; i < alts.size(); i++) {
            targets[i] = cb.newLabel();
            BStmt.Alternative alt = alts.get(i);
            if (alt.isDefault()) {
                deflt = targets[i];
            }
            for (BStmt.CaseRange r : alt.ranges()) {
                if (chars) {
                    // characters compare in the collating sequence (5.2.1)
                    Label next = cb.newLabel();
                    String lo = ((Value.Chars) r.lower()).value();
                    String hi = ((Value.Chars) r.upper()).value();
                    cb.aload(sel);
                    cb.getstatic(PROG, literal(lo), BYTES);
                    cb.invokestatic(CHARS, "compare", MethodTypeDesc.of(CD_int, BYTES, BYTES));
                    if (lo.equals(hi)) {
                        cb.ifeq(targets[i]);
                    } else {
                        cb.iflt(next);
                        cb.aload(sel);
                        cb.getstatic(PROG, literal(hi), BYTES);
                        cb.invokestatic(CHARS, "compare", MethodTypeDesc.of(CD_int, BYTES, BYTES));
                        cb.ifle(targets[i]);
                    }
                    cb.labelBinding(next);
                    continue;
                }
                long lo = longOf(r.lower());
                long hi = longOf(r.upper());
                if (bits) {
                    // bit strings compare only for equality (5.2.1)
                    if (lo != hi) {
                        continue;
                    }
                }
                Label next = cb.newLabel();
                if (lo == hi) {
                    cb.lload(sel);
                    cb.loadConstant(lo);
                    cb.lcmp();
                    cb.ifeq(targets[i]);
                } else {
                    cb.lload(sel);
                    cb.loadConstant(lo);
                    cb.lcmp();
                    cb.iflt(next);
                    cb.lload(sel);
                    cb.loadConstant(hi);
                    cb.lcmp();
                    cb.ifle(targets[i]);
                }
                cb.labelBinding(next);
            }
        }
        if (deflt != null) {
            cb.goto_(deflt);
        } else {
            StatusList names = k.selector().type() instanceof Type.Status st ? st.list() : null;
            cb.loadLocal(chars ? TypeKind.REFERENCE : TypeKind.LONG, sel);
            loadSite(cb, site("4.4/C2", "the case selector has the value ", ", which no case index represents, and"
                    + " there is no default option (4.4)", c.where, names));
            cb.invokestatic(SITE, chars ? "chars" : "range", MethodTypeDesc.of(ERROR, chars ? BYTES : CD_long, SITE));
            cb.athrow();
        }
        Label end = cb.newLabel();
        for (int i = 0; i < alts.size(); i++) {
            cb.labelBinding(targets[i]);
            statements(c, List.of(alts.get(i).body()));
            if (!alts.get(i).fallthru()) {
                cb.goto_(end);
            }
        }
        for (Symbol.Label l : k.endLabels()) {
            cb.labelBinding(c.label(l));
        }
        cb.labelBinding(end);
    }

    // ================================================================== variables (6.1)

    private Symbol.Subroutine owner(Symbol sym) {
        Scope s = sym.scope();
        return s == null ? null : s.subroutine();
    }

    /** Stores a value (pushed by {@code value}, of the target's type) in a variable. */
    private void store(Ctx c, BFormula target, Runnable value0) {
        CodeBuilder cb = c.cb;
        Runnable value = value0;
        FixedField nf = narrowField(target);
        if (nf != null) {
            // the value has the fraction of its type; the field rounds it to the bits it holds
            value = () -> {
                fieldRounded = false;
                value0.run();
                if (!fieldRounded) {
                    fixedToField(c, ff(nf.type()), nf);
                }
                fieldRounded = false;
            };
        }
        MemPlace mp = memPlace(c, target);
        if (mp != null) {
            memStore(c, mp, value);
            return;
        }
        switch (target) {
            case BFormula.Rep r -> {
                // REP(V) = X: the bits of the representation of V (6.1)
                MemPlace p = memPlace(c, r.operand());
                if (p == null) {
                    throw new Unsupported("REP of a variable that is not in storage");
                }
                fieldSet(c, p, value);
            }
            case BFormula.ItemRef r -> {
                if (r.pointer() != null) {
                    throw new Unsupported("pointer-qualified items");
                }
                Symbol.Item it = r.item();
                storeItem(c, itemLoc(c, it), it.type, value);
            }
            case BFormula.TableItemRef r -> {
                Type et = elementAddress(c, r.item().table, r.item(), r.subscript(), r.pointer(), r.item().owner);
                if (kind(et) == K.C) {
                    cb.aaload();
                    value.run();
                    cb.invokestatic(CHARS, "assign", MethodTypeDesc.of(CD_void, BYTES, BYTES));
                    return;
                }
                value.run();
                storeElement(cb, et);
            }
            case BFormula.TableRef r when r.subscript() != null && r.table().shape.entryShape().entryType != null -> {
                Type et = elementAddress(c, r.table(), null, r.subscript(), r.pointer(), r.table().shape);
                if (kind(et) == K.C) {
                    cb.aaload();
                    value.run();
                    cb.invokestatic(CHARS, "assign", MethodTypeDesc.of(CD_void, BYTES, BYTES));
                    return;
                }
                value.run();
                storeElement(cb, et);
            }
            case BFormula.FunctionResult r -> {
                if (c.sub == null || r.function() != c.sub) {
                    throw new Unsupported("the result of an enclosing function");
                }
                K k = kind(r.function().result);
                cb.iconst_1();
                cb.istore(c.flagSlot);
                if (k == K.C) {
                    cb.loadLocal(k.tk(), c.resultSlot);
                    value.run();
                    cb.invokestatic(CHARS, "assign", MethodTypeDesc.of(CD_void, BYTES, BYTES));
                    return;
                }
                value.run();
                cb.storeLocal(k.tk(), c.resultSlot);
            }
            case BFormula.Intrinsic i when i.function() == TokenKind.BYTE && memPlace(c, i.arguments().get(0)) != null -> {
                // the string is read from storage, changed and written back
                BFormula var = i.arguments().get(0);
                int size = ((Type.Char) var.type()).size();
                expr(c, var);
                int tmp = c.local(TypeKind.REFERENCE);
                cb.astore(tmp);
                cb.aload(tmp);
                exprLong(c, i.arguments().get(1));
                exprLong(c, i.arguments().get(2));
                value.run();
                substringSites(c, size, false, true);
                cb.invokestatic(CHARS, "store", MethodTypeDesc.of(CD_void, BYTES, CD_long, CD_long, BYTES, SITE, SITE));
                store(c, var, () -> cb.aload(tmp));
            }
            case BFormula.Intrinsic i when i.function() == TokenKind.BYTE -> {
                BFormula var = i.arguments().get(0);
                int size = ((Type.Char) var.type()).size();
                expr(c, var);
                exprLong(c, i.arguments().get(1));
                exprLong(c, i.arguments().get(2));
                value.run();
                substringSites(c, size, false, true);
                cb.invokestatic(CHARS, "store", MethodTypeDesc.of(CD_void, BYTES, CD_long, CD_long, BYTES, SITE, SITE));
            }
            case BFormula.Intrinsic i when i.function() == TokenKind.BIT
                    && i.arguments().get(0).type() instanceof Type.Bit bt -> {
                // BIT(V, F, N) = X: the bits F to F+N-1 of V, counted from the left (6.1)
                BFormula var = i.arguments().get(0);
                int size = bt.size();
                exprLong(c, i.arguments().get(1));
                int first = c.local(TypeKind.LONG);
                cb.lstore(first);
                exprLong(c, i.arguments().get(2));
                int count = c.local(TypeKind.LONG);
                cb.lstore(count);
                cb.lload(first);
                cb.lload(count);
                cb.loadConstant((long) size);
                substringSites(c, size, true, true);
                cb.invokestatic(CHARS, "check", MethodTypeDesc.of(CD_void, CD_long, CD_long, CD_long, SITE, SITE));
                int v = c.local(TypeKind.LONG);
                value.run();
                cb.lstore(v);
                store(c, var, () -> {
                    expr(c, var);
                    cb.lload(first);
                    cb.lload(count);
                    cb.lload(v);
                    cb.loadConstant(size);
                    cb.invokestatic(TABLES, "setBits", MethodTypeDesc.of(CD_long, CD_long, CD_long, CD_long, CD_long,
                            CD_int));
                });
            }
            default -> throw new Unsupported("assignment to " + target.getClass().getSimpleName());
        }
    }

    /** Where an item is, seen from the current routine. */
    private Loc itemLoc(Ctx c, Symbol.Item it0) {
        Symbol.Item x = (Symbol.Item) def(it0);
        Loc l = c.locs.get(x);
        if (l != null) {
            return l;
        }
        if (x.formal() || automatic(x)) {
            throw new Unsupported("the data object " + x.name() + " here");
        }
        String f = staticItem(x);
        return boxed(x) ? new FieldBox(f) : new Field(f);
    }

    /** Pushes the value of an item. */
    private void loadItem(Ctx c, Loc l, Type t) {
        CodeBuilder cb = c.cb;
        K k = kind(t);
        switch (l) {
            case Slot s -> cb.loadLocal(k.tk(), s.slot());
            case Field f -> cb.getstatic(PROG, f.name(), k.cd());
            case Ref r -> {
                cb.aload(r.array());
                loadIndex(cb, r);
                loadElement(cb, t);
            }
            case FieldBox f -> {
                cb.getstatic(PROG, f.name(), tableArray(t));
                cb.iconst_0();
                loadElement(cb, t);
            }
        }
    }

    private static void loadIndex(CodeBuilder cb, Ref r) {
        if (r.index() < 0) {
            cb.iconst_0();
        } else {
            cb.iload(r.index());
        }
    }

    /** Stores a value (pushed by {@code value}) in an item; characters are copied into its string. */
    private void storeItem(Ctx c, Loc l, Type t, Runnable value) {
        CodeBuilder cb = c.cb;
        K k = kind(t);
        if (k == K.C) {
            loadItem(c, l, t);
            value.run();
            cb.invokestatic(CHARS, "assign", MethodTypeDesc.of(CD_void, BYTES, BYTES));
            return;
        }
        switch (l) {
            case Slot s -> {
                value.run();
                cb.storeLocal(k.tk(), s.slot());
            }
            case Field f -> {
                value.run();
                cb.putstatic(PROG, f.name(), k.cd());
            }
            case Ref r -> {
                cb.aload(r.array());
                loadIndex(cb, r);
                value.run();
                storeElement(cb, t);
            }
            case FieldBox f -> {
                cb.getstatic(PROG, f.name(), tableArray(t));
                cb.iconst_0();
                value.run();
                storeElement(cb, t);
            }
        }
    }

    /**
     * How the current method reaches the arrays of a table: one per item of its entries (or one for
     * the unnamed item), in the order of the items, and the numbers of entries of * dimensions.
     */
    private final class Access {
        final Symbol.Table table;
        final List<Symbol.TableItem> items;
        final K[] kinds;
        final Type[] types;
        final String[] fields;
        final int[] slots;
        final int[] counts;

        Access(Symbol.Table table, String[] fields, int[] slots, int[] counts) {
            this.table = table;
            this.items = entryItemList(table.shape);
            List<Type> its = entryTypes(table.shape);
            this.types = its.toArray(new Type[0]);
            this.kinds = new K[its.size()];
            for (int i = 0; i < kinds.length; i++) {
                kinds[i] = kind(its.get(i));
            }
            this.fields = fields;
            this.slots = slots;
            this.counts = counts;
        }

        int indexOf(Symbol.TableItem item) {
            int i = items.indexOf(item);
            if (i < 0) {
                throw new Unsupported("the item " + (item == null ? "of the entries" : item.name()) + " of the table "
                        + table.name());
            }
            return i;
        }

        void load(CodeBuilder cb, int i) {
            if (fields != null) {
                cb.getstatic(PROG, fields[i], tableArray(types[i]));
            } else {
                cb.aload(slots[i]);
            }
        }

        /** Pushes the number of entries of dimension {@code d} (a long). */
        void count(CodeBuilder cb, int d) {
            if (counts != null && counts[d] >= 0) {
                cb.lload(counts[d]);
            } else {
                cb.loadConstant(table.shape.dims.get(d).count());
            }
        }

        boolean star(int d) {
            return table.shape.dims.get(d).star();
        }
    }

    private Access access(Ctx c, Symbol.Table table) {
        Symbol.Table t = (Symbol.Table) def(table);
        if (inMemory(t)) {
            throw new Unsupported("the table " + t.name() + " in storage here");
        }
        if (t.block != null) {
            throw new Unsupported("tables in blocks");
        }
        TableParam tp = c.tableParams.get(t);
        if (tp != null) {
            return new Access(t, null, tp.slots(), tp.counts());
        }
        if (t.formal()) {
            throw new Unsupported("the formal table " + t.name() + " here");
        }
        if (automatic(t)) {
            List<Symbol.TableItem> items = entryItemList(t.shape);
            int[] slots = new int[items.size()];
            for (int i = 0; i < slots.length; i++) {
                Integer s = c.tableSlots.get(new ItemKey(t, items.get(i)));
                if (s == null) {
                    throw new Unsupported("the table " + t.name() + " here");
                }
                slots[i] = s;
            }
            return new Access(t, null, slots, null);
        }
        TableData td = staticTable(t);
        return new Access(t, td.fields(), null, null);
    }

    /**
     * Pushes the array and the index of an element of a table; returns the kind of the element.
     * For character items the array is a {@code byte[][]} and the caller loads the row.
     */
    private Type elementAddress(Ctx c, Symbol.Table table, Symbol.TableItem item, List<BFormula> subscript,
            BFormula pointer, TableShape owner) {
        if (pointer != null || owner.isType || table == null) {
            throw new Unsupported("tables reached through pointers");
        }
        Access a = access(c, table);
        int i = a.indexOf(item);
        a.load(c.cb, i);
        index(c, a, subscript);
        return a.types[i];
    }

    /** Pushes the entry number (an int) of a subscript, checking the bounds (6.1/C7). */
    private void index(Ctx c, Access a, List<BFormula> subscript) {
        if (subscript == null || subscript.isEmpty()) {
            c.cb.iconst_0();
            return;
        }
        if (intEntryNumber(c, a.table.shape, a::star, subscript)) {
            return;
        }
        entryNumber(c, a.table.shape, a::star, a::count, subscript);
        c.cb.l2i();
    }

    private static final long INDEX_LIMIT = 1L << 30;
    private static final boolean INT_INDEX = Boolean.parseBoolean(System.getProperty("j73.intindex", "true"));

    /**
     * Pushes the entry number of a subscript as an int, when every index is an int, no dimension
     * is a * dimension and the bounds and the number of entries are within 2**30; returns whether it
     * did. Each index is checked by {@code Site.index}.
     */
    private boolean intEntryNumber(Ctx c, TableShape s, java.util.function.IntPredicate star, List<BFormula> subscript) {
        if (!INT_INDEX) {
            return false;
        }
        long total = 1;
        for (int i = 0; i < subscript.size(); i++) {
            Dim d = s.dims.get(i);
            if (star.test(i) || kind(subscript.get(i).type()) != K.I) {
                return false;
            }
            long lo = Dim.ordinal(d.lower());
            long hi = Dim.ordinal(d.upper());
            if (Math.abs(lo) > INDEX_LIMIT || Math.abs(hi) > INDEX_LIMIT) {
                return false;
            }
            total *= d.count();
            if (total > INDEX_LIMIT) {
                return false;
            }
        }
        CodeBuilder cb = c.cb;
        for (int i = 0; i < subscript.size(); i++) {
            Dim d = s.dims.get(i);
            expr(c, subscript.get(i));
            String rest = (subscript.size() > 1 ? " of dimension " + i + " (counted from 0)" : "") + " of " + s.name
                    + " (6.1)";
            StatusList names = d.type() instanceof Type.Status st ? st.list()
                    : subscript.get(i).type() instanceof Type.Status st2 ? st2.list() : null;
            cb.loadConstant((int) Dim.ordinal(d.lower()));
            cb.loadConstant((int) d.count());
            loadSite(cb, site("6.1/C7", "the index ", " is outside the bounds " + d + rest, c.where, names));
            cb.invokestatic(SITE, "index", MethodTypeDesc.of(CD_int, CD_int, CD_int, CD_int, SITE));
            if (i > 0) {
                cb.iadd();
            }
            if (i + 1 < subscript.size()) {
                cb.loadConstant((int) s.dims.get(i + 1).count());
                cb.imul();
            }
        }
        return true;
    }

    /**
     * Pushes the entry number (a long, row-major order) of a subscript, checking the bounds (6.1/C7);
     * {@code count} pushes the number of entries of a dimension (a long).
     */
    private void entryNumber(Ctx c, TableShape s, java.util.function.IntPredicate star,
            java.util.function.ObjIntConsumer<CodeBuilder> count, List<BFormula> subscript) {
        CodeBuilder cb = c.cb;
        for (int i = 0; i < subscript.size(); i++) {
            Dim d = s.dims.get(i);
            expr(c, subscript.get(i));
            convertIndex(c, subscript.get(i).type());
            String rest = (subscript.size() > 1 ? " of dimension " + i + " (counted from 0)" : "") + " of " + s.name
                    + " (6.1)";
            long lower = 0;
            if (star.test(i)) {
                count.accept(cb, i);
                loadSite(cb, site("6.1/C7", "the index ", rest, c.where));
                cb.invokestatic(SITE, "checkStar", MethodTypeDesc.of(CD_long, CD_long, CD_long, SITE));
            } else {
                lower = Dim.ordinal(d.lower());
                long upper = Dim.ordinal(d.upper());
                cb.loadConstant(lower);
                cb.loadConstant(upper);
                StatusList names = d.type() instanceof Type.Status st ? st.list()
                        : subscript.get(i).type() instanceof Type.Status st2 ? st2.list() : null;
                loadSite(cb, site("6.1/C7", "the index ", " is outside the bounds " + d + rest, c.where, names));
                cb.invokestatic(SITE, "check", MethodTypeDesc.of(CD_long, CD_long, CD_long, CD_long, SITE));
            }
            if (lower != 0) {
                cb.loadConstant(lower);
                cb.lsub();
            }
            if (i > 0) {
                cb.ladd();
            }
            if (i + 1 < subscript.size()) {
                count.accept(cb, i + 1);
                cb.lmul();
            }
        }
    }

    private void convertIndex(Ctx c, Type t) {
        K k = kind(t);
        if (k == K.I) {
            c.cb.i2l();
        } else if (k != K.J) {
            throw new Unsupported("an index of type " + t);
        }
    }

    // ================================================================== data in storage (the flat memory)

    /**
     * The data objects whose storage a program can observe, which live in the word memory with the
     * interpreter's layout: those LOC (6.3.1) or REP (6.1, 6.2) is applied to, or to a table or
     * block containing them, those an overlay-declaration names (2.6), and tables with items that
     * share bits (2.1.2.4). Blocks and their components always live there.
     */
    private void findResidents() {
        List<BRoutine> all = new ArrayList<>(prog.routines.values());
        if (prog.main != null && !all.contains(prog.main)) {
            all.add(prog.main);
        }
        Walk w = new Walk() {
            @Override
            void formula(BFormula f) {
                if (f instanceof BFormula.Intrinsic i && i.function() == TokenKind.LOC && !i.arguments().isEmpty()) {
                    reside(i.arguments().getFirst());
                } else if (f instanceof BFormula.Rep r) {
                    reside(r.operand());
                }
                super.formula(f);
            }
        };
        for (BRoutine r : all) {
            w.routine(r);
        }
        for (BFormula q : queries) {
            w.formula(q);
        }
        List<Scope> scopes = new ArrayList<>(prog.scopes);
        for (BRoutine r : all) {
            scopes.add(r.scope());
        }
        for (Scope s : scopes) {
            if (s != null && !s.overlays.isEmpty()) {
                for (Symbol sym : storage().overlayMembers(s)) {
                    if (sym instanceof Symbol.Data d) {
                        residents.add(def(d));
                    }
                }
            }
        }
        for (Scope s : scopes) {
            if (s == null) {
                continue;
            }
            for (Symbol sym : s.symbols()) {
                if (sym instanceof Symbol.Table t && t.shape != null && t.shape.sharesBits(m.bitsInWord)) {
                    residents.add(def(t));
                }
            }
        }
        residentReferences(all);
        for (Symbol r : residents) {
            if (r instanceof Symbol.Table t && t.shape.starDimensions() && residentValue(t)) {
                throw new Unsupported("the formal table " + t.name() + " with * dimensions and storage of its own");
            }
        }
    }

    /**
     * Adds the formal items bound by reference and the formal tables whose actual parameters all
     * live in the memory, at every call of every subroutine the formal can belong to (also through
     * formal subroutines). Such a formal parameter is passed as the first word of its actual
     * parameter: a formal bound by reference then denotes the actual parameter itself (3.3), and a
     * table bound by value or result is copied within the memory. An actual parameter that is
     * itself such a formal parameter counts as in the memory, so the step is repeated until
     * nothing changes.
     */
    private void residentReferences(List<BRoutine> all) {
        Map<Symbol.Data, List<BFormula>> bound = new java.util.LinkedHashMap<>();
        Walk w = new Walk() {
            @Override
            void call(Symbol.Subroutine callee, List<BFormula> ins, List<BFormula> outs) {
                for (Symbol.Subroutine target : subArgs.targets(callee)) {
                    collect(target.inputs, ins);
                    collect(target.outputs, outs);
                }
                super.call(callee, ins, outs);
            }

            private void collect(List<Symbol.Subroutine.Param> formals, List<BFormula> actuals) {
                for (int i = 0; i < Math.min(formals.size(), actuals.size()); i++) {
                    if (formals.get(i).symbol instanceof Symbol.Data d
                            && (d instanceof Symbol.Item && refBound(d) || d instanceof Symbol.Table)) {
                        bound.computeIfAbsent((Symbol.Data) def(d), k -> new ArrayList<>()).add(actuals.get(i));
                    }
                }
            }
        };
        for (BRoutine r : all) {
            w.routine(r);
        }
        for (BFormula q : queries) {
            w.formula(q);
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (Map.Entry<Symbol.Data, List<BFormula>> e : bound.entrySet()) {
                if (!residents.contains(e.getKey())
                        && e.getValue().stream().allMatch(a -> boundInMemory(e.getKey(), a))) {
                    residents.add(e.getKey());
                    changed = true;
                }
            }
        }
    }

    /** Whether an actual parameter can be passed as the first word of its place to a formal parameter in the memory. */
    private boolean boundInMemory(Symbol.Data formal, BFormula a) {
        try {
            if (formal instanceof Symbol.Table) {
                return a instanceof BFormula.TableRef r && r.subscript() == null && r.pointer() == null
                        && r.table() != null && inMemory(r.table());
            }
            return storageReference(null, a, ((Symbol.Item) formal).type) && wordAligned(a);
        } catch (Unsupported e) {
            return false;
        }
    }

    /**
     * Whether a place in the memory that {@link #storageReference} accepts starts at a word for
     * every subscript: not an entry or an item of a tight table, whose entries share words.
     */
    private static boolean wordAligned(BFormula a) {
        return switch (a) {
            case BFormula.TableItemRef r -> !r.item().owner.tight();
            case BFormula.TableRef r -> r.table() != null && !r.table().shape.tight();
            default -> true;
        };
    }

    /** The definition of the subroutine of which a data object is a formal parameter. */
    private Symbol.Subroutine formalOwner(Symbol.Data d) {
        Symbol.Subroutine o = Captures.owner(d);
        if (o == null) {
            return null;
        }
        BRoutine r = prog.routine(o);
        return r == null ? o : r.subroutine();
    }

    /**
     * Whether a formal parameter denotes its actual parameter (reference binding, 3.3): a table
     * unless BYVAL or BYRES is given, an item only with BYREF.
     */
    private boolean refBound(Symbol.Data formal) {
        Symbol.Subroutine o = formalOwner(formal);
        String b = o == null ? null : binding(o, formal);
        if (formal instanceof Symbol.Table) {
            return !"BYVAL".equals(b) && !"BYRES".equals(b);
        }
        return "BYREF".equals(b);
    }

    /** Whether a formal parameter bound by reference lives in the memory: its JVM parameter is the first word of the actual. */
    private boolean residentRef(Symbol.Data d) {
        Symbol.Data x = def(d);
        return x.formal() && residents.contains(x) && refBound(x);
    }

    /** Whether a formal parameter with storage of its own (value, value-result or result binding) lives in the memory. */
    private boolean residentValue(Symbol.Data d) {
        Symbol.Data x = def(d);
        return x.formal() && residents.contains(x) && !refBound(x);
    }

    private void reside(BFormula f) {
        switch (f) {
            case BFormula.ItemRef r when r.pointer() == null -> residents.add(def(r.item()));
            case BFormula.TableItemRef r when r.item().table != null && !r.item().owner.isType ->
                    residents.add(def(r.item().table));
            case BFormula.TableRef r when r.table() != null -> residents.add(def(r.table()));
            case BFormula.BlockRef r -> residents.add(def(r.block()));
            default -> {
            }
        }
    }

    private StaticStorage storage() {
        if (staticStorage == null) {
            staticStorage = storageMaker.get();
        }
        return staticStorage;
    }

    /** Whether a data object lives in the word memory. */
    private boolean inMemory(Symbol.Data d) {
        Symbol.Data x = def(d);
        return x.block != null || x instanceof Symbol.Block || residents.contains(x);
    }

    /**
     * A variable in the memory: its type, the width of its field and how to push its bit address (a
     * long). {@code step} is the distance between its words, in words: 1, except for an entry of a
     * parallel table as a whole (2.1.2.2).
     */
    private record MemPlace(Type type, long width, Runnable bit, Runnable word, long offset, long step) {
        MemPlace(Type type, long width, Runnable bit, Runnable word, long offset) {
            this(type, width, bit, word, offset, 1);
        }

        /** A place whose bit address is only known when the program runs. */
        MemPlace(Type type, long width, Runnable bit) {
            this(type, width, bit, null, 0);
        }
    }

    /**
     * A place at a known number of bits ({@code offset}) after the start of a word, which
     * {@code word} pushes (a long). Such a place is read and written without computing its bit
     * address (see {@link #fieldGet}).
     */
    private MemPlace at(Ctx c, Type type, long width, Runnable word, long offset) {
        return new MemPlace(type, width, () -> {
            word.run();
            wordToBit(c.cb);
            addConstant(c.cb, offset);
        }, word, offset);
    }

    private void mem(CodeBuilder cb) {
        if (!memUsed) {
            memUsed = true;
            clb.withField("$mem", MEMORY, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC);
        }
        cb.getstatic(PROG, "$mem", MEMORY);
    }

    /**
     * The place of a variable in the memory, or null if it is not in the memory. With no method
     * being generated ({@code c} null) only the type and width of the place are of use.
     */
    private MemPlace memPlace(Ctx c, BFormula f) {
        CodeBuilder cb = c == null ? null : c.cb;
        int w = m.bitsInWord;
        switch (f) {
            case BFormula.ItemRef r -> {
                Symbol.Item x = (Symbol.Item) def(r.item());
                if (r.pointer() == null && !inMemory(x)) {
                    return null;
                }
                return at(c, x.type, types.storageBits(x.type), () -> dataWord(c, x, r.pointer()), 0);
            }
            case BFormula.TableItemRef r -> {
                Symbol.TableItem item = r.item();
                TableShape shape;
                Runnable base;
                if (item.owner.isType) {
                    if (r.pointer() == null) {
                        throw new Unsupported("an item of a table type without a pointer");
                    }
                    shape = ((Type.Pointer) r.pointer().type()).target().type().table;
                    base = () -> deref(c, r.pointer(), r.span());
                } else {
                    Symbol.Table t = (Symbol.Table) def(item.table);
                    if (r.pointer() == null && !inMemory(t)) {
                        return null;
                    }
                    shape = t.shape;
                    base = () -> dataWord(c, t, r.pointer());
                }
                if (shape.parallel() || !shape.tight()) {
                    return at(c, item.type, storage().itemWidth(item), () -> {
                        base.run();
                        int b = c.local(TypeKind.LONG);
                        cb.lstore(b);
                        memEntryNumber(c, shape, r.subscript());
                        int k = c.local(TypeKind.LONG);
                        cb.lstore(k);
                        if (shape.parallel()) {
                            // base + item.word * n + k
                            cb.lload(b);
                            addConstant(cb, (long) item.word * Math.max(entries(shape), 1));
                            cb.lload(k);
                            cb.ladd();
                        } else {
                            entryWord(c, shape, b, k);
                        }
                    }, shape.parallel() ? item.bit : (long) item.word * w + item.bit);
                }
                return new MemPlace(item.type, storage().itemWidth(item), () -> {
                    base.run();
                    int b = c.local(TypeKind.LONG);
                    cb.lstore(b);
                    memEntryNumber(c, shape, r.subscript());
                    int k = c.local(TypeKind.LONG);
                    cb.lstore(k);
                    itemBit(c, shape, b, k, item);
                });
            }
            case BFormula.TableRef r -> {
                if (r.table() == null) {
                    return null;
                }
                Symbol.Table t = (Symbol.Table) def(r.table());
                if (r.pointer() == null && !inMemory(t)) {
                    return null;
                }
                return tablePlace(c, t.shape, () -> dataWord(c, t, r.pointer()), r.subscript(), r.type());
            }
            case BFormula.Deref d -> {
                Symbol.TypeName tn = ((Type.Pointer) d.pointer().type()).target().type();
                return switch (tn.typeKind) {
                    case ITEM -> at(c, tn.itemType, types.storageBits(tn.itemType),
                            () -> deref(c, d.pointer(), d.span()), 0);
                    case BLOCK -> at(c, d.type(), storage().blockWords(tn.block.contents()) * w,
                            () -> deref(c, d.pointer(), d.span()), 0);
                    case TABLE -> tablePlace(c, tn.table, () -> deref(c, d.pointer(), d.span()), d.subscript(), d.type());
                };
            }
            case BFormula.BlockRef r -> {
                Symbol.Block b = (Symbol.Block) def(r.block());
                return at(c, r.type(), storage().blockWords(b.shape.contents()) * w, () -> dataWord(c, b, r.pointer()), 0);
            }
            default -> {
                return null;
            }
        }
    }

    /** The place of a table in the memory, or of one of its entries (its unnamed item or the entry as a whole). */
    private MemPlace tablePlace(Ctx c, TableShape s, Runnable base, List<BFormula> subscript, Type type) {
        CodeBuilder cb = c == null ? null : c.cb;
        int w = m.bitsInWord;
        if (subscript == null || subscript.isEmpty()) {
            if (s.starDimensions()) {
                throw new Unsupported("a table with * dimensions in storage as a whole");
            }
            return at(c, type, storage().tableBits(s), base, 0);
        }
        TableShape e = s.entryShape();
        long width;
        long step = 1;
        if (e.entryType != null) {
            width = storage().entryWidth(s);
        } else {
            if (s.parallel() && storage().wordsPerEntry(s) > 1) {
                step = Math.max(entries(s), 1);
            }
            width = s.tight() ? s.bitsPerEntry : (long) storage().wordsPerEntry(s) * w;
        }
        if (s.parallel() || !s.tight()) {
            MemPlace p = at(c, type, width, () -> {
                base.run();
                int b = c.local(TypeKind.LONG);
                cb.lstore(b);
                memEntryNumber(c, s, subscript);
                int k = c.local(TypeKind.LONG);
                cb.lstore(k);
                if (s.parallel()) {
                    cb.lload(b);
                    cb.lload(k);
                    cb.ladd();
                } else {
                    entryWord(c, s, b, k);
                }
            }, !s.parallel() && e.entryType != null && e.specified
                    ? (long) e.entryWord * w + (e.entryStarBit ? 0 : e.entryBit) : 0);
            return new MemPlace(p.type(), p.width(), p.bit(), p.word(), p.offset(), step);
        }
        return new MemPlace(type, width, () -> {
            base.run();
            int b = c.local(TypeKind.LONG);
            cb.lstore(b);
            memEntryNumber(c, s, subscript);
            int k = c.local(TypeKind.LONG);
            cb.lstore(k);
            if (s.parallel()) {
                // (base + k) * w
                cb.lload(b);
                cb.lload(k);
                cb.ladd();
                wordToBit(cb);
            } else {
                entryBit(c, s, b, k);
                if (e.entryType != null && e.specified) {
                    addConstant(cb, (long) e.entryWord * w + (e.entryStarBit ? 0 : e.entryBit));
                }
            }
        });
    }

    /** Pushes the bit address of entry k of a serial or tight table at word {@code base} (Storage.entryBit). */
    private void entryBit(Ctx c, TableShape s, int base, int k) {
        CodeBuilder cb = c.cb;
        int w = m.bitsInWord;
        if (s.tight()) {
            long perWord = Math.max(1, w / Math.max(1, s.bitsPerEntry));
            // (base + k / perWord) * w + (k % perWord) * bitsPerEntry
            cb.lload(base);
            cb.lload(k);
            cb.loadConstant(perWord);
            cb.ldiv();
            cb.ladd();
            wordToBit(cb);
            cb.lload(k);
            cb.loadConstant(perWord);
            cb.lrem();
            cb.loadConstant((long) s.bitsPerEntry);
            cb.lmul();
            cb.ladd();
            return;
        }
        // (base + k * wordsPerEntry) * w
        entryWord(c, s, base, k);
        wordToBit(cb);
    }

    /** Pushes the first word of entry k of a serial table that is not tight, at word {@code base}. */
    private void entryWord(Ctx c, TableShape s, int base, int k) {
        CodeBuilder cb = c.cb;
        cb.lload(base);
        cb.lload(k);
        cb.loadConstant((long) storage().wordsPerEntry(s));
        cb.lmul();
        cb.ladd();
    }

    /** Pushes the bit address of an item of entry k of a table at word {@code base} (Storage.itemPlace). */
    private void itemBit(Ctx c, TableShape s, int base, int k, Symbol.TableItem item) {
        CodeBuilder cb = c.cb;
        int w = m.bitsInWord;
        if (s.parallel()) {
            // (base + item.word * n + k) * w + item.bit
            cb.lload(base);
            addConstant(cb, (long) item.word * Math.max(entries(s), 1));
            cb.lload(k);
            cb.ladd();
            wordToBit(cb);
            addConstant(cb, item.bit);
            return;
        }
        entryBit(c, s, base, k);
        addConstant(cb, (long) item.word * w + item.bit);
    }

    private static void addConstant(CodeBuilder cb, long n) {
        if (n != 0) {
            cb.loadConstant(n);
            cb.ladd();
        }
    }

    private void wordToBit(CodeBuilder cb) {
        cb.loadConstant((long) m.bitsInWord);
        cb.lmul();
    }

    /** Pushes the entry number (a long) of a subscript of a table in the memory, checking the bounds (6.1/C7). */
    private void memEntryNumber(Ctx c, TableShape s, List<BFormula> subscript) {
        if (subscript == null || subscript.isEmpty()) {
            c.cb.lconst_0();
            return;
        }
        entryNumber(c, s, d -> s.dims.get(d).star(), (cb, d) -> memCount(c, s, d), subscript);
    }

    /** Pushes the number of entries (a long) of a dimension of a table in the memory. */
    private void memCount(Ctx c, TableShape s, int d) {
        if (!s.dims.get(d).star()) {
            c.cb.loadConstant(s.dims.get(d).count());
            return;
        }
        int[] counts = c.memCounts.get(s);
        if (counts == null) {
            throw new Unsupported("a table with * dimensions in storage of an enclosing subroutine");
        }
        c.cb.lload(counts[d]);
    }

    /** Pushes the first word (a long) of a data object in the memory, or of a component of a block a pointer designates. */
    private void dataWord(Ctx c, Symbol.Data d, BFormula pointer) {
        CodeBuilder cb = c.cb;
        if (d.block != null && pointer != null) {
            deref(c, pointer, pointer.span());
            addConstant(cb, storage().offsetInType(d.block) + storage().componentOffset(d));
            return;
        }
        if (pointer != null) {
            throw new Unsupported("a pointer-qualified data object outside a block");
        }
        Symbol.Data outer = d;
        while (outer.block != null && outer.block.symbol != null) {
            outer = outer.block.symbol;
        }
        if (outer.block != null) {
            throw new Unsupported(d.name() + " belongs to a block type and needs a dereference");
        }
        if (outer.formal()) {
            if (residentRef(outer)) {
                // the first word of the actual parameter, passed to the invocation
                Integer slot = c.memRefs.get(def(outer));
                if (slot == null) {
                    throw new Unsupported("the formal parameter " + outer.name() + " in storage of an enclosing subroutine");
                }
                cb.lload(slot);
                return;
            }
            if (!residentValue(outer)) {
                throw new Unsupported("a formal parameter in storage");
            }
            autoWord(c, d);
            return;
        }
        if (automatic(outer)) {
            autoWord(c, d);
            return;
        }
        long word;
        try {
            word = storage().dataWord(d);
        } catch (IllegalArgumentException e) {
            throw new Unsupported("the data object " + d.name() + " in storage: " + e.getMessage());
        }
        cb.loadConstant(word);
    }

    /** Pushes the word (a long) a pointer designates, checking that it can be dereferenced (6.1/C17, C18). */
    private void deref(Ctx c, BFormula pointer, Span at) {
        CodeBuilder cb = c.cb;
        mem(cb);
        expr(c, pointer);
        // LOCSINWORD is a power of two on most machines: then the check needs no division
        boolean shifts = Integer.bitCount(m.locsInWord) == 1;
        if (shifts) {
            cb.loadConstant(Integer.numberOfTrailingZeros(m.locsInWord));
            cb.loadConstant((long) m.locsInWord - 1);
        } else {
            cb.loadConstant(m.locsInWord);
        }
        // the position of the dereference, as the interpreter reports it
        String where = at != null ? where(at) : c.where;
        loadSite(cb, site("6.1/C18", "a NULL pointer cannot be dereferenced (6.1)", "", where));
        loadSite(cb, site("6.1/C17", "the pointer value ", " is not the address of a word of storage (6.1)", where));
        if (shifts) {
            cb.invokevirtual(MEMORY, "wordOf", MethodTypeDesc.of(CD_long, CD_long, CD_int, CD_long, SITE, SITE));
        } else {
            cb.invokevirtual(MEMORY, "word", MethodTypeDesc.of(CD_long, CD_long, CD_int, SITE, SITE));
        }
    }

    /**
     * Pushes the bits of a field of at most 64 bits in the memory (a long), as an unsigned or a
     * two's complement number. A field at a known place in one word costs an array access, a
     * shift and a mask; other fields at a known place are read word by word.
     */
    private void fieldGet(Ctx c, MemPlace p, boolean signed) {
        CodeBuilder cb = c.cb;
        int n = fieldWidth(p);
        int w = m.bitsInWord;
        mem(cb);
        if (p.word() == null) {
            p.bit().run();
            cb.loadConstant(n);
            cb.invokevirtual(MEMORY, signed ? "getSigned" : "get", MethodTypeDesc.of(CD_long, CD_long, CD_int));
            return;
        }
        int b = fieldWord(cb, p);
        if (n >= 1 && b + n <= w) {
            if (signed) {
                cb.loadConstant(64 - w + b);
                cb.loadConstant(64 - n);
                cb.invokevirtual(MEMORY, "getSigned1", MethodTypeDesc.of(CD_long, CD_long, CD_int, CD_int));
            } else {
                cb.loadConstant(w - b - n);
                cb.loadConstant(n >= 64 ? -1L : (1L << n) - 1);
                cb.invokevirtual(MEMORY, "get1", MethodTypeDesc.of(CD_long, CD_long, CD_int, CD_long));
            }
            return;
        }
        cb.loadConstant(b);
        cb.loadConstant(n);
        cb.invokevirtual(MEMORY, signed ? "getSignedAt" : "getAt", MethodTypeDesc.of(CD_long, CD_long, CD_int, CD_int));
    }

    /** Stores the low bits of a long, pushed by {@code value}, in a field of at most 64 bits in the memory. */
    private void fieldSet(Ctx c, MemPlace p, Runnable value) {
        CodeBuilder cb = c.cb;
        int n = fieldWidth(p);
        int w = m.bitsInWord;
        mem(cb);
        if (p.word() == null) {
            p.bit().run();
            value.run();
            cb.loadConstant(n);
            cb.invokevirtual(MEMORY, "set", MethodTypeDesc.of(CD_void, CD_long, CD_long, CD_int));
            return;
        }
        int b = fieldWord(cb, p);
        if (n >= 1 && b + n <= w) {
            value.run();
            cb.loadConstant(w - b - n);
            cb.loadConstant(n >= 64 ? -1L : (1L << n) - 1);
            cb.invokevirtual(MEMORY, "set1", MethodTypeDesc.of(CD_void, CD_long, CD_long, CD_int, CD_long));
            return;
        }
        cb.loadConstant(b);
        value.run();
        cb.loadConstant(n);
        cb.invokevirtual(MEMORY, "setAt", MethodTypeDesc.of(CD_void, CD_long, CD_int, CD_long, CD_int));
    }

    /** Pushes the word in which a field at a known place starts, and returns the bit of the word it starts at. */
    private int fieldWord(CodeBuilder cb, MemPlace p) {
        p.word().run();
        addConstant(cb, p.offset() / m.bitsInWord);
        return (int) (p.offset() % m.bitsInWord);
    }

    /**
     * Pushes the value of a variable in the memory that may be undefined, an output parameter on entry
     * or on exit (2.1, 3.3): bits that represent no floating value do not stop the program.
     */
    private void memLoadRaw(Ctx c, MemPlace p) {
        K k = kind(p.type());
        if (!(p.type() instanceof Type.Float) || mil1750a) {
            memLoad(c, p);
            return;
        }
        mem(c.cb);
        p.bit().run();
        c.cb.loadConstant(fieldWidth(p));
        c.cb.invokevirtual(MEMORY, k == K.F ? "getFloatRaw" : "getDoubleRaw",
                MethodTypeDesc.of(k == K.F ? CD_float : CD_double, CD_long, CD_int));
    }

    /** Pushes the value of an actual output parameter on entry; it may be undefined (2.1). */
    private void outputValue(Ctx c, BFormula a, Type formal) {
        MemPlace mp = a.type() instanceof Type.Float && types.equivalent(a.type(), formal) ? memPlace(c, a) : null;
        if (mp != null) {
            memLoadRaw(c, mp);
        } else {
            expr(c, a);
        }
    }

    /** Pushes the value of a variable in the memory, in the representation of its type. */
    private void memLoad(Ctx c, MemPlace p) {
        CodeBuilder cb = c.cb;
        K k = kind(p.type());
        if (k == K.C) {
            mem(cb);
            p.bit().run();
            cb.loadConstant(p.width());
            cb.loadConstant(m.bitsInByte);
            cb.invokevirtual(MEMORY, "getChars", MethodTypeDesc.of(BYTES, CD_long, CD_long, CD_int));
            return;
        }
        int width = fieldWidth(p);
        if (p.type() instanceof Type.Fixed ft) {
            // the field holds width-1-scale fraction bits; a value of the type has ff(t) of them
            fieldGet(c, p, true);
            fixedRescale(c, width - 1 - ft.scale(), ff(ft), 'T');
            return;
        }
        boolean f1750 = mil1750a && p.type() instanceof Type.Float;
        if (f1750 || k == K.F || k == K.D) {
            // the place of the field: its bit address, or its word and the bit within the word
            mem(cb);
            MethodTypeDesc at;
            if (p.word() == null) {
                p.bit().run();
                at = MethodTypeDesc.of(CD_void, CD_long, CD_int);
            } else {
                cb.loadConstant(fieldWord(cb, p));
                at = MethodTypeDesc.of(CD_void, CD_long, CD_int, CD_int);
            }
            String suffix = p.word() == null ? "" : "At";
            cb.loadConstant(width);
            if (f1750) {
                cb.loadConstant(digits((Type.Float) p.type()));
                cb.invokevirtual(MEMORY, "getFloat1750" + suffix, at.insertParameterTypes(at.parameterCount(), CD_int)
                        .changeReturnType(CD_double));
            } else {
                // an infinity or a NaN is no value of the type
                loadSite(cb, site(null, "the bits ", " do not represent a floating value", c.where));
                cb.invokevirtual(MEMORY, (k == K.F ? "getFloat" : "getDouble") + suffix,
                        at.insertParameterTypes(at.parameterCount(), SITE).changeReturnType(k.tk().upperBound()));
            }
            return;
        }
        boolean signed = p.type() instanceof Type.Int i ? i.signed()
                : p.type() instanceof Type.Status s && s.list().signed();
        fieldGet(c, p, signed);
        if (k == K.I) {
            cb.l2i();
        }
    }

    /** Stores a value (pushed by {@code value}, in the representation of the place's type) in the memory. */
    private void memStore(Ctx c, MemPlace p, Runnable value) {
        CodeBuilder cb = c.cb;
        K k = kind(p.type());
        if (k == K.C) {
            mem(cb);
            p.bit().run();
            value.run();
            cb.loadConstant(p.width());
            cb.loadConstant(m.bitsInByte);
            cb.invokevirtual(MEMORY, "setChars", MethodTypeDesc.of(CD_void, CD_long, BYTES, CD_long, CD_int));
            return;
        }
        int width = fieldWidth(p);
        boolean f1750 = mil1750a && p.type() instanceof Type.Float;
        if (f1750 || k == K.F || k == K.D) {
            mem(cb);
            MethodTypeDesc at;
            if (p.word() == null) {
                p.bit().run();
                at = MethodTypeDesc.of(CD_void, CD_long);
            } else {
                cb.loadConstant(fieldWord(cb, p));
                at = MethodTypeDesc.of(CD_void, CD_long, CD_int);
            }
            String suffix = p.word() == null ? "" : "At";
            int np = at.parameterCount();
            value.run();
            cb.loadConstant(width);
            if (f1750) {
                cb.loadConstant(digits((Type.Float) p.type()));
                cb.invokevirtual(MEMORY, "setFloat1750" + suffix, at.insertParameterTypes(np, CD_double, CD_int, CD_int));
            } else if (k == K.F) {
                cb.invokevirtual(MEMORY, "setFloat" + suffix, at.insertParameterTypes(np, CD_float, CD_int));
            } else {
                cb.invokevirtual(MEMORY, "setDouble" + suffix, at.insertParameterTypes(np, CD_double, CD_int));
            }
            return;
        }
        fieldSet(c, p, () -> {
            value.run();
            if (k == K.I) {
                cb.i2l();
            }
            if (p.type() instanceof Type.Fixed ft) {
                fixedRescale(c, ff(ft), width - 1 - ft.scale(), 'T');
            }
        });
    }

    private static int fieldWidth(MemPlace p) {
        if (p.width() > 64) {
            throw new Unsupported("a field of more than 64 bits");
        }
        return (int) p.width();
    }

    /** Copies the bits of a table, entry or block in the memory to others of the same layout (4.1). */
    private void memCopy(Ctx c, MemPlace from, List<MemPlace> to) {
        CodeBuilder cb = c.cb;
        from.bit().run();
        int src = c.local(TypeKind.LONG);
        cb.lstore(src);
        for (MemPlace t : to) {
            if (from.step() != 1 || t.step() != 1) {
                mem(cb);
                cb.lload(src);
                cb.loadConstant(from.step());
                t.bit().run();
                cb.loadConstant(t.step());
                cb.loadConstant((int) (from.width() / m.bitsInWord));
                cb.invokevirtual(MEMORY, "copyEntry",
                        MethodTypeDesc.of(CD_void, CD_long, CD_long, CD_long, CD_long, CD_int));
                continue;
            }
            mem(cb);
            cb.lload(src);
            t.bit().run();
            cb.loadConstant(from.width());
            cb.invokevirtual(MEMORY, "copy", MethodTypeDesc.of(CD_void, CD_long, CD_long, CD_long));
        }
    }

    /** The memory of the program, with the static data in storage allocated and preset at compile time. */
    private void initMemory(CodeBuilder cb) {
        int locBits = 63 - Long.numberOfLeadingZeros(Math.max(1, m.locsInWord));
        cb.new_(MEMORY);
        cb.dup();
        cb.loadConstant(m.bitsInWord);
        cb.loadConstant(m.bitsInPointer - locBits);
        cb.invokespecial(MEMORY, "<init>", MethodTypeDesc.of(CD_void, CD_int, CD_int));
        cb.putstatic(PROG, "$mem", MEMORY);
        // the regions of overlay-declarations with an absolute address (2.6), before anything else
        List<long[]> regions = storage().absoluteRegions();
        for (long[] r : regions) {
            cb.getstatic(PROG, "$mem", MEMORY);
            cb.loadConstant(r[0]);
            cb.loadConstant((long) r.length - 1);
            cb.invokevirtual(MEMORY, "reserve", MethodTypeDesc.of(CD_void, CD_long, CD_long));
        }
        long[] image = storage().image();
        for (int at = 0; at < image.length; at += org.j73.rt.Tables.LONGS) {
            String part = org.j73.rt.Tables.encode(image, at, Math.min(image.length, at + org.j73.rt.Tables.LONGS));
            cb.getstatic(PROG, "$mem", MEMORY);
            cb.loadConstant(1L + at);
            cb.loadConstant(part);
            cb.invokevirtual(MEMORY, "load", MethodTypeDesc.of(CD_void, CD_long, CD_String));
        }
        for (long[] r : regions) {
            long[] words = java.util.Arrays.copyOfRange(r, 1, r.length);
            for (int at = 0; at < words.length; at += org.j73.rt.Tables.LONGS) {
                String part = org.j73.rt.Tables.encode(words, at, Math.min(words.length, at + org.j73.rt.Tables.LONGS));
                cb.getstatic(PROG, "$mem", MEMORY);
                cb.loadConstant(r[0] + at);
                cb.loadConstant(part);
                cb.invokevirtual(MEMORY, "place", MethodTypeDesc.of(CD_void, CD_long, CD_String));
            }
        }
    }

    // ================================================================== formulas (5, 6)

    /** Pushes the value of a formula, in the representation of its type. */
    private void expr(Ctx c, BFormula x) {
        CodeBuilder cb = c.cb;
        if (x.type() instanceof Type.Fixed ft && fixedComposite(x)) {
            // the representation of the type; extra bits of an exact product are truncated, as a
            // place of the type without a round-or-truncate attribute stores them
            fixedRescale(c, fixedExpr(c, x), ff(ft), 'T');
            return;
        }
        Value v = x.value();
        if (v != null && !(x instanceof BFormula.Call) && isScalar(x.type())) {
            pushConstant(cb, v, x.type(), kind(x.type()));
            return;
        }
        Integer spilled = c.spills.get(x);
        if (spilled != null) {
            cb.loadLocal(kind(x.type()).tk(), spilled);
            return;
        }
        if (x instanceof BFormula.ItemRef || x instanceof BFormula.TableItemRef || x instanceof BFormula.Deref
                || (x instanceof BFormula.TableRef tr && tr.subscript() != null)) {
            MemPlace mp = memPlace(c, x);
            if (mp != null) {
                memLoad(c, mp);
                return;
            }
        }
        switch (x) {
            case BFormula.Literal l -> pushConstant(cb, l.value(), l.type(), kind(l.type()));
            case BFormula.Rep r -> {
                MemPlace p = memPlace(c, r.operand());
                if (p == null) {
                    throw new Unsupported("REP of a formula that is not in storage");
                }
                fieldGet(c, p, false);
            }
            case BFormula.ItemRef r -> {
                if (r.pointer() != null) {
                    throw new Unsupported("pointer-qualified items");
                }
                Symbol.Item it = r.item();
                loadItem(c, itemLoc(c, it), it.type);
            }
            case BFormula.TableItemRef r -> loadElement(cb, elementAddress(c, r.item().table, r.item(), r.subscript(),
                    r.pointer(), r.item().owner));
            case BFormula.TableRef r when r.subscript() != null && r.table().shape.entryShape().entryType != null ->
                    loadElement(cb, elementAddress(c, r.table(), null, r.subscript(), r.pointer(), r.table().shape));
            case BFormula.LetterRef l -> {
                Integer slot = c.letters.get(l.letter());
                if (slot == null) {
                    throw new Unsupported("a control letter outside its loop");
                }
                cb.loadLocal(kind(l.type()).tk(), slot);
            }
            case BFormula.FunctionResult r -> {
                if (c.sub == null || r.function() != c.sub) {
                    throw new Unsupported("the result of an enclosing function");
                }
                cb.iconst_1();
                cb.istore(c.flagSlot);
                cb.loadLocal(kind(r.function().result).tk(), c.resultSlot);
            }
            case BFormula.Call call -> call(c, call.function(), call.inputs(), call.outputs(), null, true);
            case BFormula.Intrinsic i -> intrinsic(c, i);
            case BFormula.MachineParameter p -> pushConstant(cb, p.value(), p.type(), kind(p.type()));
            case BFormula.Unary u -> unary(c, u);
            case BFormula.Binary b -> binary(c, b);
            case BFormula.Convert cv -> {
                Type from = cv.operand().type();
                if (from instanceof Type.RealLiteral || from instanceof Type.StatusConstant) {
                    pushConstant(cb, cv.value(), cv.type(), kind(cv.type()));
                    return;
                }
                if (cv.target() instanceof Type.Char t1 && t1.size() == 1
                        && cv.operand() instanceof BFormula.Intrinsic bi && bi.function() == TokenKind.BYTE
                        && bi.arguments().get(0).type() instanceof Type.Char ct) {
                    // (* C 1 *)(BYTE(S, F, N)): only the first character of the substring
                    expr(c, bi.arguments().get(0));
                    exprLong(c, bi.arguments().get(1));
                    exprLong(c, bi.arguments().get(2));
                    substringSites(c, ct.size(), false, false);
                    cb.invokestatic(CHARS, "first", MethodTypeDesc.of(BYTES, BYTES, CD_long, CD_long, SITE, SITE));
                    return;
                }
                if (from instanceof Type.Fixed && fixedComposite(cv.operand())) {
                    // the exact value, which can have more fraction bits than its type (5.1.3)
                    fixedConversion(c, from, cv.target(), fixedExpr(c, cv.operand()), cv.rounding(), false);
                    return;
                }
                expr(c, cv.operand());
                convert(c, from, cv.target(), cv.rounding(), false);
            }
            case BFormula.Implicit i -> {
                expr(c, i.operand());
                convert(c, i.operand().type(), i.type(), ' ', true);
            }
            default -> throw new Unsupported("the formula " + x.getClass().getSimpleName());
        }
    }

    private static boolean isScalar(Type t) {
        return t instanceof Type.Int || t instanceof Type.Status || t instanceof Type.Bit || t instanceof Type.Float
                || t instanceof Type.Char || t instanceof Type.Pointer || t instanceof Type.NullPointer
                || t instanceof Type.Fixed;
    }

    private String rangeSite(Type t, String where, String section) {
        return site(section.equals("5.1.1") ? "5.1.1/C1" : section.equals("5.1.2") ? "5.1.2/C1" : "5.1.3/C1",
                "the value ", " is outside the range of " + t + " (" + section + ")", where);
    }

    private String conversionSite(Type from, Type to, String where) {
        if (to instanceof Type.Int) {
            return site("7.0", "the value ", " is not in the range of " + to + ", so the conversion is illegal (7.0)",
                    where);
        }
        return site("7.0", "the value ", " is not in the range of " + to + " (7.0)", where);
    }

    private static boolean fullRange(Type.Int t) {
        return t.signed() && t.size() >= 63;
    }

    /** Checks the value on the stack, in the representation of {@code t}, against the range of {@code t}. */
    private void checkIntRange(Ctx c, Type.Int t, String site) {
        if (kind(t) == K.I) {
            if (t.signed() && t.size() == 31) {
                return;
            }
            CodeBuilder cb = c.cb;
            cb.loadConstant(t.signed() ? Machine.minInt(t.size()).intValue() : 0);
            cb.loadConstant(Machine.maxInt(t.size()).intValue());
            loadSite(cb, site);
            cb.invokestatic(SITE, "check", MethodTypeDesc.of(CD_int, CD_int, CD_int, CD_int, SITE));
            return;
        }
        checkLongRange(c, t, site);
    }

    /** Checks a long on the stack against the range of {@code t}. */
    private void checkLongRange(Ctx c, Type.Int t, String site) {
        if (fullRange(t)) {
            return;
        }
        CodeBuilder cb = c.cb;
        cb.loadConstant(t.signed() ? Machine.minInt(t.size()).longValue() : 0L);
        cb.loadConstant(Machine.maxInt(t.size()).longValue());
        loadSite(cb, site);
        cb.invokestatic(SITE, "check", MethodTypeDesc.of(CD_long, CD_long, CD_long, CD_long, SITE));
    }

    /** Changes the representation of an integer on the stack (int and long). */
    private static void toKind(CodeBuilder cb, K from, K to) {
        if (from == K.I && to == K.J) {
            cb.i2l();
        } else if (from == K.J && to == K.I) {
            cb.l2i();
        }
    }

    /** Pushes the value of an integer formula as a long. */
    private void exprLong(Ctx c, BFormula f) {
        expr(c, f);
        K k = kind(f.type());
        if (k == K.I) {
            c.cb.i2l();
        } else if (k != K.J) {
            throw new Unsupported("an integer argument of type " + f.type());
        }
    }

    private void unary(Ctx c, BFormula.Unary u) {
        CodeBuilder cb = c.cb;
        expr(c, u.operand());
        if (u.operator() == TokenKind.NOT) {
            int size = ((Type.Bit) u.operand().type()).size();
            cb.loadConstant(-1L);
            cb.lxor();
            mask(cb, size);
            return;
        }
        boolean minus = u.operator() == TokenKind.MINUS;
        switch (u.type()) {
            case Type.Int t -> {
                String s = rangeSite(t, c.where, "5.1.1");
                K rk = kind(t);
                toKind(cb, kind(u.operand().type()), rk);
                if (minus) {
                    if (rk == K.I && !(t.signed() && t.size() == 31)) {
                        cb.ineg();
                    } else {
                        loadSite(cb, s);
                        cb.invokestatic(INTS, "neg", MethodTypeDesc.of(rk.cd(), rk.cd(), SITE));
                    }
                }
                checkIntRange(c, t, s);
            }
            case Type.Float t -> {
                if (minus && mil1750a) {
                    loadSite(cb, rangeSite(t, c.where, "5.1.2"));
                    cb.invokestatic(FLOATS1750, "neg", MethodTypeDesc.of(CD_double, CD_double, SITE));
                } else if (minus) {
                    // adding zero turns a negative zero into zero, which has no sign
                    if (kind(t) == K.F) {
                        cb.fneg();
                        cb.fconst_0();
                        cb.fadd();
                    } else {
                        cb.dneg();
                        cb.dconst_0();
                        cb.dadd();
                    }
                }
            }
            default -> throw new Unsupported("unary operator on " + u.type());
        }
    }

    private void mask(CodeBuilder cb, int size) {
        if (size < 64) {
            cb.loadConstant((1L << size) - 1);
            cb.land();
        }
    }

    private static boolean relational(TokenKind op) {
        return op == TokenKind.EQ || op == TokenKind.NE || op == TokenKind.LT || op == TokenKind.GT
                || op == TokenKind.LE || op == TokenKind.GE;
    }

    private static boolean oneBit(BFormula f) {
        return f.type() instanceof Type.Bit b && b.size() == 1;
    }

    private void binary(Ctx c, BFormula.Binary b) {
        CodeBuilder cb = c.cb;
        TokenKind op = b.operator();
        if (relational(op) || ((op == TokenKind.AND || op == TokenKind.OR) && oneBit(b.left()) && oneBit(b.right()))) {
            Label f = cb.newLabel();
            Label end = cb.newLabel();
            condition(c, b, f);
            cb.lconst_1();
            cb.goto_(end);
            cb.labelBinding(f);
            cb.lconst_0();
            cb.labelBinding(end);
            return;
        }
        switch (op) {
            case AND, OR, XOR, EQV -> {
                expr(c, b.left());
                expr(c, b.right());
                switch (op) {
                    case AND -> cb.land();
                    case OR -> cb.lor();
                    case XOR -> cb.lxor();
                    default -> {
                        cb.lxor();
                        cb.loadConstant(-1L);
                        cb.lxor();
                        mask(cb, ((Type.Bit) b.type()).size());
                    }
                }
                return;
            }
            default -> {
            }
        }
        switch (b.type()) {
            case Type.Int t -> {
                if (counters.unchecked(b) && fullRange(t)) {
                    // the increment of a counter, which cannot overflow (Counters)
                    exprLong(c, b.left());
                    exprLong(c, b.right());
                    if (op == TokenKind.PLUS) {
                        cb.ladd();
                    } else {
                        cb.lsub();
                    }
                    return;
                }
                String s = rangeSite(t, c.where, "5.1.1");
                K rk = kind(t);
                if (op == TokenKind.POWER) {
                    exprLong(c, b.left());
                    exprLong(c, b.right());
                } else {
                    expr(c, b.left());
                    toKind(cb, kind(b.left().type()), rk);
                    expr(c, b.right());
                    toKind(cb, kind(b.right().type()), rk);
                    if (rk == K.I) {
                        intBinary(c, op, t, s);
                        return;
                    }
                }
                switch (op) {
                    case PLUS -> {
                        loadSite(cb, s);
                        cb.invokestatic(INTS, "add", MethodTypeDesc.of(CD_long, CD_long, CD_long, SITE));
                    }
                    case MINUS -> {
                        loadSite(cb, s);
                        cb.invokestatic(INTS, "sub", MethodTypeDesc.of(CD_long, CD_long, CD_long, SITE));
                    }
                    case STAR -> {
                        loadSite(cb, s);
                        cb.invokestatic(INTS, "mul", MethodTypeDesc.of(CD_long, CD_long, CD_long, SITE));
                    }
                    case SLASH -> {
                        loadSite(cb, s);
                        loadSite(cb, site("5.1.1/C4", "the right operand of / must be non-zero (5.1.1)", "", c.where));
                        cb.invokestatic(INTS, "div", MethodTypeDesc.of(CD_long, CD_long, CD_long, SITE, SITE));
                    }
                    case MOD -> {
                        loadSite(cb, site("5.1.1/C4", "the right operand of MOD must be non-zero (5.1.1)", "",
                                c.where));
                        cb.invokestatic(INTS, "mod", MethodTypeDesc.of(CD_long, CD_long, CD_long, SITE));
                    }
                    case POWER -> {
                        cb.loadConstant(fullRange(t) ? Long.MIN_VALUE : t.signed()
                                ? Machine.minInt(t.size()).longValue() : 0L);
                        cb.loadConstant(Machine.maxInt(t.size()).longValue());
                        loadSite(cb, s);
                        loadSite(cb, site("5.1.1/C1", "the value of ", " is outside the range of " + t + " (5.1.1)",
                                c.where));
                        loadSite(cb, site("5.1.1/C4", "zero raised to a negative power divides by zero (5.1.1)", "",
                                c.where));
                        cb.invokestatic(INTS, "pow", MethodTypeDesc.of(CD_long, CD_long, CD_long, CD_long, CD_long,
                                SITE, SITE, SITE));
                        if (rk == K.I) {
                            cb.l2i();
                        }
                        return;
                    }
                    default -> throw new Unsupported("integer operator " + op);
                }
                checkIntRange(c, t, s);
            }
            case Type.Float t -> {
                K k = kind(t);
                String s = rangeSite(t, c.where, "5.1.2");
                if (op == TokenKind.POWER) {
                    expr(c, b.left());
                    widen(cb, kind(b.left().type()), K.D);
                    boolean integerPower = b.right().type() instanceof Type.Int;
                    if (integerPower) {
                        exprLong(c, b.right());
                    } else {
                        expr(c, b.right());
                    }
                    if (integerPower) {
                        cb.loadConstant(digits(t));
                        loadSite(cb, s);
                        loadSite(cb, site("5.1.2/C1", "the value of ", " is outside the range of " + t + " (5.1.2)",
                                c.where));
                        loadSite(cb, site("5.1.2/C7", "zero raised to a negative power divides by zero (5.1.2)", "",
                                c.where));
                        cb.invokestatic(mil1750a ? FLOATS1750 : FLOATS, "powInt", MethodTypeDesc.of(CD_double,
                                CD_double, CD_long, CD_int, SITE, SITE, SITE));
                    } else {
                        widen(cb, kind(b.right().type()), K.D);
                        cb.loadConstant(digits(t));
                        loadSite(cb, s);
                        loadSite(cb, site("5.1.2/C1", "the value of ", " is outside the range of " + t + " (5.1.2)",
                                c.where));
                        loadSite(cb, site("5.1.2/C4", "the base of a floating exponentiation with a floating power must"
                                + " not be negative (5.1.2)", "", c.where));
                        cb.invokestatic(mil1750a ? FLOATS1750 : FLOATS, "pow", MethodTypeDesc.of(CD_double,
                                CD_double, CD_double, CD_int, SITE, SITE, SITE));
                    }
                    if (k == K.F) {
                        cb.d2f();
                    }
                    return;
                }
                expr(c, b.left());
                widenOperand(cb, b.left().type(), k);
                expr(c, b.right());
                widenOperand(cb, b.right().type(), k);
                if (mil1750a) {
                    cb.loadConstant(digits(t));
                    loadSite(cb, s);
                    MethodTypeDesc e2 = MethodTypeDesc.of(CD_double, CD_double, CD_double, CD_int, SITE);
                    switch (op) {
                        case PLUS -> cb.invokestatic(FLOATS1750, "add", e2);
                        case MINUS -> cb.invokestatic(FLOATS1750, "sub", e2);
                        case STAR -> cb.invokestatic(FLOATS1750, "mul", e2);
                        case SLASH -> {
                            loadSite(cb, site("5.1.2/C7", "the divisor must be non-zero (5.1.2)", "", c.where));
                            cb.invokestatic(FLOATS1750, "div", MethodTypeDesc.of(CD_double, CD_double, CD_double, CD_int,
                                    SITE, SITE));
                        }
                        default -> throw new Unsupported("floating operator " + op);
                    }
                    return;
                }
                MethodTypeDesc d2 = MethodTypeDesc.of(k.cd(), k.cd(), k.cd(), SITE);
                switch (op) {
                    case PLUS -> {
                        loadSite(cb, s);
                        cb.invokestatic(FLOATS, "add", d2);
                    }
                    case MINUS -> {
                        loadSite(cb, s);
                        cb.invokestatic(FLOATS, "sub", d2);
                    }
                    case STAR -> {
                        loadSite(cb, s);
                        cb.invokestatic(FLOATS, "mul", d2);
                    }
                    case SLASH -> {
                        loadSite(cb, s);
                        loadSite(cb, site("5.1.2/C7", "the divisor must be non-zero (5.1.2)", "", c.where));
                        cb.invokestatic(FLOATS, "div", MethodTypeDesc.of(k.cd(), k.cd(), k.cd(), SITE, SITE));
                    }
                    default -> throw new Unsupported("floating operator " + op);
                }
            }
            default -> throw new Unsupported("operator " + op + " on " + b.type());
        }
    }

    /**
     * An integer operation whose result type has at most 31 bits, on ints. For S 31 the exact
     * operations of Math check the range; narrower types cannot overflow an int in + and -, and are
     * checked after.
     */
    private void intBinary(Ctx c, TokenKind op, Type.Int t, String s) {
        CodeBuilder cb = c.cb;
        boolean s31 = t.signed() && t.size() == 31;
        MethodTypeDesc ii = MethodTypeDesc.of(CD_int, CD_int, CD_int, SITE);
        switch (op) {
            case PLUS -> {
                if (s31) {
                    loadSite(cb, s);
                    cb.invokestatic(INTS, "add", ii);
                } else {
                    cb.iadd();
                }
            }
            case MINUS -> {
                if (s31) {
                    loadSite(cb, s);
                    cb.invokestatic(INTS, "sub", ii);
                } else {
                    cb.isub();
                }
            }
            case STAR -> {
                loadSite(cb, s);
                cb.invokestatic(INTS, "mul", ii);
            }
            case SLASH -> {
                loadSite(cb, s);
                loadSite(cb, site("5.1.1/C4", "the right operand of / must be non-zero (5.1.1)", "", c.where));
                cb.invokestatic(INTS, "div", MethodTypeDesc.of(CD_int, CD_int, CD_int, SITE, SITE));
            }
            case MOD -> {
                loadSite(cb, site("5.1.1/C4", "the right operand of MOD must be non-zero (5.1.1)", "", c.where));
                cb.invokestatic(INTS, "mod", ii);
            }
            default -> throw new Unsupported("integer operator " + op);
        }
        checkIntRange(c, t, s);
    }

    private void widenOperand(CodeBuilder cb, Type t, K to) {
        K from = kind(t);
        if (from == K.J || from == K.I) {
            throw new Unsupported("a floating operation with an integer operand");
        }
        widen(cb, from, to);
    }

    /** Jumps to {@code onFalse} unless the 1-bit formula is true. */
    private void condition(Ctx c, BFormula f, Label onFalse) {
        CodeBuilder cb = c.cb;
        if (f instanceof BFormula.Binary b) {
            TokenKind op = b.operator();
            if (op == TokenKind.AND && oneBit(b.left()) && oneBit(b.right())) {
                condition(c, b.left(), onFalse);
                condition(c, b.right(), onFalse);
                return;
            }
            if (op == TokenKind.OR && oneBit(b.left()) && oneBit(b.right())) {
                Label t = cb.newLabel();
                Label rhs = cb.newLabel();
                condition(c, b.left(), rhs);
                cb.goto_(t);
                cb.labelBinding(rhs);
                condition(c, b.right(), onFalse);
                cb.labelBinding(t);
                return;
            }
            if (relational(op) && kind(b.left().type()) == K.I && kind(b.right().type()) == K.I) {
                expr(c, b.left());
                expr(c, b.right());
                switch (op) {
                    case EQ -> cb.if_icmpne(onFalse);
                    case NE -> cb.if_icmpeq(onFalse);
                    case LT -> cb.if_icmpge(onFalse);
                    case GT -> cb.if_icmple(onFalse);
                    case LE -> cb.if_icmpgt(onFalse);
                    default -> cb.if_icmplt(onFalse);
                }
                return;
            }
            if (relational(op)) {
                compare(c, b.left(), b.right());
                switch (op) {
                    case EQ -> cb.ifne(onFalse);
                    case NE -> cb.ifeq(onFalse);
                    case LT -> cb.ifge(onFalse);
                    case GT -> cb.ifle(onFalse);
                    case LE -> cb.ifgt(onFalse);
                    default -> cb.iflt(onFalse);
                }
                return;
            }
        }
        if (f instanceof BFormula.Unary u && u.operator() == TokenKind.NOT && oneBit(u.operand())) {
            Label t = cb.newLabel();
            condition(c, u.operand(), t);
            cb.goto_(onFalse);
            cb.labelBinding(t);
            return;
        }
        expr(c, f);
        cb.lconst_1();
        cb.land();
        cb.lconst_0();
        cb.lcmp();
        cb.ifeq(onFalse);
    }

    /** Pushes the code (0 to 255) of the character of a formula of type C 1. */
    private void charCode(Ctx c, BFormula x) {
        CodeBuilder cb = c.cb;
        if (x instanceof BFormula.Convert cv && cv.target() instanceof Type.Char t1 && t1.size() == 1) {
            if (cv.operand() instanceof BFormula.Intrinsic bi && bi.function() == TokenKind.BYTE
                    && bi.arguments().get(0).type() instanceof Type.Char ct) {
                expr(c, bi.arguments().get(0));
                exprLong(c, bi.arguments().get(1));
                exprLong(c, bi.arguments().get(2));
                substringSites(c, ct.size(), false, false);
                cb.invokestatic(CHARS, "at", MethodTypeDesc.of(CD_int, BYTES, CD_long, CD_long, SITE, SITE));
                return;
            }
            if (cv.operand().type() instanceof Type.Bit bt && bt.size() == m.bitsInByte && m.bitsInByte <= 8
                    && kind(bt) == K.J) {
                // the bits of one character are its code (7.0)
                expr(c, cv.operand());
                cb.l2i();
                cb.loadConstant((1 << m.bitsInByte) - 1);
                cb.iand();
                return;
            }
        }
        expr(c, x);
        cb.iconst_0();
        cb.baload();
        cb.loadConstant(0xFF);
        cb.iand();
    }

    /** Pushes an int whose sign is the comparison of two operands (5.2.1). */
    private void compare(Ctx c, BFormula l, BFormula r) {
        CodeBuilder cb = c.cb;
        Type lt = l.type();
        Type rt = r.type();
        if (lt instanceof Type.Fixed && rt instanceof Type.Fixed) {
            int el = fixedExpr(c, l);
            int er = fixedExpr(c, r);
            if (el == er) {
                cb.lcmp();
            } else {
                cb.loadConstant(er);
                int b = c.local(TypeKind.LONG);
                int eb = c.local(TypeKind.INT);
                cb.istore(eb);
                cb.lstore(b);
                cb.loadConstant(el);
                cb.lload(b);
                cb.iload(eb);
                cb.invokestatic(FIXED, "compare", MethodTypeDesc.of(CD_int, CD_long, CD_int, CD_long, CD_int));
            }
            return;
        }
        if (lt instanceof Type.Char l1 && l1.size() == 1 && rt instanceof Type.Char r1 && r1.size() == 1) {
            // two strings of one character compare as their codes
            charCode(c, l);
            charCode(c, r);
            cb.isub();
            return;
        }
        K lk = kind(lt);
        K rk = kind(rt);
        if (lk == K.C && rk == K.C) {
            expr(c, l);
            expr(c, r);
            cb.invokestatic(CHARS, "compare", MethodTypeDesc.of(CD_int, BYTES, BYTES));
            return;
        }
        if (lk == K.I && rk == K.I) {
            expr(c, l);
            expr(c, r);
            cb.invokestatic(ClassDesc.of("java.lang.Integer"), "compare", MethodTypeDesc.of(CD_int, CD_int, CD_int));
            return;
        }
        if ((lk == K.I || lk == K.J) && (rk == K.I || rk == K.J)) {
            expr(c, l);
            widen(cb, lk, K.J);
            expr(c, r);
            widen(cb, rk, K.J);
            cb.lcmp();
            if (lt instanceof Type.Bit || rt instanceof Type.Bit) {
                // bit strings are equal or unequal (5.2.1)
                Label z = cb.newLabel();
                cb.dup();
                cb.ifeq(z);
                cb.pop();
                cb.iconst_1();
                cb.labelBinding(z);
            }
            return;
        }
        if (lk == K.I || rk == K.I) {
            // an int is a double exactly
            expr(c, l);
            widen(cb, lk, K.D);
            expr(c, r);
            widen(cb, rk, K.D);
            cb.dcmpl();
            return;
        }
        if (lk == K.J || rk == K.J) {
            expr(c, l);
            if (lk != K.J) {
                widen(cb, lk, K.D);
            }
            expr(c, r);
            if (rk != K.J) {
                widen(cb, rk, K.D);
            }
            if (lk == K.J) {
                cb.invokestatic(FLOATS, "compare", MethodTypeDesc.of(CD_int, CD_long, CD_double));
            } else {
                // compare(double, long) = -compare(long, double)
                int tmp = c.local(TypeKind.LONG);
                cb.lstore(tmp);
                int d = c.local(TypeKind.DOUBLE);
                cb.dstore(d);
                cb.lload(tmp);
                cb.dload(d);
                cb.invokestatic(FLOATS, "compare", MethodTypeDesc.of(CD_int, CD_long, CD_double));
                cb.ineg();
            }
            return;
        }
        K k = lk == K.D || rk == K.D ? K.D : K.F;
        expr(c, l);
        widen(cb, lk, k);
        expr(c, r);
        widen(cb, rk, k);
        if (k == K.F) {
            cb.fcmpl();
        } else {
            cb.dcmpl();
        }
    }

    // ================================================================== conversions (7.0)

    /** Converts the value on the stack from one type to another (7.0). */
    private void convert(Ctx c, Type from, Type to, char rounding, boolean implicit) {
        if (types.equivalent(from, to)) {
            return;
        }
        CodeBuilder cb = c.cb;
        if (from instanceof Type.Fixed || to instanceof Type.Fixed) {
            fixedConversion(c, from, to, from instanceof Type.Fixed f ? ff(f) : 0, rounding, implicit);
            return;
        }
        K fk = kind(from);
        K tk = kind(to);
        if (to instanceof Type.Int t && from instanceof Type.Int f && fk == K.I && tk == K.I) {
            // int to int: checked only when the range of the target does not hold the source's
            if (!holds(t, f)) {
                checkIntRange(c, t, conversionSite(from, to, c.where));
            }
            return;
        }
        if (fk == K.I) {
            // every other conversion of an int starts from the long
            cb.i2l();
            fk = K.J;
        }
        switch (to) {
            case Type.Int t -> {
                switch (from) {
                    case Type.Int f -> checkLongRange(c, t, conversionSite(from, to, c.where));
                    case Type.Float f -> {
                        widen(cb, fk, K.D);
                        cb.loadConstant((int) rounding);
                        loadSite(cb, conversionSite(from, to, c.where));
                        cb.invokestatic(FLOATS, "toLong", MethodTypeDesc.of(CD_long, CD_double, CD_char(), SITE));
                        checkLongRange(c, t, conversionSite(from, to, c.where));
                    }
                    case Type.Bit b -> {
                        // the bits as a two's complement integer of BITSIZE of the target (7.0)
                        int size = (int) types.bitSize(t);
                        if (size < 64) {
                            mask(cb, size);
                            if (t.signed()) {
                                cb.loadConstant(64 - size);
                                cb.lshl();
                                cb.loadConstant(64 - size);
                                cb.lshr();
                            }
                        }
                        checkLongRange(c, t, conversionSite(from, to, c.where));
                    }
                    case Type.Pointer p -> {
                    }
                    case Type.NullPointer p -> {
                    }
                    case Type.Status s -> throw new Unsupported("status to integer");
                    default -> throw new Unsupported("conversion from " + from + " to " + to);
                }
                if (tk == K.I) {
                    cb.l2i();
                }
            }
            case Type.Float t -> {
                int dg = mil1750a ? digits(t) : digits(tk);
                switch (from) {
                    case Type.Int f -> {
                        char mode = implicit ? 'N' : rounding;
                        if (mil1750a) {
                            cb.loadConstant(dg);
                            cb.loadConstant((int) mode);
                            cb.invokestatic(FLOATS1750, "fromLong", MethodTypeDesc.of(CD_double, CD_long, CD_int,
                                    CD_char()));
                            return;
                        }
                        cb.loadConstant(dg);
                        cb.loadConstant((int) mode);
                        cb.invokestatic(FLOATS, "fromLong", MethodTypeDesc.of(CD_double, CD_long, CD_int, CD_char()));
                        if (tk == K.F) {
                            cb.d2f();
                        }
                    }
                    case Type.Float f -> {
                        char mode = implicit ? 'N' : rounding;
                        if (mil1750a) {
                            if (digits(f) > dg) {
                                cb.loadConstant(dg);
                                cb.loadConstant((int) mode);
                                loadSite(cb, conversionSite(from, to, c.where));
                                cb.invokestatic(FLOATS1750, "narrow", MethodTypeDesc.of(CD_double, CD_double, CD_int,
                                        CD_char(), SITE));
                            }
                            return;
                        }
                        if (fk == tk) {
                            return;
                        }
                        if (fk == K.F && tk == K.D) {
                            cb.f2d();
                            return;
                        }
                        // double to float
                        cb.loadConstant(dg);
                        cb.loadConstant((int) mode);
                        loadSite(cb, conversionSite(from, to, c.where));
                        cb.invokestatic(FLOATS, "narrow", MethodTypeDesc.of(CD_double, CD_double, CD_int, CD_char(),
                                SITE));
                        cb.d2f();
                    }
                    default -> throw new Unsupported("conversion from " + from + " to " + to);
                }
            }
            case Type.Bit t -> {
                switch (from) {
                    case Type.Bit f -> mask(cb, t.size());
                    case Type.Int f -> {
                        mask(cb, (int) Math.min(64, types.bitSize(f)));
                        mask(cb, t.size());
                    }
                    case Type.Char f -> {
                        if ((long) f.size() * m.bitsInByte > 64) {
                            throw new Unsupported("a character string of more than 64 bits as bits");
                        }
                        cb.loadConstant(m.bitsInByte);
                        cb.invokestatic(CHARS, "bits", MethodTypeDesc.of(CD_long, BYTES, CD_int));
                        mask(cb, t.size());
                    }
                    case Type.Status f -> {
                        mask(cb, (int) types.bitSize(f));
                        mask(cb, t.size());
                    }
                    case Type.Pointer p -> mask(cb, t.size());
                    case Type.NullPointer p -> {
                        cb.pop2();
                        cb.lconst_0();
                    }
                    default -> throw new Unsupported("conversion from " + from + " to " + to);
                }
            }
            case Type.Char t -> {
                switch (from) {
                    case Type.Char f -> {
                        cb.loadConstant(t.size());
                        cb.invokestatic(CHARS, "convert", MethodTypeDesc.of(BYTES, BYTES, CD_int));
                    }
                    case Type.Bit f -> {
                        cb.loadConstant(f.size());
                        cb.loadConstant(m.bitsInByte);
                        cb.invokestatic(CHARS, "decode", MethodTypeDesc.of(BYTES, CD_long, CD_int, CD_int));
                        if (f.size() / m.bitsInByte != t.size()) {
                            cb.loadConstant(t.size());
                            cb.invokestatic(CHARS, "convert", MethodTypeDesc.of(BYTES, BYTES, CD_int));
                        }
                    }
                    default -> throw new Unsupported("conversion from " + from + " to " + to);
                }
            }
            case Type.Status t -> {
                if (from instanceof Type.Status f && sameReps(f.list(), t.list())) {
                    return;
                }
                throw new Unsupported("conversion from " + from + " to " + to);
            }
            case Type.Pointer t -> {
                if (!(from instanceof Type.Pointer || from instanceof Type.NullPointer || from instanceof Type.Int)) {
                    throw new Unsupported("conversion from " + from + " to " + to);
                }
            }
            default -> throw new Unsupported("conversion from " + from + " to " + to);
        }
    }

    /** Whether the range of integer type {@code t} holds the range of {@code f}. */
    private static boolean holds(Type.Int t, Type.Int f) {
        java.math.BigInteger tmin = t.signed() ? Machine.minInt(t.size()) : java.math.BigInteger.ZERO;
        java.math.BigInteger fmin = f.signed() ? Machine.minInt(f.size()) : java.math.BigInteger.ZERO;
        return tmin.compareTo(fmin) <= 0 && Machine.maxInt(t.size()).compareTo(Machine.maxInt(f.size())) >= 0;
    }

    private static ClassDesc CD_char() {
        return java.lang.constant.ConstantDescs.CD_char;
    }

    private static boolean sameReps(StatusList a, StatusList b) {
        for (String s : b.constants()) {
            if (a.contains(s) && a.rep(s) != b.rep(s)) {
                return false;
            }
        }
        return true;
    }

    // ================================================================== fixed values (5.1.3)

    /** The number of fraction bits of a value of a fixed type: that of its implemented precision. */
    private int ff(Type.Fixed t) {
        return ops.fixedFraction(t);
    }

    /** V = v x 2**e as a long, rounded in the given mode. */
    private static long fixedUnits(java.math.BigDecimal v, int e, java.math.RoundingMode mode) {
        java.math.BigInteger u = v.multiply(Machine.pow2(e)).setScale(0, mode).toBigIntegerExact();
        if (u.bitLength() > 63) {
            throw new Unsupported("a fixed constant of more than 63 bits");
        }
        return u.longValue();
    }

    /** The least e with v x 2**e an integer (the fraction a constant needs). */
    private static int minFraction(java.math.BigDecimal v) {
        if (v.signum() == 0) {
            return Integer.MIN_VALUE;
        }
        java.math.BigDecimal x = v.stripTrailingZeros();
        if (x.scale() <= 0) {
            return -x.toBigIntegerExact().getLowestSetBit();
        }
        java.math.BigInteger[] qr = x.unscaledValue().divideAndRemainder(java.math.BigInteger.valueOf(5).pow(x.scale()));
        if (qr[1].signum() != 0) {
            throw new Unsupported("a fixed constant that is not a binary fraction");
        }
        return x.scale() - qr[0].getLowestSetBit();
    }

    /** Whether a fixed formula is computed here rather than loaded from a variable. */
    private static boolean fixedComposite(BFormula x) {
        return (x.value() != null && !(x instanceof BFormula.Call)) || x instanceof BFormula.Unary
                || x instanceof BFormula.Binary || x instanceof BFormula.Convert || x instanceof BFormula.Implicit
                || absolute(x);
    }

    private static boolean absolute(BFormula x) {
        return x instanceof BFormula.Intrinsic i && i.function() == TokenKind.ABS;
    }

    /** The fraction of the value {@link #fixedExpr} leaves for a formula: exact sums and products keep all bits. */
    private int fx(BFormula x) {
        Type.Fixed t = (Type.Fixed) x.type();
        if (x.value() != null && !(x instanceof BFormula.Call)) {
            return Math.max(ff(t), minFraction(x.value().asNumber()));
        }
        return switch (x) {
            case BFormula.Unary u -> fx(u.operand());
            case BFormula.Binary b -> switch (b.operator()) {
                case PLUS, MINUS -> Math.max(fx(b.left()), fx(b.right()));
                case STAR -> fxOrZero(b.left()) + fxOrZero(b.right());
                default -> ff(t);
            };
            case BFormula.Implicit i -> i.operand().type() instanceof Type.Fixed ? fx(i.operand()) : 0;
            case BFormula.Intrinsic i when absolute(i) -> fx(i.arguments().getFirst());
            default -> ff(t);
        };
    }

    private int fxOrZero(BFormula x) {
        return x.type() instanceof Type.Fixed ? fx(x) : 0;
    }

    /** The range [lo, hi] in units of 2**-e, clamped to the longs. */
    private static long[] units(java.math.BigDecimal min, java.math.BigDecimal max, int e) {
        java.math.BigInteger lo = min.multiply(Machine.pow2(e)).setScale(0, java.math.RoundingMode.CEILING)
                .toBigIntegerExact();
        java.math.BigInteger hi = max.multiply(Machine.pow2(e)).setScale(0, java.math.RoundingMode.FLOOR)
                .toBigIntegerExact();
        return new long[] {lo.bitLength() > 63 ? (lo.signum() < 0 ? Long.MIN_VALUE : Long.MAX_VALUE) : lo.longValue(),
                hi.bitLength() > 63 ? (hi.signum() < 0 ? Long.MIN_VALUE : Long.MAX_VALUE) : hi.longValue()};
    }

    /** The range of the implemented precision of a fixed type, a formula's range (5.1.3). */
    private long[] implRange(Type.Fixed t, int e) {
        int pp = Math.max(m.implFixed(t.scale(), t.fraction()), t.precision());
        return units(Machine.minFixed(t.scale(), pp - t.scale()), Machine.maxFixed(t.scale(), pp - t.scale()), e);
    }

    /** The range of a fixed type itself, the range of a conversion (7.0). */
    private static long[] typeRange(Type.Fixed t, int e) {
        return units(Machine.minFixed(t.scale(), t.fraction()), Machine.maxFixed(t.scale(), t.fraction()), e);
    }

    private void pushRange(CodeBuilder cb, long[] r) {
        cb.loadConstant(r[0]);
        cb.loadConstant(r[1]);
    }

    /** Rescales the long on the stack from fraction e to fraction f, rounding in the given mode. */
    private void fixedRescale(Ctx c, int e, int f, char mode) {
        if (e == f) {
            return;
        }
        CodeBuilder cb = c.cb;
        if (f > e && f - e < 63) {
            // exact; a value of a valid type fits (its precision is at most 63 bits)
            cb.loadConstant(f - e);
            cb.lshl();
            return;
        }
        if (e > f && e - f < 64 && mode != 'R' && mode != 'Z') {
            cb.loadConstant(e - f);
            cb.lshr();
            return;
        }
        cb.loadConstant(e);
        cb.loadConstant(f);
        cb.loadConstant((int) mode);
        loadSite(cb, site("5.1.3/C1", "the value ", " does not fit the representation of a fixed value", c.where));
        cb.invokestatic(FIXED, "rescale", MethodTypeDesc.of(CD_long, CD_long, CD_int, CD_int, CD_char(), SITE));
    }

    /** Pushes the exact value of a fixed formula as a long and returns its fraction ({@link #fx}). */
    private int fixedExpr(Ctx c, BFormula x) {
        CodeBuilder cb = c.cb;
        Type.Fixed t = (Type.Fixed) x.type();
        int e = fx(x);
        if (x.value() != null && !(x instanceof BFormula.Call)) {
            cb.loadConstant(fixedUnits(x.value().asNumber(), e, java.math.RoundingMode.UNNECESSARY));
            return e;
        }
        switch (x) {
            case BFormula.Unary u -> {
                fixedExpr(c, u.operand());
                pushRange(cb, implRange(t, e));
                cb.loadConstant(e);
                loadSite(cb, rangeSite(t, c.where, "5.1.3"));
                if (u.operator() == TokenKind.MINUS) {
                    cb.invokestatic(FIXED, "neg", MethodTypeDesc.of(CD_long, CD_long, CD_long, CD_long, CD_int, SITE));
                } else {
                    cb.invokestatic(FIXED, "check", MethodTypeDesc.of(CD_long, CD_long, CD_long, CD_long, CD_int,
                            SITE));
                }
            }
            case BFormula.Intrinsic i when absolute(i) -> {
                fixedExpr(c, i.arguments().getFirst());
                pushRange(cb, implRange(t, e));
                cb.loadConstant(e);
                loadSite(cb, rangeSite(t, c.where, "5.1.3"));
                cb.invokestatic(FIXED, "abs", MethodTypeDesc.of(CD_long, CD_long, CD_long, CD_long, CD_int, SITE));
            }
            case BFormula.Binary b -> fixedBinary(c, b);
            case BFormula.Convert cv -> fixedConvert(c, cv);
            case BFormula.Implicit i -> {
                Type from = i.operand().type();
                if (from instanceof Type.Fixed) {
                    fixedExpr(c, i.operand());
                } else if (from instanceof Type.Int) {
                    exprLong(c, i.operand());
                } else {
                    throw new Unsupported("an implicit conversion from " + from + " to " + t);
                }
                pushRange(cb, typeRange(t, e));
                cb.loadConstant(e);
                loadSite(cb, conversionSite(from, t, c.where));
                cb.invokestatic(FIXED, "check", MethodTypeDesc.of(CD_long, CD_long, CD_long, CD_long, CD_int, SITE));
            }
            default -> expr(c, x);
        }
        return e;
    }

    /** A fixed operation, checked against the range of its type (5.1.3). */
    private int fixedBinary(Ctx c, BFormula.Binary b) {
        CodeBuilder cb = c.cb;
        Type.Fixed t = (Type.Fixed) b.type();
        int e = fx(b);
        String s = rangeSite(t, c.where, "5.1.3");
        BFormula l = b.left();
        BFormula r = b.right();
        switch (b.operator()) {
            case PLUS, MINUS -> {
                fixedRescale(c, fixedExpr(c, l), e, 'T');
                fixedRescale(c, fixedExpr(c, r), e, 'T');
                pushRange(cb, implRange(t, e));
                cb.loadConstant(e);
                loadSite(cb, s);
                cb.invokestatic(FIXED, b.operator() == TokenKind.PLUS ? "add" : "sub", MethodTypeDesc.of(CD_long,
                        CD_long, CD_long, CD_long, CD_long, CD_int, SITE));
            }
            case STAR -> {
                if (l.type() instanceof Type.Fixed && r.type() instanceof Type.Fixed && t.scale() + e > 63) {
                    throw new Unsupported("a fixed product of more than 63 bits");
                }
                factor(c, l);
                factor(c, r);
                pushRange(cb, implRange(t, e));
                cb.loadConstant(e);
                loadSite(cb, s);
                cb.invokestatic(FIXED, "mul", MethodTypeDesc.of(CD_long, CD_long, CD_long, CD_long, CD_long, CD_int,
                        SITE));
            }
            case SLASH -> {
                // a fixed value divided by an integer: truncated towards zero at the fraction of the type
                int el = fixedExpr(c, l);
                exprLong(c, r);
                String zero = site("5.1.3/C5", "the divisor must be non-zero (5.1.3)", "", c.where);
                long[] range = implRange(t, e);
                if (el == e) {
                    pushRange(cb, range);
                    cb.loadConstant(e);
                    loadSite(cb, s);
                    loadSite(cb, zero);
                    cb.invokestatic(FIXED, "divInt", MethodTypeDesc.of(CD_long, CD_long, CD_long, CD_long, CD_long,
                            CD_int, SITE, SITE));
                } else {
                    int n = c.local(TypeKind.LONG);
                    cb.lstore(n);
                    cb.loadConstant(el);
                    cb.lload(n);
                    cb.loadConstant(e);
                    pushRange(cb, range);
                    loadSite(cb, s);
                    loadSite(cb, zero);
                    cb.invokestatic(FIXED, "divInt", MethodTypeDesc.of(CD_long, CD_long, CD_int, CD_long, CD_int,
                            CD_long, CD_long, SITE, SITE));
                }
            }
            default -> throw new Unsupported("fixed operator " + b.operator());
        }
        return e;
    }

    /** Pushes a factor of a fixed product, a fixed value or an integer, and returns its fraction. */
    private int factor(Ctx c, BFormula x) {
        if (x.type() instanceof Type.Fixed) {
            return fixedExpr(c, x);
        }
        exprLong(c, x);
        return 0;
    }

    /**
     * A fixed operation that is the operand of a fixed conversion: exact, of any size and not checked
     * against the range of its own type (5.1.3); the result is checked against that of the target.
     */
    private void fixedBinaryConvert(Ctx c, BFormula.Binary b, int f, char mode, long[] range, String converted) {
        CodeBuilder cb = c.cb;
        String name;
        int e;
        switch (b.operator()) {
            case PLUS, MINUS -> {
                e = fx(b);
                fixedRescale(c, fixedExpr(c, b.left()), e, 'T');
                fixedRescale(c, fixedExpr(c, b.right()), e, 'T');
                name = b.operator() == TokenKind.PLUS ? "addConvert" : "subConvert";
            }
            case STAR -> {
                e = factor(c, b.left()) + factor(c, b.right());
                name = "mulConvert";
            }
            case SLASH -> {
                cb.loadConstant(fixedExpr(c, b.left()));
                exprLong(c, b.right());
                e = fx(b);
                name = "divIntConvert";
            }
            default -> throw new Unsupported("fixed operator " + b.operator());
        }
        cb.loadConstant(e);
        cb.loadConstant(f);
        cb.loadConstant((int) mode);
        pushRange(cb, range);
        loadSite(cb, converted);
        if (b.operator() == TokenKind.SLASH) {
            loadSite(cb, site("5.1.3/C5", "the divisor must be non-zero (5.1.3)", "", c.where));
            cb.invokestatic(FIXED, name, MethodTypeDesc.of(CD_long, CD_long, CD_int, CD_long, CD_int, CD_int,
                    CD_char(), CD_long, CD_long, SITE, SITE));
        } else {
            cb.invokestatic(FIXED, name, MethodTypeDesc.of(CD_long, CD_long, CD_long, CD_int, CD_int, CD_char(),
                    CD_long, CD_long, SITE));
        }
    }

    /** An explicit conversion to a fixed type (7.0, 5.1.3); returns the fraction of the target. */
    private int fixedConvert(Ctx c, BFormula.Convert cv) {
        CodeBuilder cb = c.cb;
        Type.Fixed t = (Type.Fixed) cv.target();
        BFormula x = cv.operand();
        Type from = x.type();
        int f = ff(t);
        char mode = cv.rounding();
        long[] range = typeRange(t, f);
        String converted = site("7.0", "the converted value ", " is outside the range of " + t + " (7.0)", c.where);
        String plain = conversionSite(from, t, c.where);
        if (from instanceof Type.FixedQuotient && x instanceof BFormula.Binary q) {
            // a quotient with a fixed divisor is exact until this conversion
            int ea;
            if (q.left().type() instanceof Type.Fixed) {
                ea = fixedExpr(c, q.left());
            } else {
                exprLong(c, q.left());
                ea = 0;
            }
            int a = c.local(TypeKind.LONG);
            cb.lstore(a);
            int eb = fixedExpr(c, q.right());
            int bb = c.local(TypeKind.LONG);
            cb.lstore(bb);
            cb.lload(a);
            cb.loadConstant(ea);
            cb.lload(bb);
            cb.loadConstant(eb);
            cb.loadConstant(f);
            cb.loadConstant((int) mode);
            pushRange(cb, range);
            loadSite(cb, converted);
            loadSite(cb, site("5.1.3/C5", "the divisor must be non-zero (5.1.3)", "", c.where));
            cb.invokestatic(FIXED, "quotient", MethodTypeDesc.of(CD_long, CD_long, CD_int, CD_long, CD_int, CD_int,
                    CD_char(), CD_long, CD_long, SITE, SITE));
            return f;
        }
        switch (from) {
            case Type.Fixed fr -> {
                if (x instanceof BFormula.Binary b) {
                    fixedBinaryConvert(c, b, f, mode, range, converted);
                } else {
                    fixedConvertTail(c, fixedExpr(c, x), f, mode, range, plain);
                }
            }
            case Type.Int i -> {
                exprLong(c, x);
                cb.loadConstant(f);
                cb.loadConstant((int) mode);
                pushRange(cb, range);
                loadSite(cb, plain);
                cb.invokestatic(FIXED, "fromLong", MethodTypeDesc.of(CD_long, CD_long, CD_int, CD_char(), CD_long,
                        CD_long, SITE));
            }
            case Type.Float fl -> {
                expr(c, x);
                widen(cb, kind(fl), K.D);
                cb.loadConstant(f);
                cb.loadConstant((int) mode);
                pushRange(cb, range);
                loadSite(cb, plain);
                cb.invokestatic(FIXED, "fromDouble", MethodTypeDesc.of(CD_long, CD_double, CD_int, CD_char(), CD_long,
                        CD_long, SITE));
            }
            case Type.Bit bt -> {
                // the bits as a two's complement number of BITSIZE(t) bits with the fraction of t (7.0)
                expr(c, x);
                int size = (int) types.bitSize(t);
                if (size > 64) {
                    throw new Unsupported("a fixed type of more than 64 bits");
                }
                if (size < 64) {
                    cb.loadConstant(64 - size);
                    cb.lshl();
                    cb.loadConstant(64 - size);
                    cb.lshr();
                }
                fixedConvertTail(c, t.fraction(), f, mode, range, plain);
            }
            default -> throw new Unsupported("conversion from " + from + " to " + t);
        }
        return f;
    }

    private void fixedConvertTail(Ctx c, int e, int f, char mode, long[] range, String site) {
        CodeBuilder cb = c.cb;
        cb.loadConstant(e);
        cb.loadConstant(f);
        cb.loadConstant((int) mode);
        pushRange(cb, range);
        loadSite(cb, site);
        cb.invokestatic(FIXED, "convert", MethodTypeDesc.of(CD_long, CD_long, CD_int, CD_int, CD_char(), CD_long,
                CD_long, SITE));
    }

    /**
     * A conversion of the value on the stack from or to a fixed type (7.0); a fixed value has the
     * fraction {@code e}.
     */
    private void fixedConversion(Ctx c, Type from, Type to, int e, char rounding, boolean implicit) {
        CodeBuilder cb = c.cb;
        String site = conversionSite(from, to, c.where);
        if (to instanceof Type.Fixed t) {
            int f = ff(t);
            switch (from) {
                case Type.Fixed fr -> {
                    if (implicit) {
                        // no rounding: the range of the target is checked, and the store truncates
                        pushRange(cb, typeRange(t, e));
                        cb.loadConstant(e);
                        loadSite(cb, site);
                        cb.invokestatic(FIXED, "check", MethodTypeDesc.of(CD_long, CD_long, CD_long, CD_long, CD_int,
                                SITE));
                        fixedRescale(c, e, f, 'T');
                    } else {
                        fixedConvertTail(c, e, f, rounding, typeRange(t, f), site);
                    }
                }
                case Type.Int i -> {
                    if (kind(i) == K.I) {
                        cb.i2l();
                    }
                    cb.loadConstant(f);
                    cb.loadConstant((int) rounding);
                    pushRange(cb, typeRange(t, f));
                    loadSite(cb, site);
                    cb.invokestatic(FIXED, "fromLong", MethodTypeDesc.of(CD_long, CD_long, CD_int, CD_char(), CD_long,
                            CD_long, SITE));
                }
                case Type.Float fl -> {
                    widen(cb, kind(fl), K.D);
                    cb.loadConstant(f);
                    cb.loadConstant((int) (implicit ? ' ' : rounding));
                    pushRange(cb, typeRange(t, f));
                    loadSite(cb, site);
                    cb.invokestatic(FIXED, "fromDouble", MethodTypeDesc.of(CD_long, CD_double, CD_int, CD_char(),
                            CD_long, CD_long, SITE));
                }
                default -> throw new Unsupported("conversion from " + from + " to " + to);
            }
            return;
        }
        Type.Fixed fr = (Type.Fixed) from;
        switch (to) {
            case Type.Int t -> {
                cb.loadConstant(e);
                cb.loadConstant((int) rounding);
                loadSite(cb, site);
                cb.invokestatic(FIXED, "toLong", MethodTypeDesc.of(CD_long, CD_long, CD_int, CD_char(), SITE));
                checkLongRange(c, t, site);
                if (kind(t) == K.I) {
                    cb.l2i();
                }
            }
            case Type.Float t -> {
                int digits = mil1750a ? digits(t) : digits(kind(t));
                cb.loadConstant(e);
                cb.loadConstant(digits);
                cb.loadConstant((int) (implicit ? 'N' : rounding));
                cb.invokestatic(FIXED, "toDouble", MethodTypeDesc.of(CD_double, CD_long, CD_int, CD_int, CD_char()));
                if (mil1750a) {
                    cb.loadConstant(digits);
                    loadSite(cb, site);
                    cb.invokestatic(FLOATS1750, "check", MethodTypeDesc.of(CD_double, CD_double, CD_int, SITE));
                } else if (kind(t) == K.F) {
                    cb.dup2();
                    cb.d2f();
                    loadSite(cb, site);
                    cb.invokestatic(FLOATS, "checkF", MethodTypeDesc.of(CD_float, CD_double, CD_float, SITE));
                } else {
                    loadSite(cb, site);
                    cb.invokestatic(FLOATS, "checkD", MethodTypeDesc.of(CD_double, CD_double, SITE));
                }
            }
            case Type.Bit t -> {
                // the representation: the value times 2**fraction, truncated, in BITSIZE bits (7.0)
                cb.loadConstant(e);
                cb.loadConstant(fr.fraction());
                cb.invokestatic(FIXED, "bits", MethodTypeDesc.of(CD_long, CD_long, CD_int, CD_int));
                mask(cb, (int) Math.min(64, types.bitSize(fr)));
                mask(cb, t.size());
            }
            default -> throw new Unsupported("conversion from " + from + " to " + to);
        }
    }

    /** The value of an assignment (at fraction e) for a target: checked as an implicit conversion, rounded once. */
    private void fixedStoreValue(Ctx c, int e, Type.Fixed from, BFormula target) {
        CodeBuilder cb = c.cb;
        if (!(target.type() instanceof Type.Fixed t)) {
            throw new Unsupported("assignment of " + from + " to " + target.type());
        }
        char mode = switch (target) {
            case BFormula.ItemRef r -> r.item().rounding;
            case BFormula.TableItemRef r -> r.item().rounding;
            case BFormula.TableRef r when r.table() != null && r.subscript() != null && !r.subscript().isEmpty() ->
                r.table().shape.entryShape().entryRounding;
            default -> ' ';
        };
        FixedField nf = narrowField(target);
        if (nf == null) {
            fixedBind(c, e, from, t, mode);
            return;
        }
        fixedCheck(c, e, from, t);
        fixedToField(c, e, nf);
        fieldRounded = true;
    }

    /** A field of a table entry that holds fewer fraction bits than the values of its fixed type have. */
    private record FixedField(Type.Fixed type, int width, char mode) {
        int fraction() {
            return width - 1 - type.scale();
        }
    }

    /** Set by {@link #fixedStoreValue} when the value it pushed is already rounded to the field of the target. */
    private boolean fieldRounded;

    /**
     * The field of a variable if it is a fixed item or entry of a table that holds fewer fraction
     * bits than its type has in the implemented precision (a packed or specified table), else null.
     */
    private FixedField narrowField(BFormula target) {
        if (!(target.type() instanceof Type.Fixed t)) {
            return null;
        }
        long width;
        char mode;
        switch (target) {
            case BFormula.TableItemRef r -> {
                width = storage().itemWidth(r.item());
                mode = r.item().rounding;
            }
            case BFormula.TableRef r when r.table() != null && r.subscript() != null && !r.subscript().isEmpty()
                    && r.table().shape.entryShape().entryType != null -> {
                width = storage().entryWidth(r.table().shape);
                mode = r.table().shape.entryShape().entryRounding;
            }
            default -> {
                return null;
            }
        }
        return narrowField(t, width, mode);
    }

    private FixedField narrowField(Type.Fixed t, long width, char mode) {
        return width - 1 - t.scale() < ff(t) && width <= 64 ? new FixedField(t, (int) width, mode) : null;
    }

    /**
     * Rounds a fixed value at fraction e to the fraction bits of a field, with the round-or-truncate
     * attribute of the field, and leaves the value at the fraction of the type: what a read of the
     * field yields after the store. Rounding up can give a value that the field cannot hold, which
     * is an error; truncation cannot, since the value lies in the range of the implemented precision.
     */
    private void fixedToField(Ctx c, int e, FixedField f) {
        CodeBuilder cb = c.cb;
        if (f.mode() == 'R') {
            cb.loadConstant(e);
            cb.loadConstant(f.fraction());
            cb.loadConstant((int) f.mode());
            cb.loadConstant(f.width());
            loadSite(cb, conversionSite(f.type(), f.type(), c.where));
            cb.invokestatic(FIXED, "toField", MethodTypeDesc.of(CD_long, CD_long, CD_int, CD_int, CD_char(), CD_int,
                    SITE));
        } else {
            fixedRescale(c, e, f.fraction(), f.mode());
        }
        fixedRescale(c, f.fraction(), ff(f.type()), 'T');
    }

    /** The value a preset leaves in a field, in units of the fraction of the type. */
    private long fieldUnits(java.math.BigDecimal v, FixedField f) {
        long u = ValueOps.fieldValue(f.type(), v, f.width(), f.mode()).longValue();
        return u << (ff(f.type()) - f.fraction());
    }

    /** A fixed value at fraction e bound to a place of type {@code to} with the given rounding (3.3). */
    private void fixedBind(Ctx c, int e, Type.Fixed from, Type to, char mode) {
        Type.Fixed t = (Type.Fixed) to;
        fixedCheck(c, e, from, t);
        fixedRescale(c, e, ff(t), mode);
    }

    /** Checks a fixed value at fraction e as an implicit conversion to {@code t} (7.0). */
    private void fixedCheck(Ctx c, int e, Type.Fixed from, Type.Fixed t) {
        CodeBuilder cb = c.cb;
        if (!types.equivalent(from, t)) {
            pushRange(cb, typeRange(t, e));
            cb.loadConstant(e);
            loadSite(cb, conversionSite(from, t, c.where));
            cb.invokestatic(FIXED, "check", MethodTypeDesc.of(CD_long, CD_long, CD_long, CD_long, CD_int, SITE));
        }
    }

    // ================================================================== intrinsic functions (6.3)

    private void substringSites(Ctx c, long size, boolean bit, boolean variable) {
        String section = variable ? "6.1" : bit ? "6.3.3" : "6.3.4";
        String lengthId = variable ? (bit ? "6.1/C11" : "6.1/C13") : (bit ? "6.3.3/C2" : "6.3.4/C2");
        String boundsId = variable ? (bit ? "6.1/C10" : "6.1/C12") : (bit ? "6.3.3/C1" : "6.3.4/C1");
        loadSite(c.cb, site(lengthId, "the length ", " of the substring must be greater than zero (" + section + ")",
                c.where));
        loadSite(c.cb, site(boundsId, "the substring ", " lies beyond the bounds of the " + size + "-" + (bit ? "bit"
                : "byte") + " string (" + section + ")", c.where));
    }

    private void intrinsic(Ctx c, BFormula.Intrinsic i) {
        CodeBuilder cb = c.cb;
        List<BFormula> args = i.arguments();
        switch (i.function()) {
            case BYTE -> {
                int size = ((Type.Char) args.get(0).type()).size();
                expr(c, args.get(0));
                exprLong(c, args.get(1));
                exprLong(c, args.get(2));
                substringSites(c, size, false, false);
                cb.invokestatic(CHARS, "sub", MethodTypeDesc.of(BYTES, BYTES, CD_long, CD_long, SITE, SITE));
            }
            case BIT -> {
                if (!(args.get(0).type() instanceof Type.Bit bt)) {
                    throw new Unsupported("BIT of " + args.get(0).type());
                }
                int size = bt.size();
                expr(c, args.get(0));
                exprLong(c, args.get(1));
                exprLong(c, args.get(2));
                cb.loadConstant(size);
                substringSites(c, size, true, false);
                cb.invokestatic(TABLES, "bits", MethodTypeDesc.of(CD_long, CD_long, CD_long, CD_long, CD_int, SITE,
                        SITE));
            }
            case SHIFTL, SHIFTR -> {
                int size = ((Type.Bit) args.get(0).type()).size();
                Value nv = args.get(1).value();
                if (nv != null && nv.asNumber().signum() >= 0 && nv.asNumber().compareTo(
                        java.math.BigDecimal.valueOf(Math.min(m.maxBits, 63))) <= 0) {
                    // a constant count within 0 .. MAXBITS (6.3.5)
                    int n = nv.asNumber().intValue();
                    expr(c, args.get(0));
                    cb.loadConstant(n);
                    if (i.function() == TokenKind.SHIFTL) {
                        cb.lshl();
                        mask(cb, size);
                    } else {
                        cb.lushr();
                    }
                    return;
                }
                expr(c, args.get(0));
                exprLong(c, args.get(1));
                cb.loadConstant(m.maxBits);
                loadSite(cb, site("6.3.5/C1", "the shift count ", " must be non-negative and at most MAXBITS (6.3.5)",
                        c.where));
                cb.loadConstant(size);
                cb.invokestatic(TABLES, i.function() == TokenKind.SHIFTL ? "shiftl" : "shiftr",
                        MethodTypeDesc.of(CD_long, CD_long, CD_long, CD_long, SITE, CD_int));
            }
            case ABS -> {
                expr(c, args.getFirst());
                if (i.type() instanceof Type.Int t) {
                    String s = rangeSite(t, c.where, "5.1.1");
                    K rk = kind(t);
                    toKind(cb, kind(args.getFirst().type()), rk);
                    loadSite(cb, s);
                    cb.invokestatic(INTS, "abs", MethodTypeDesc.of(rk.cd(), rk.cd(), SITE));
                    checkIntRange(c, t, s);
                } else {
                    K k = kind(i.type());
                    widen(cb, kind(args.getFirst().type()), k);
                    if (mil1750a && i.type() instanceof Type.Float t) {
                        loadSite(cb, rangeSite(t, c.where, "5.1.2"));
                        cb.invokestatic(FLOATS1750, "abs", MethodTypeDesc.of(CD_double, CD_double, SITE));
                    } else {
                        cb.invokestatic(MATH, "abs", MethodTypeDesc.of(k.cd(), k.cd()));
                    }
                }
            }
            case SGN -> {
                K k = kind(args.getFirst().type());
                expr(c, args.getFirst());
                switch (k) {
                    case I -> cb.invokestatic(ClassDesc.of("java.lang.Integer"), "signum", MethodTypeDesc.of(CD_int,
                            CD_int));
                    case J -> cb.invokestatic(ClassDesc.of("java.lang.Long"), "signum", MethodTypeDesc.of(CD_int,
                            CD_long));
                    case F -> {
                        cb.invokestatic(MATH, "signum", MethodTypeDesc.of(CD_float, CD_float));
                        cb.f2i();
                    }
                    case D -> {
                        cb.invokestatic(MATH, "signum", MethodTypeDesc.of(CD_double, CD_double));
                        cb.d2i();
                    }
                    default -> throw new Unsupported("SGN of " + args.getFirst().type());
                }
                // the sign is an int; the result type is S 1
                toKind(cb, K.I, kind(i.type()));
            }
            case LOC -> {
                BFormula a = args.getFirst();
                MemPlace p = a instanceof BFormula.NameArg ? null : memPlace(c, a);
                if (p == null) {
                    throw new Unsupported("LOC of " + a.getClass().getSimpleName());
                }
                // the address of the word that contains the first bit (6.3.1)
                p.bit().run();
                cb.loadConstant((long) m.bitsInWord);
                cb.ldiv();
                cb.loadConstant((long) m.locsInWord);
                cb.lmul();
            }
            case NEXT -> {
                if (i.type() instanceof Type.Pointer || i.type() instanceof Type.NullPointer
                        || args.get(0).type() instanceof Type.Pointer) {
                    mem(cb);
                    expr(c, args.get(0));
                    exprLong(c, args.get(1));
                    cb.loadConstant(m.locsInWord);
                    loadSite(cb, site("6.3.2/C4", "NEXT", " does not give the address of a word of storage (6.3.2)",
                            c.where));
                    cb.invokevirtual(MEMORY, "next", MethodTypeDesc.of(CD_long, CD_long, CD_long, CD_int, SITE));
                    return;
                }
                if (!(i.type() instanceof Type.Status st)) {
                    throw new Unsupported("NEXT of " + i.type());
                }
                StatusList list = st.list();
                expr(c, args.get(0));
                exprLong(c, args.get(1));
                long[] reps = new long[list.constants().size()];
                for (int j = 0; j < reps.length; j++) {
                    reps[j] = list.reps().get(j);
                }
                cb.getstatic(PROG, repsField(list), CD_long.arrayType());
                loadSite(cb, site("6.3.2/C3", "NEXT", " lies outside the status list (6.3.2)", c.where, list));
                cb.invokestatic(TABLES, "next", MethodTypeDesc.of(CD_long, CD_long, CD_long, CD_long.arrayType(), SITE));
            }
            case LBOUND, UBOUND, NENT -> {
                if (i.value() != null) {
                    pushConstant(cb, i.value(), i.type(), kind(i.type()));
                    return;
                }
                // a formal table with * dimensions: LBOUND is zero and UBOUND NN-1 (6.3.9), NENT their
                // product (6.3.12)
                if (!(args.getFirst() instanceof BFormula.TableRef tr) || tr.table() == null) {
                    throw new Unsupported(i.function() + " here");
                }
                Symbol.Table table = (Symbol.Table) def(tr.table());
                int dims = table.shape.dims.size();
                java.util.function.IntConsumer count;
                if (inMemory(table)) {
                    count = n -> memCount(c, table.shape, n);
                } else {
                    Access x = access(c, tr.table());
                    count = n -> x.count(cb, n);
                }
                if (i.function() == TokenKind.NENT) {
                    cb.lconst_1();
                    for (int d = 0; d < dims; d++) {
                        count.accept(d);
                        cb.lmul();
                    }
                    toKind(cb, K.J, kind(i.type()));
                    return;
                }
                Value dv = args.get(1).value();
                if (dv == null) {
                    throw new Unsupported("a dimension number that is not known at compile time");
                }
                int d = dv.asNumber().intValueExact();
                if (i.function() == TokenKind.LBOUND) {
                    cb.lconst_0();
                } else {
                    count.accept(d);
                    cb.lconst_1();
                    cb.lsub();
                }
                toKind(cb, K.J, kind(i.type()));
            }
            default -> {
                if (i.value() != null) {
                    pushConstant(cb, i.value(), i.type(), kind(i.type()));
                    return;
                }
                throw new Unsupported("the intrinsic function " + i.function());
            }
        }
    }

    private final Map<String, String> repFields = new HashMap<>();

    /** A static final field with the representations of the constants of a status list, in order. */
    private String repsField(StatusList list) {
        return repFields.computeIfAbsent(list.toString(), k -> {
            String f = fresh("R");
            constField(f, CD_long.arrayType());
            constants.add(cb -> {
                int n = list.constants().size();
                cb.loadConstant(n);
                cb.newarray(TypeKind.LONG);
                for (int j = 0; j < n; j++) {
                    cb.dup();
                    cb.loadConstant(j);
                    cb.loadConstant(list.reps().get(j));
                    cb.lastore();
                }
                cb.putstatic(PROG, f, CD_long.arrayType());
            });
            return f;
        });
    }

    // ================================================================== calls (3, 4.5)

    /**
     * Invokes a subroutine. A function leaves its value on the stack when {@code value} is true.
     */
    private void call(Ctx c, Symbol.Subroutine sub, List<BFormula> ins, List<BFormula> outs, Symbol.Label abortLabel,
            boolean value) {
        boolean outer = c.abortCall;
        c.abortCall = abortLabel != null;
        try {
            callOf(c, sub, ins, outs, abortLabel, value);
        } finally {
            c.abortCall = outer;
        }
    }

    private void callOf(Ctx c, Symbol.Subroutine sub, List<BFormula> ins, List<BFormula> outs, Symbol.Label abortLabel,
            boolean value) {
        CodeBuilder cb = c.cb;
        if (sub.role == Symbol.Role.INPUT) {
            formalCall(c, sub, ins, outs, abortLabel, value);
            return;
        }
        Label start = null;
        if (abortLabel != null) {
            start = cb.newBoundLabel();
        }
        if (sub.machineSpecific) {
            mathFunction(c, sub, ins);
        } else {
            Meth mt = meth(sub);
            if (mt == null) {
                library(c, sub, ins, outs, value);
            } else {
                userCall(c, mt, ins, outs);
            }
        }
        if (abortLabel != null) {
            Label end = cb.newBoundLabel();
            Label after = cb.newLabel();
            cb.goto_(after);
            Label handler = cb.newBoundLabel();
            cb.pop();
            jump(c, abortLabel);
            cb.exceptionCatch(start, end, handler, ABORT);
            cb.labelBinding(after);
        }
        if (!value && sub.function) {
            K k = kind(sub.result);
            if (k.tk().slotSize() == 2) {
                cb.pop2();
            } else {
                cb.pop();
            }
        }
    }

    private void userCall(Ctx c, Meth mt, List<BFormula> ins, List<BFormula> outs) {
        CodeBuilder cb = c.cb;
        Symbol.Subroutine def = mt.def();
        recursionCheck(c, mt);
        if (captures.nested(def)) {
            loadFrame(c, captures.parent(def).subroutine());
        }
        List<Runnable> after = pushArguments(c, def, ins, outs, i -> cb.getstatic(PROG, mt.outFields().get(i),
                kind(((Symbol.Item) def.outputs.get(i).symbol).type).cd()));
        cb.invokestatic(PROG, mt.name(), mt.desc());
        if (def.function) {
            unassignedCheck(c, mt);
        }
        for (Runnable r : after) {
            r.run();
        }
    }

    /**
     * Pushes the JVM arguments of a call of {@code def} (after the frame, for a nested subroutine)
     * and returns what remains to be done after the invocation: the assignments to the actual
     * output parameters (3.3). {@code outValue} pushes the value of output parameter {@code i}
     * bound by value-result or result, in the type of the formal parameter.
     */
    private List<Runnable> pushArguments(Ctx c, Symbol.Subroutine def, List<BFormula> ins, List<BFormula> outs,
            java.util.function.IntConsumer outValue) {
        CodeBuilder cb = c.cb;
        List<Runnable> after = new ArrayList<>();
        for (int i = 0; i < ins.size(); i++) {
            BFormula a = ins.get(i);
            Symbol.Subroutine.Param p = def.inputs.get(i);
            switch (p.symbol) {
                case Symbol.Table ft -> tableArgument(c, ft, a);
                case Symbol.Subroutine s -> subroutineArgument(c, a);
                case Symbol.Label l -> labelArgument(c, a);
                case Symbol.Item formal -> {
                    if ("BYREF".equals(p.binding)) {
                        refArgument(c, formal, a, false, after);
                    } else {
                        itemArgument(c, a, formal);
                    }
                }
                default -> throw new Unsupported("parameters of kind " + p.symbol.kind());
            }
        }
        for (int i = 0; i < outs.size(); i++) {
            BFormula a = outs.get(i);
            Symbol.Subroutine.Param p = def.outputs.get(i);
            switch (p.symbol) {
                case Symbol.Table ft -> tableArgument(c, ft, a);
                case Symbol.Item formal -> {
                    if ("BYREF".equals(p.binding)) {
                        refArgument(c, formal, a, true, after);
                        continue;
                    }
                    K fk = kind(formal.type);
                    spillPlace(c, a);
                    if ("BYRES".equals(p.binding)) {
                        if (!(a instanceof BFormula.ItemRef r && r.pointer() == null)) {
                            // the place of the actual is determined, and checked, before the invocation
                            outputValue(c, a, a.type());
                            K ak = kind(a.type());
                            if (ak == K.J || ak == K.D) {
                                cb.pop2();
                            } else {
                                cb.pop();
                            }
                        }
                        zero(cb, fk, formal.type);
                    } else if (formal.type instanceof Type.Float) {
                        outputValue(c, a, formal.type);
                        convert(c, a.type(), formal.type, ' ', true);
                    } else {
                        itemArgument(c, a, formal);
                    }
                    int index = i;
                    Runnable st = savedStore(c, a, () -> {
                        outValue.accept(index);
                        convert(c, formal.type, a.type(), ' ', true);
                    });
                    after.add(st);
                }
                default -> throw new Unsupported("output parameters of kind " + p.symbol.kind());
            }
        }
        return after;
    }

    /** Pushes the value of an actual parameter bound to a formal item by value (3.3). */
    private void itemArgument(Ctx c, BFormula a, Symbol.Item formal) {
        if (a.type() instanceof Type.Fixed at && formal.type instanceof Type.Fixed) {
            // the exact value, rounded once as the formal stores it
            fixedBind(c, fixedExpr(c, a), at, formal.type, formal.rounding);
            return;
        }
        expr(c, a);
        convert(c, a.type(), formal.type, ' ', true);
    }

    /**
     * Pushes an actual parameter for a formal item bound by reference (3.3): the place of the
     * actual when it is a variable of the formal's type in a place of its own, else a temporary
     * holding its value, which an output parameter copies back after the invocation.
     */
    private void refArgument(Ctx c, Symbol.Item formal, BFormula a, boolean output, List<Runnable> after) {
        CodeBuilder cb = c.cb;
        K k = kind(formal.type);
        if (residentRef(formal)) {
            memRefArgument(c, formal, a, output, after);
            return;
        }
        if (referencable(c, a, formal.type)) {
            pushRef(c, a, k);
            return;
        }
        if (storageReference(c, a, formal.type)) {
            // the formal parameter must denote the actual parameter itself (3.3), but a formal
            // item bound by reference is an element of an array, not a place in the memory
            throw new Unsupported("the " + variableName(a) + " in storage as an actual parameter bound by reference");
        }
        if (output) {
            spillPlace(c, a);
        }
        int t = c.local(TypeKind.REFERENCE);
        if (k == K.C) {
            expr(c, a);
            convert(c, a.type(), formal.type, ' ', true);
            cb.invokestatic(CHARS, "copy", MethodTypeDesc.of(BYTES, BYTES));
            cb.astore(t);
            cb.aload(t);
            if (output) {
                after.add(savedStore(c, a, () -> {
                    cb.aload(t);
                    convert(c, formal.type, a.type(), ' ', true);
                }));
            }
            return;
        }
        newTableArray(cb, k, 1, formal.type);
        cb.dup();
        cb.iconst_0();
        if (output) {
            outputValue(c, a, formal.type);
        } else {
            expr(c, a);
        }
        convert(c, a.type(), formal.type, ' ', true);
        storeElement(cb, formal.type);
        cb.astore(t);
        cb.aload(t);
        cb.iconst_0();
        if (output) {
            after.add(savedStore(c, a, () -> {
                cb.aload(t);
                cb.iconst_0();
                loadElement(cb, formal.type);
                convert(c, formal.type, a.type(), ' ', true);
            }));
        }
    }

    /**
     * Pushes an actual parameter for a formal item bound by reference that lives in the memory: the
     * first word of the actual parameter in the memory, so that the formal parameter denotes it
     * (3.3); or, for an actual parameter that cannot be passed by reference, the first word of a
     * temporary pushed on the stack of the memory, which an output parameter copies back after the
     * invocation (3.3, BYREF).
     */
    private void memRefArgument(Ctx c, Symbol.Item formal, BFormula a, boolean output, List<Runnable> after) {
        CodeBuilder cb = c.cb;
        if (storageReference(c, a, formal.type)) {
            if (!wordAligned(a)) {
                throw new Unsupported("an entry of a tight table as the actual parameter of the formal parameter "
                        + formal.name() + " in storage");
            }
            memPlace(c, a).bit().run();
            cb.loadConstant((long) m.bitsInWord);
            cb.ldiv();
            return;
        }
        if (referencable(c, a, formal.type)) {
            throw new Unsupported("the " + variableName(a) + ", which is not in storage, as the actual parameter"
                    + " of the formal parameter " + formal.name() + " in storage");
        }
        if (c.abortCall) {
            // the abort-phrase would leave the temporary on the stack of the memory
            throw new Unsupported("a temporary in storage for a call with an abort-phrase");
        }
        if (output) {
            spillPlace(c, a);
        }
        int mark = c.local(TypeKind.LONG);
        mem(cb);
        cb.invokevirtual(MEMORY, "stackMark", MethodTypeDesc.of(CD_long));
        cb.lstore(mark);
        int base = c.local(TypeKind.LONG);
        mem(cb);
        cb.loadConstant(Math.max(1L, types.words(types.storageBits(formal.type))));
        cb.invokevirtual(MEMORY, "push", MethodTypeDesc.of(CD_long, CD_long));
        cb.lstore(base);
        MemPlace tmp = at(c, formal.type, types.storageBits(formal.type), () -> cb.lload(base), 0);
        memStore(c, tmp, () -> {
            if (output) {
                outputValue(c, a, formal.type);
            } else {
                expr(c, a);
            }
            convert(c, a.type(), formal.type, ' ', true);
        });
        cb.lload(base);
        if (output) {
            after.add(savedStore(c, a, () -> {
                memLoadRaw(c, tmp);
                convert(c, formal.type, a.type(), ' ', true);
            }));
        }
        after.add(() -> {
            mem(cb);
            cb.lload(mark);
            cb.invokevirtual(MEMORY, "pop", MethodTypeDesc.of(CD_void, CD_long));
        });
    }

    /**
     * Whether an actual parameter is a variable in the memory that reference binding must denote
     * itself (3.3), as the interpreter binds it: a variable of the formal's type that may occupy
     * whole words of its own. Only a place that can never start at a word is left to a temporary,
     * as 3.3 requires for an actual parameter that cannot be passed by reference.
     */
    private boolean storageReference(Ctx c, BFormula a, Type type) {
        if (!(a instanceof BFormula.ItemRef || a instanceof BFormula.TableItemRef || a instanceof BFormula.TableRef
                || a instanceof BFormula.Deref || a instanceof BFormula.BlockRef)) {
            return false;
        }
        if (!types.equivalent(a.type(), type)) {
            return false;
        }
        MemPlace mp = memPlace(c, a);
        if (mp == null || mp.width() != types.storageBits(type)) {
            return false;
        }
        int w = m.bitsInWord;
        return switch (a) {
            case BFormula.TableItemRef r -> r.item().owner.tight() || r.item().bit % w == 0;
            case BFormula.TableRef r -> {
                TableShape s = r.table() == null ? null : r.table().shape;
                if (s == null || s.tight()) {
                    yield true;
                }
                TableShape e = s.entryShape();
                yield !(e.specified && !e.entryStarBit && e.entryBit % w != 0);
            }
            default -> true;
        };
    }

    /** The name of a variable for a message. */
    private static String variableName(BFormula a) {
        return switch (a) {
            case BFormula.ItemRef r -> "item " + r.item().name();
            case BFormula.TableItemRef r -> "item " + r.item().name();
            case BFormula.TableRef r -> r.table() == null ? "table entry" : "entry of " + r.table().name();
            case BFormula.BlockRef r -> "block " + r.block().name();
            default -> "dereferenced object";
        };
    }

    /** Whether a formal parameter of a type can denote the actual parameter itself (3.3). */
    private boolean referencable(Ctx c, BFormula a, Type type) {
        if (!types.equivalent(a.type(), type)) {
            return false;
        }
        K k = kind(type);
        if (memPlace(c, a) != null) {
            return false;
        }
        return switch (a) {
            case BFormula.ItemRef r -> r.pointer() == null && (k == K.C || switch (itemLoc(c, r.item())) {
                case Ref x -> true;
                case FieldBox x -> true;
                default -> false;
            });
            case BFormula.TableItemRef r -> r.pointer() == null && r.item().table != null && !r.item().owner.isType
                    && alignedItem(r.item());
            case BFormula.TableRef r -> r.pointer() == null && r.subscript() != null && r.table() != null
                    && r.table().shape.entryShape().entryType != null && alignedEntry(r.table().shape);
            default -> false;
        };
    }

    /**
     * Whether a table item occupies whole words of its own in every entry, as an item declared
     * alone does; only then can a formal item bound by reference denote it (3.3).
     */
    private boolean alignedItem(Symbol.TableItem item) {
        TableShape owner = item.owner;
        if (owner.tight()) {
            return false;
        }
        boolean packed = owner.specified || Types.packing(owner, item) != 'N';
        long width = packed ? item.bits : types.storageBits(item.type);
        return item.bit == 0 && width == types.storageBits(item.type);
    }

    private boolean alignedEntry(TableShape s) {
        TableShape e = s.entryShape();
        if (s.tight()) {
            return false;
        }
        long width;
        if (e.specified) {
            if (!e.entryStarBit && e.entryBit != 0) {
                return false;
            }
            width = e.entryStarBit ? types.storageBits(e.entryType) : types.bitSize(e.entryType);
        } else {
            width = e.entryBits > 0 ? e.entryBits : types.storageBits(e.entryType);
        }
        return width == types.storageBits(e.entryType);
    }

    /** Pushes the place of a variable for a formal item bound by reference. */
    private void pushRef(Ctx c, BFormula a, K k) {
        CodeBuilder cb = c.cb;
        switch (a) {
            case BFormula.ItemRef r -> {
                switch (itemLoc(c, r.item())) {
                    case Ref x -> {
                        cb.aload(x.array());
                        loadIndex(cb, x);
                    }
                    case FieldBox x -> {
                        cb.getstatic(PROG, x.name(), tableArray(r.item().type));
                        cb.iconst_0();
                    }
                    case Slot x -> cb.aload(x.slot());
                    case Field x -> cb.getstatic(PROG, x.name(), BYTES);
                }
            }
            case BFormula.TableItemRef r -> {
                elementAddress(c, r.item().table, r.item(), r.subscript(), r.pointer(), r.item().owner);
                if (k == K.C) {
                    cb.aaload();
                }
            }
            case BFormula.TableRef r -> {
                elementAddress(c, r.table(), null, r.subscript(), r.pointer(), r.table().shape);
                if (k == K.C) {
                    cb.aaload();
                }
            }
            default -> throw new IllegalStateException();
        }
    }

    /** Pushes an actual statement-name parameter (3.3): a GOTO to it, which the invocation that passed it catches. */
    private void labelArgument(Ctx c, BFormula a) {
        CodeBuilder cb = c.cb;
        if (!(a instanceof BFormula.NameArg n) || !(n.symbol() instanceof Symbol.Label l)) {
            throw new Unsupported("an actual statement-name parameter of the form " + a.getClass().getSimpleName());
        }
        if (l.role == Symbol.Role.INPUT) {
            Integer slot = c.slots.get(l);
            if (slot == null) {
                throw new Unsupported("the formal statement name " + l.name() + " here");
            }
            cb.aload(slot);
            return;
        }
        if (c.tokenSlot < 0 || Captures.owner(l) != c.sub) {
            throw new Unsupported("the statement name " + l.name() + " as a parameter here");
        }
        int index = c.passed.indexOf(l);
        if (index < 0) {
            index = c.passed.size();
            c.passed.add(l);
        }
        cb.new_(GOTO);
        cb.dup();
        cb.aload(c.tokenSlot);
        cb.loadConstant(index);
        cb.invokespecial(GOTO, "<init>", MethodTypeDesc.of(CD_void, OBJECT, CD_int));
    }

    private final Map<Symbol.Subroutine, String> procFields = new IdentityHashMap<>();

    /** Pushes an actual subroutine parameter: a Proc with its id, and its environment if it is nested. */
    private void subroutineArgument(Ctx c, BFormula a) {
        CodeBuilder cb = c.cb;
        if (!(a instanceof BFormula.NameArg n) || !(n.symbol() instanceof Symbol.Subroutine s)) {
            throw new Unsupported("an actual subroutine parameter of the form " + a.getClass().getSimpleName());
        }
        if (s.role == Symbol.Role.INPUT) {
            Integer slot = c.slots.get(s);
            if (slot == null) {
                throw new Unsupported("the formal subroutine " + s.name() + " here");
            }
            cb.aload(slot);
            return;
        }
        Meth mt = meth(s);
        if (mt == null || s.machineSpecific) {
            throw new Unsupported("a subroutine of the library as a parameter");
        }
        Symbol.Subroutine def = mt.def();
        int id = subArgs.id(def);
        if (captures.nested(def)) {
            cb.new_(PROC);
            cb.dup();
            cb.loadConstant(id);
            loadFrame(c, captures.parent(def).subroutine());
            cb.invokespecial(PROC, "<init>", MethodTypeDesc.of(CD_void, CD_int, OBJECTS));
            return;
        }
        String f = procFields.computeIfAbsent(def, d -> {
            String name = fresh("P");
            constField(name, PROC);
            constants.add(b -> {
                b.new_(PROC);
                b.dup();
                b.loadConstant(id);
                b.aconst_null();
                b.invokespecial(PROC, "<init>", MethodTypeDesc.of(CD_void, CD_int, OBJECTS));
                b.putstatic(PROG, name, PROC);
            });
            return name;
        });
        cb.getstatic(PROG, f, PROC);
    }

    /** The descriptor of a subroutine's method without the frame argument of a nested subroutine. */
    private MethodTypeDesc plainDesc(Meth mt) {
        MethodTypeDesc d = mt.desc();
        return captures.nested(mt.def()) ? d.dropParameterTypes(0, 1) : d;
    }

    /**
     * Invokes a formal subroutine: evaluates the actual parameters once, then selects the method of
     * the actual subroutine by its id among the subroutines the formal can denote.
     */
    private void formalCall(Ctx c, Symbol.Subroutine formal, List<BFormula> ins, List<BFormula> outs,
            Symbol.Label abortLabel, boolean value) {
        CodeBuilder cb = c.cb;
        Integer procSlot = c.slots.get(formal);
        if (procSlot == null) {
            throw new Unsupported("the formal subroutine " + formal.name() + " here");
        }
        List<Symbol.Subroutine> targets = subArgs.actuals(formal);
        if (targets.isEmpty()) {
            // no call in the complete program binds the formal, so this invocation cannot be reached
            loadSite(cb, site(null, "the formal subroutine " + formal.name() + " has no actual parameter", "", c.where));
            cb.invokestatic(SITE, "plain", MethodTypeDesc.of(ERROR, SITE));
            cb.athrow();
            if (value && formal.function) {
                zero(cb, kind(formal.result), formal.result);
            }
            return;
        }
        List<Meth> meths = new ArrayList<>();
        for (Symbol.Subroutine t : targets) {
            Meth mt = meth(t);
            if (mt == null) {
                throw new Unsupported("a subroutine of the library as a parameter");
            }
            meths.add(mt);
        }
        Meth firstMeth = meths.getFirst();
        Symbol.Subroutine first = firstMeth.def();
        MethodTypeDesc plain = plainDesc(firstMeth);
        for (Meth mt : meths) {
            if (!plainDesc(mt).equals(plain) || !sameBindings(mt.def(), first)) {
                throw new Unsupported("actual subroutines of different signatures");
            }
        }
        Label start = abortLabel != null ? cb.newBoundLabel() : null;
        // the actual parameters, in the types of the first subroutine's formal parameters
        int nOut = outs.size();
        int[] outTemps = new int[nOut];
        TypeKind[] outKinds = new TypeKind[nOut];
        for (int i = 0; i < nOut; i++) {
            outTemps[i] = -1;
            if (firstMeth.outFields().get(i) != null) {
                outKinds[i] = kind(((Symbol.Item) first.outputs.get(i).symbol).type).tk();
                outTemps[i] = c.local(outKinds[i]);
            }
        }
        List<Runnable> after = pushArguments(c, first, ins, outs, i -> cb.loadLocal(outKinds[i], outTemps[i]));
        List<ClassDesc> ps = plain.parameterList();
        int[] temps = new int[ps.size()];
        for (int i = ps.size() - 1; i >= 0; i--) {
            TypeKind tk = TypeKind.from(ps.get(i));
            temps[i] = c.local(tk);
            cb.storeLocal(tk, temps[i]);
        }
        K rk = first.function ? kind(first.result) : null;
        int result = rk == null ? -1 : c.local(rk.tk());
        Label join = cb.newLabel();
        Label fail = cb.newLabel();
        List<java.lang.classfile.instruction.SwitchCase> cases = new ArrayList<>();
        Label[] labels = new Label[meths.size()];
        for (int j = 0; j < meths.size(); j++) {
            labels[j] = cb.newLabel();
            cases.add(java.lang.classfile.instruction.SwitchCase.of(subArgs.id(meths.get(j).def()), labels[j]));
        }
        cases.sort(java.util.Comparator.comparingInt(java.lang.classfile.instruction.SwitchCase::caseValue));
        cb.aload(procSlot);
        cb.getfield(PROC, "id", CD_int);
        cb.lookupswitch(fail, cases);
        for (int j = 0; j < meths.size(); j++) {
            Meth mt = meths.get(j);
            cb.labelBinding(labels[j]);
            recursionCheck(c, mt);
            if (captures.nested(mt.def())) {
                cb.aload(procSlot);
                cb.getfield(PROC, "env", OBJECTS);
            }
            for (int i = 0; i < ps.size(); i++) {
                cb.loadLocal(TypeKind.from(ps.get(i)), temps[i]);
            }
            cb.invokestatic(PROG, mt.name(), mt.desc());
            if (rk != null) {
                cb.storeLocal(rk.tk(), result);
                unassignedCheck(c, mt);
            }
            for (int i = 0; i < nOut; i++) {
                if (outTemps[i] >= 0) {
                    cb.getstatic(PROG, mt.outFields().get(i), kind(((Symbol.Item) mt.def().outputs.get(i).symbol).type)
                            .cd());
                    cb.storeLocal(outKinds[i], outTemps[i]);
                }
            }
            cb.goto_(join);
        }
        cb.labelBinding(fail);
        loadSite(cb, site(null, "the formal subroutine " + formal.name() + " has no actual parameter", "", c.where));
        cb.invokestatic(SITE, "plain", MethodTypeDesc.of(ERROR, SITE));
        cb.athrow();
        cb.labelBinding(join);
        for (Runnable r : after) {
            r.run();
        }
        if (abortLabel != null) {
            Label end = cb.newBoundLabel();
            Label afterAbort = cb.newLabel();
            cb.goto_(afterAbort);
            Label handler = cb.newBoundLabel();
            cb.pop();
            jump(c, abortLabel);
            cb.exceptionCatch(start, end, handler, ABORT);
            cb.labelBinding(afterAbort);
        }
        if (value && rk != null) {
            cb.loadLocal(rk.tk(), result);
        }
    }

    private static boolean sameBindings(Symbol.Subroutine a, Symbol.Subroutine b) {
        if (a.inputs.size() != b.inputs.size() || a.outputs.size() != b.outputs.size()) {
            return false;
        }
        for (int i = 0; i < a.inputs.size(); i++) {
            if (!java.util.Objects.equals(a.inputs.get(i).binding, b.inputs.get(i).binding)) {
                return false;
            }
        }
        for (int i = 0; i < a.outputs.size(); i++) {
            if (!java.util.Objects.equals(a.outputs.get(i).binding, b.outputs.get(i).binding)) {
                return false;
            }
        }
        return true;
    }

    private void recursionCheck(Ctx c, Meth mt) {
        if (mt.activeField() == null) {
            return;
        }
        CodeBuilder cb = c.cb;
        Symbol.Subroutine def = mt.def();
        // in a single task a re-entrant invocation is a recursive one (3.1, 3.2)
        cb.getstatic(PROG, mt.activeField(), CD_int);
        Label ok = cb.newLabel();
        cb.ifeq(ok);
        loadSite(cb, site(def.function ? "3.2/C5" : "3.1/C3", def.name() + " is invoked recursively, but it is not"
                + " declared REC (" + (def.function ? "3.2" : "3.1") + ")", "", c.where));
        cb.invokestatic(SITE, "plain", MethodTypeDesc.of(ERROR, SITE));
        cb.athrow();
        cb.labelBinding(ok);
    }

    private void unassignedCheck(Ctx c, Meth mt) {
        CodeBuilder cb = c.cb;
        Symbol.Subroutine def = mt.def();
        cb.getstatic(PROG, mt.unassignedField(), CD_boolean);
        Label ok = cb.newLabel();
        cb.ifeq(ok);
        cb.iconst_0();
        cb.putstatic(PROG, mt.unassignedField(), CD_boolean);
        loadSite(cb, site("3.2/C7", "the function " + def.name() + " returns without a value assigned to its name"
                + " (3.2)", "", c.where));
        cb.invokestatic(SITE, "plain", MethodTypeDesc.of(ERROR, SITE));
        cb.athrow();
        cb.labelBinding(ok);
    }

    /** Pushes an actual table parameter: its arrays in the order of the formal's items, then the * counts. */
    private void tableArgument(Ctx c, Symbol.Table formal, BFormula a) {
        CodeBuilder cb = c.cb;
        if (inMemory(formal)) {
            // a formal table in the memory: the first word of the actual table in the memory
            if (!(a instanceof BFormula.TableRef r) || r.subscript() != null || r.pointer() != null
                    || r.table() == null) {
                throw new Unsupported("an actual table parameter that is not a table name");
            }
            if (!inMemory(r.table())) {
                throw new Unsupported("the table " + r.table().name() + ", which is not in storage, as the actual"
                        + " parameter of the formal table " + formal.name() + " in storage");
            }
            Symbol.Table actual = (Symbol.Table) def(r.table());
            dataWord(c, actual, null);
            for (int d = 0; d < formal.shape.dims.size(); d++) {
                if (formal.shape.dims.get(d).star()) {
                    memCount(c, actual.shape, d);
                }
            }
            return;
        }
        if (!(a instanceof BFormula.TableRef r) || r.subscript() != null || r.pointer() != null) {
            throw new Unsupported("an actual table parameter that is not a table name");
        }
        Access x = access(c, r.table());
        List<Type> fts = entryTypes(formal.shape);
        if (fts.size() != x.kinds.length) {
            throw new Unsupported("an actual table whose entries differ from the formal's");
        }
        for (int i = 0; i < fts.size(); i++) {
            if (kind(fts.get(i)) != x.kinds[i] || !tableArray(fts.get(i)).equals(tableArray(x.types[i]))) {
                throw new Unsupported("an actual table whose entries differ from the formal's");
            }
            x.load(cb, i);
        }
        for (int d = 0; d < formal.shape.dims.size(); d++) {
            if (formal.shape.dims.get(d).star()) {
                x.count(cb, d);
            }
        }
    }

    /**
     * A store into an actual output parameter after the invocation, into the place determined
     * before it: the parts of the place that the invocation could change were evaluated into
     * locals by {@link #spillPlace}, and the store takes them from there.
     */
    private Runnable savedStore(Ctx c, BFormula a, Runnable value) {
        List<BFormula> parts = c.placeParts.remove(a);
        return () -> {
            store(c, a, value);
            if (parts != null) {
                parts.forEach(c.spills::remove);
            }
        };
    }

    /**
     * Evaluates the subscripts and pointers of an actual output parameter that an invocation could
     * change into locals, before the invocation, as the place of the actual is determined then
     * (3.3); later evaluations of these formulas load the locals.
     */
    private void spillPlace(Ctx c, BFormula a) {
        List<BFormula> parts = new ArrayList<>();
        placeParts(a, parts);
        for (BFormula f : parts) {
            K k = kind(f.type());
            expr(c, f);
            int slot = c.local(k.tk());
            c.cb.storeLocal(k.tk(), slot);
            c.spills.put(f, slot);
        }
        if (!parts.isEmpty()) {
            c.placeParts.put(a, parts);
        }
    }

    private void placeParts(BFormula a, List<BFormula> parts) {
        switch (a) {
            case BFormula.ItemRef r -> impure(r.pointer(), parts);
            case BFormula.TableItemRef r -> {
                impure(r.pointer(), parts);
                if (r.subscript() != null) {
                    r.subscript().forEach(s -> impure(s, parts));
                }
            }
            case BFormula.TableRef r -> {
                impure(r.pointer(), parts);
                if (r.subscript() != null) {
                    r.subscript().forEach(s -> impure(s, parts));
                }
            }
            case BFormula.Deref d -> {
                impure(d.pointer(), parts);
                if (d.subscript() != null) {
                    d.subscript().forEach(s -> impure(s, parts));
                }
            }
            case BFormula.Intrinsic i when i.function() == TokenKind.BYTE || i.function() == TokenKind.BIT -> {
                placeParts(i.arguments().get(0), parts);
                impure(i.arguments().get(1), parts);
                impure(i.arguments().get(2), parts);
            }
            default -> throw new Unsupported("an output parameter of the form " + a.getClass().getSimpleName());
        }
    }

    private void impure(BFormula f, List<BFormula> parts) {
        if (f != null && !pure(f) && isScalar(f.type())) {
            parts.add(f);
        }
    }

    /** Whether a formula reads only constants, control letters and items that no call can change. */
    private boolean pure(BFormula f) {
        return switch (f) {
            case BFormula.Literal l -> true;
            case BFormula.LetterRef l -> true;
            case BFormula.ItemRef r -> r.value() != null || (r.pointer() == null && automatic(def(r.item())));
            case BFormula.Implicit i -> pure(i.operand());
            case BFormula.Convert cv -> pure(cv.operand());
            case BFormula.MachineParameter p -> true;
            default -> f.value() != null;
        };
    }

    private void mathFunction(Ctx c, Symbol.Subroutine sub, List<BFormula> ins) {
        CodeBuilder cb = c.cb;
        String name = sub.name();
        BFormula a = ins.getFirst();
        Type t = a.type();
        expr(c, a);
        widen(cb, kind(t), K.D);
        if (name.equals("FLOOR") || name.equals("CEILING")) {
            cb.loadConstant(name.equals("CEILING") ? 1 : 0);
            Type.Int it = new Type.Int(true, m.maxIntSize);
            cb.loadConstant(Machine.minInt(m.maxIntSize).longValue());
            cb.loadConstant(Machine.maxInt(m.maxIntSize).longValue());
            loadSite(cb, rangeSite(it, c.where, "5.1.1"));
            cb.invokestatic(FLOATS, "floor", MethodTypeDesc.of(CD_long, CD_double, CD_boolean, CD_long, CD_long, SITE));
            toKind(cb, K.J, kind(it));
            return;
        }
        MethodTypeDesc d1 = MethodTypeDesc.of(CD_double, CD_double);
        MethodTypeDesc dd = MethodTypeDesc.of(CD_double, CD_double, SITE);
        switch (name) {
            case "SQRT" -> {
                loadSite(cb, domain(c, name, "the argument is negative"));
                cb.invokestatic(RT, "sqrt", dd);
            }
            case "SIN" -> cb.invokestatic(MATH, "sin", d1);
            case "COS" -> cb.invokestatic(MATH, "cos", d1);
            case "TAN" -> cb.invokestatic(MATH, "tan", d1);
            case "ARCSIN" -> {
                loadSite(cb, domain(c, name, "the argument lies outside -1 .. 1"));
                cb.invokestatic(RT, "asin", dd);
            }
            case "ARCCOS" -> {
                loadSite(cb, domain(c, name, "the argument lies outside -1 .. 1"));
                cb.invokestatic(RT, "acos", dd);
            }
            case "ARCTAN" -> cb.invokestatic(MATH, "atan", d1);
            case "EXP" -> cb.invokestatic(RT, "exp", d1);
            case "LN" -> {
                loadSite(cb, domain(c, name, "the argument is not positive"));
                cb.invokestatic(RT, "ln", dd);
            }
            case "LOG10" -> {
                loadSite(cb, domain(c, name, "the argument is not positive"));
                cb.invokestatic(RT, "log10", dd);
            }
            case "ARCTAN2" -> {
                expr(c, ins.get(1));
                widen(cb, kind(ins.get(1).type()), K.D);
                loadSite(cb, domain(c, name, "both arguments are zero"));
                cb.invokestatic(RT, "atan2", MethodTypeDesc.of(CD_double, CD_double, CD_double, SITE));
            }
            default -> throw new Unsupported("the machine-specific function " + name);
        }
        loadSite(cb, site(null, "the result of " + name + " is not a floating value", "", c.where));
        cb.invokestatic(FLOATS, "function", dd);
        K k = kind(t);
        String s = rangeSite(t, c.where, "5.1.2");
        if (mil1750a) {
            cb.loadConstant(digits(t));
            loadSite(cb, s);
            cb.invokestatic(FLOATS1750, "check", MethodTypeDesc.of(CD_double, CD_double, CD_int, SITE));
        } else if (k == K.F) {
            cb.dup2();
            cb.d2f();
            loadSite(cb, s);
            cb.invokestatic(FLOATS, "checkF", MethodTypeDesc.of(CD_float, CD_double, CD_float, SITE));
        } else {
            loadSite(cb, s);
            cb.invokestatic(FLOATS, "checkD", dd);
        }
    }

    private String domain(Ctx c, String name, String why) {
        return site(null, name + ": " + why + " (docs/runtime-io.md)", "", c.where);
    }

    // ================================================================== the library J73IO

    private void io(CodeBuilder cb) {
        cb.getstatic(PROG, "$io", IO);
    }

    /** Pushes an input argument converted to the formal's type and then to a {@code long}. */
    private void argLong(Ctx c, Symbol.Subroutine sub, List<BFormula> ins, int i) {
        BFormula a = ins.get(i);
        Type ft = ((Symbol.Item) sub.inputs.get(i).symbol).type;
        expr(c, a);
        convert(c, a.type(), ft, ' ', true);
        K k = kind(ft);
        if (k == K.I) {
            c.cb.i2l();
        } else if (k != K.J) {
            throw new Unsupported("library argument of type " + ft);
        }
    }

    private void argText(Ctx c, Symbol.Subroutine sub, List<BFormula> ins, int i, boolean padded) {
        BFormula a = ins.get(i);
        Type ft = ((Symbol.Item) sub.inputs.get(i).symbol).type;
        int n = ((Type.Char) ft).size();
        expr(c, a);
        if (!(a.type() instanceof Type.Char)) {
            convert(c, a.type(), ft, ' ', true);
        }
        c.cb.loadConstant(n);
        c.cb.invokestatic(RT, padded ? "padded" : "text", MethodTypeDesc.of(CD_String, BYTES, CD_int));
    }

    private void argDecimal(Ctx c, Symbol.Subroutine sub, List<BFormula> ins, int i) {
        BFormula a = ins.get(i);
        Type ft = ((Symbol.Item) sub.inputs.get(i).symbol).type;
        expr(c, a);
        convert(c, a.type(), ft, ' ', true);
        widen(c.cb, kind(ft), K.D);
        c.cb.invokestatic(RT, "decimal", MethodTypeDesc.of(BIGDEC, CD_double));
    }

    /** Stores a value of the formal's type (pushed by {@code value}) into the actual output parameter. */
    private void storeOut(Ctx c, Symbol.Subroutine sub, List<BFormula> outs, int i, Runnable value) {
        BFormula a = outs.get(i);
        Type ft = ((Symbol.Item) sub.outputs.get(i).symbol).type;
        store(c, a, () -> {
            value.run();
            if (kind(ft) == K.I) {
                // the library gives integers as longs
                c.cb.l2i();
            }
            convert(c, ft, a.type(), ' ', true);
        });
    }

    private void library(Ctx c, Symbol.Subroutine sub, List<BFormula> ins, List<BFormula> outs, boolean value) {
        CodeBuilder cb = c.cb;
        String name = sub.name();
        MethodTypeDesc vJ = MethodTypeDesc.of(CD_void, CD_long);
        MethodTypeDesc vJJ = MethodTypeDesc.of(CD_void, CD_long, CD_long);
        switch (name) {
            case "FSTAT" -> {
                cb.getstatic(PROG, repsField(((Type.Status) sub.result).list()), CD_long.arrayType());
                io(cb);
                argLong(c, sub, ins, 0);
                cb.invokevirtual(IO, "fstat", MethodTypeDesc.of(CD_int, CD_long));
                // the constants of IOSTAT are declared in the order of their ordinals in Io
                cb.laload();
            }
            case "OPENIN", "OPENOUT" -> {
                io(cb);
                argLong(c, sub, ins, 0);
                argText(c, sub, ins, 1, false);
                cb.invokevirtual(IO, name.toLowerCase(java.util.Locale.ROOT), MethodTypeDesc.of(CD_void, CD_long,
                        CD_String));
            }
            case "SHUTIN", "SHUTOUT", "REWIND", "ENDREC" -> {
                io(cb);
                argLong(c, sub, ins, 0);
                cb.invokevirtual(IO, name.toLowerCase(java.util.Locale.ROOT), vJ);
            }
            case "PUTX", "PUTT" -> {
                io(cb);
                argLong(c, sub, ins, 0);
                argLong(c, sub, ins, 1);
                cb.invokevirtual(IO, name.toLowerCase(java.util.Locale.ROOT), vJJ);
            }
            case "INPUT", "GETARG" -> {
                io(cb);
                argLong(c, sub, ins, 0);
                cb.invokevirtual(IO, name.equals("INPUT") ? "input" : "getarg", MethodTypeDesc.of(CD_String,
                        CD_long));
                int s = c.local(TypeKind.REFERENCE);
                cb.astore(s);
                int n = ((Type.Char) ((Symbol.Item) sub.outputs.get(0).symbol).type).size();
                storeOut(c, sub, outs, 0, () -> {
                    cb.aload(s);
                    cb.loadConstant(n);
                    cb.invokestatic(TABLES, "record", MethodTypeDesc.of(BYTES, CD_String, CD_int));
                });
                storeOut(c, sub, outs, 1, () -> {
                    cb.aload(s);
                    cb.loadConstant(n);
                    cb.loadConstant(name.equals("INPUT") ? 0L : -1L);
                    cb.invokestatic(TABLES, "length", MethodTypeDesc.of(CD_long, CD_String, CD_int, CD_long));
                });
            }
            case "RECTRM" -> {
                io(cb);
                argLong(c, sub, ins, 0);
                cb.invokevirtual(IO, "rectrm", MethodTypeDesc.of(CD_boolean, CD_long));
                cb.i2l();
            }
            case "OUTPUT" -> {
                io(cb);
                argLong(c, sub, ins, 0);
                argText(c, sub, ins, 1, true);
                argLong(c, sub, ins, 2);
                cb.invokevirtual(IO, "output", MethodTypeDesc.of(CD_void, CD_long, CD_String, CD_long));
            }
            case "PUTA" -> {
                io(cb);
                argLong(c, sub, ins, 0);
                argText(c, sub, ins, 1, false);
                argLong(c, sub, ins, 2);
                cb.invokevirtual(IO, "puta", MethodTypeDesc.of(CD_void, CD_long, CD_String, CD_long));
            }
            case "PUTI" -> {
                io(cb);
                argLong(c, sub, ins, 0);
                argLong(c, sub, ins, 1);
                argLong(c, sub, ins, 2);
                cb.invokevirtual(IO, "puti", MethodTypeDesc.of(CD_void, CD_long, CD_long, CD_long));
            }
            case "PUTF", "PUTE" -> {
                io(cb);
                argLong(c, sub, ins, 0);
                argDecimal(c, sub, ins, 1);
                argLong(c, sub, ins, 2);
                argLong(c, sub, ins, 3);
                cb.invokevirtual(IO, name.toLowerCase(java.util.Locale.ROOT), MethodTypeDesc.of(CD_void, CD_long,
                        BIGDEC, CD_long, CD_long));
            }
            case "PUTB" -> {
                io(cb);
                argLong(c, sub, ins, 0);
                argLong(c, sub, ins, 1);
                argLong(c, sub, ins, 2);
                argLong(c, sub, ins, 3);
                cb.invokevirtual(IO, "putb", MethodTypeDesc.of(CD_void, CD_long, CD_long, CD_long, CD_long));
            }
            case "GETI" -> {
                io(cb);
                argLong(c, sub, ins, 0);
                cb.invokevirtual(IO, "geti", MethodTypeDesc.of(CD_long, CD_long));
                int s = c.local(TypeKind.LONG);
                cb.lstore(s);
                storeOut(c, sub, outs, 0, () -> cb.lload(s));
            }
            case "GETF", "GETD" -> {
                io(cb);
                argLong(c, sub, ins, 0);
                cb.invokevirtual(IO, name.toLowerCase(java.util.Locale.ROOT), MethodTypeDesc.of(BIGDEC, CD_long));
                Type ft = ((Symbol.Item) sub.outputs.get(0).symbol).type;
                K fk = kind(ft);
                fromDecimal(cb, fk);
                int s = c.local(fk.tk());
                cb.storeLocal(fk.tk(), s);
                storeOut(c, sub, outs, 0, () -> cb.loadLocal(fk.tk(), s));
            }
            case "ARGCNT" -> {
                io(cb);
                cb.invokevirtual(IO, "argcnt", MethodTypeDesc.of(CD_int));
                toKind(cb, K.I, kind(sub.result));
            }
            case "RANDOM", "ELAPSE" -> {
                io(cb);
                cb.invokevirtual(IO, name.toLowerCase(java.util.Locale.ROOT), MethodTypeDesc.of(BIGDEC));
                fromDecimal(cb, kind(sub.result));
            }
            case "RANINT" -> {
                io(cb);
                argLong(c, sub, ins, 0);
                argLong(c, sub, ins, 1);
                loadSite(cb, site(null, "", "", c.where));
                cb.invokestatic(RT, "ranint", MethodTypeDesc.of(CD_long, IO, CD_long, CD_long, SITE));
                toKind(cb, K.J, kind(sub.result));
            }
            case "RANSET" -> {
                io(cb);
                argLong(c, sub, ins, 0);
                cb.invokestatic(RT, "integer", MethodTypeDesc.of(BIGINT, CD_long));
                cb.invokevirtual(IO, "ranset", MethodTypeDesc.of(CD_void, BIGINT));
            }
            case "GETDAT", "GETTIM" -> {
                io(cb);
                cb.invokevirtual(IO, name.toLowerCase(java.util.Locale.ROOT), MethodTypeDesc.of(CD_String));
                cb.invokestatic(CHARS, "of", MethodTypeDesc.of(BYTES, CD_String));
                int s = c.local(TypeKind.REFERENCE);
                cb.astore(s);
                Type ft = ((Symbol.Item) sub.outputs.get(0).symbol).type;
                storeOut(c, sub, outs, 0, () -> {
                    cb.aload(s);
                    cb.loadConstant(((Type.Char) ft).size());
                    cb.invokestatic(CHARS, "convert", MethodTypeDesc.of(BYTES, BYTES, CD_int));
                });
            }
            case "BUSOPEN" -> {
                // the constants of BUSSTAT are declared in the order of their ordinals in Bus
                cb.getstatic(PROG, repsField(((Type.Status) sub.result).list()), CD_long.arrayType());
                io(cb);
                argText(c, sub, ins, 0, false);
                argText(c, sub, ins, 1, false);
                argLong(c, sub, ins, 2);
                argLong(c, sub, ins, 3);
                mem(cb);
                cb.loadConstant(m.locsInWord);
                loadSite(cb, site(null, "", "", c.where));
                cb.invokestatic(RT, "busOpen", MethodTypeDesc.of(CD_int, IO, CD_String, CD_String, CD_long, CD_long,
                        MEMORY, CD_int, SITE));
                cb.laload();
            }
            case "BUSFRAME" -> {
                io(cb);
                loadSite(cb, site(null, "", "", c.where));
                cb.invokestatic(RT, "busFrame", MethodTypeDesc.of(CD_long, IO, SITE));
                int s = c.local(TypeKind.LONG);
                cb.lstore(s);
                storeOut(c, sub, outs, 0, () -> cb.lload(s));
            }
            case "BUSSHUT" -> {
                io(cb);
                loadSite(cb, site(null, "", "", c.where));
                cb.invokestatic(RT, "busShut", MethodTypeDesc.of(CD_void, IO, SITE));
            }
            default -> throw new Unsupported("the program contains no definition of the " + sub.kind() + " " + name);
        }
    }

    private void fromDecimal(CodeBuilder cb, K k) {
        if (k == K.F) {
            cb.invokevirtual(BIGDEC, "floatValue", MethodTypeDesc.of(CD_float));
        } else if (k == K.D) {
            cb.invokevirtual(BIGDEC, "doubleValue", MethodTypeDesc.of(CD_double));
        } else {
            throw new Unsupported("library result of kind " + k);
        }
    }
}
