package org.j73.sema;

import java.util.ArrayList;
import java.util.List;
import org.j73.ast.Decl;
import org.j73.ast.Name;
import org.j73.ast.Stmt;
import org.j73.lex.Names;
import org.j73.sema.bound.BFormula;
import org.j73.sema.bound.BPreset;

/** A declared name (1589C 1.3.2, 2.0). */
public abstract sealed class Symbol {

    /** The allocation permanence of a data object (2.1.5). */
    public enum Alloc {
        STATIC, AUTOMATIC
    }

    /** Whether a name is a formal parameter (3.3). */
    public enum Role {
        NONE, INPUT, OUTPUT
    }

    private final String name;
    private final Name declaration;
    Scope scope;
    /** Declared in a DEF specification (2.5.1). */
    public boolean def;
    /** Declared in a REF specification (2.5.2). */
    public boolean ref;
    /** Made available by a compool-directive (9.1). */
    public String compool;

    Symbol(String name, Name declaration) {
        this.name = name;
        this.declaration = declaration;
    }

    public String name() {
        return name;
    }

    public String key() {
        return Names.key(name);
    }

    /** The name in its declaration, or null for implicit declarations. */
    public Name declaration() {
        return declaration;
    }

    public Scope scope() {
        return scope;
    }

    public boolean external() {
        return def || ref;
    }

    /** What the name denotes, for messages. */
    public abstract String kind();

    @Override
    public String toString() {
        return kind() + " " + name;
    }

    /** A data object whose declaration is a data declaration: an item, table or block. */
    public abstract static sealed class Data extends Symbol {
        public Alloc alloc = Alloc.STATIC;
        public Role role = Role.NONE;
        public boolean constant;
        /** The block that contains the object, or null. */
        public BlockShape block;
        /** Whether the declaration contains STATIC. */
        public boolean explicitStatic;
        /** Whether the declaration contains a preset. */
        public boolean preset;
        /**
         * Whether an initialize-directive is in effect at the declaration of this STATIC object, so
         * that it is preset to all zero bits where it has no preset of its own (9.10).
         */
        public boolean zeroed;

        Data(String name, Name declaration) {
            super(name, declaration);
        }

        public boolean formal() {
            return role != Role.NONE;
        }
    }

    /** An item (2.1.1) or constant item (2.1.3). */
    public static final class Item extends Data {
        public Type type = Type.ERROR;
        public char rounding = ' ';
        /** The item type name the declaration uses, or null. */
        public TypeName typeName;
        /** The value of a constant item whose type class is not pointer, once known. */
        public Value value;
        /** The bound preset, or null. */
        public BFormula presetValue;
        public Decl.Item node;

        public Item(String name, Name declaration) {
            super(name, declaration);
        }

        @Override
        public String kind() {
            return constant ? "constant item" : "item";
        }
    }

    /** A table (2.1.2) or constant table (2.1.3). */
    public static final class Table extends Data {
        public TableShape shape;
        /** The table type name the declaration uses, or null. */
        public TypeName typeName;
        public BPreset presetValue;
        public Decl.Table node;

        public Table(String name, Name declaration) {
            super(name, declaration);
        }

        @Override
        public String kind() {
            return constant ? "constant table" : "table";
        }
    }

    /** An item of a table or table type (2.1.2.3, 2.1.2.4). */
    public static final class TableItem extends Symbol {
        public Type type = Type.ERROR;
        public char rounding = ' ';
        public TypeName typeName;
        /** The table or table type whose entry declares the item. */
        public TableShape owner;
        /** The table, if the item belongs to a table rather than a table type. */
        public Table table;
        /** The explicit packing specifier, or a blank. */
        public char packing = ' ';
        /** The location within the entry, after layout: word, starting bit, number of bits. */
        public int word = -1;
        public int bit = -1;
        public int bits;
        /** Whether the location was given with {@code POS(*, ...)}. */
        public boolean starBit;
        public BPreset presetValue;
        public Decl.TableItem node;

        public TableItem(String name, Name declaration) {
            super(name, declaration);
        }

        @Override
        public String kind() {
            return "table item";
        }
    }

    /** A block (2.1.4). */
    public static final class Block extends Data {
        public BlockShape shape;
        public TypeName typeName;
        public BPreset presetValue;
        public Decl.Block node;

        public Block(String name, Name declaration) {
            super(name, declaration);
        }

        @Override
        public String kind() {
            return "block";
        }
    }

    /** An item, table or block type name (2.2). */
    public static final class TypeName extends Symbol {
        public enum Kind {
            ITEM, TABLE, BLOCK
        }

        public final Kind typeKind;
        public Type itemType = Type.ERROR;
        public char rounding = ' ';
        public TableShape table;
        public BlockShape block;

        public TypeName(String name, Name declaration, Kind kind) {
            super(name, declaration);
            this.typeKind = kind;
        }

        @Override
        public String kind() {
            return switch (typeKind) {
                case ITEM -> "item type name";
                case TABLE -> "table type name";
                case BLOCK -> "block type name";
            };
        }
    }

    /** A statement name (4.0, 2.3). */
    public static final class Label extends Symbol {
        /** Whether a label attaches the name to a statement in its scope. */
        public boolean defined;
        /** Whether a statement-name-declaration declares it. */
        public boolean declared;
        public Role role = Role.NONE;
        /** The loop statements whose controlled statement contains the labelled statement, outermost first. */
        public List<Stmt> loops = List.of();

        public Label(String name, Name declaration) {
            super(name, declaration);
        }

        @Override
        public String kind() {
            return "statement name";
        }
    }

    /** A procedure or function (3.0). */
    public static final class Subroutine extends Symbol {
        /** A formal parameter of a subroutine heading. */
        public static final class Param {
            public final String binding;
            public final Name name;
            public final boolean input;
            /** The declaration of the parameter in the subroutine, once processed. */
            public Symbol symbol;

            public Param(String binding, Name name, boolean input) {
                this.binding = binding;
                this.name = name;
                this.input = input;
            }

            @Override
            public String toString() {
                return name.text();
            }
        }

        public boolean function;
        public Type result = Type.ERROR;
        public char resultRounding = ' ';
        public String attribute;
        public final List<Param> inputs = new ArrayList<>();
        public final List<Param> outputs = new ArrayList<>();
        public Decl.Heading heading;
        public Decl.SubroutineDefinition definition;
        public Decl.SubroutineDeclaration declarationNode;
        /** The scope of the subroutine's parameters and local names. */
        public Scope body;
        public Role role = Role.NONE;
        /** Whether an inline-declaration names it (3.4). */
        public boolean inline;
        /** Whether its signature (heading and parameter declarations) has been analyzed. */
        public boolean signatureDone;
        public boolean linkage;
        public boolean reducible;
        /** Whether it is a machine-specific function of this implementation (3.5). */
        public boolean machineSpecific;

        public Subroutine(String name, Name declaration) {
            super(name, declaration);
        }

        public boolean recursive() {
            return "REC".equals(attribute);
        }

        @Override
        public String kind() {
            return function ? "function" : "procedure";
        }
    }

    /** A define-name (2.4); it occupies its spelling in its scope. */
    public static final class Define extends Symbol {
        public Define(String name, Name declaration) {
            super(name, declaration);
        }

        @Override
        public String kind() {
            return "define-name";
        }
    }

    /** The name of a module or compool (1.3.2: compool scope). */
    public static final class ModuleName extends Symbol {
        public ModuleName(String name, Name declaration) {
            super(name, declaration);
        }

        @Override
        public String kind() {
            return "module name";
        }
    }
}
