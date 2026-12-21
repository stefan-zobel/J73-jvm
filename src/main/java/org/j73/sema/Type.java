package org.j73.sema;

/**
 * The type of a data object or formula (1589C 2.1, 7.0). Types within a type class differ in their
 * attributes. The round-or-truncate attribute is not part of a type: it does not affect type
 * equivalence (7.0) and belongs to the declaration.
 *
 * <p>Besides the eight type classes there are types of formulas whose type depends on the context:
 * {@link RealLiteral} (8.3.1), {@link StatusConstant} for a status constant whose status type is
 * not yet known (7.0, Status), {@link NullPointer} for NULL (8.3.5), and {@link FixedQuotient}
 * for a quotient that must be explicitly converted (5.1.3). {@link Error} is the type of a formula
 * that has an error; it matches everything so that one error is reported once.
 */
public sealed interface Type {

    /** S or U with a size attribute (2.1.1.1). */
    record Int(boolean signed, int size) implements Type {
        @Override
        public String toString() {
            return (signed ? "S " : "U ") + size;
        }
    }

    /** F with a precision attribute (2.1.1.2). */
    record Float(int precision) implements Type {
        @Override
        public String toString() {
            return "F " + precision;
        }
    }

    /** A with scale and fraction attributes (2.1.1.3). */
    record Fixed(int scale, int fraction) implements Type {
        public int precision() {
            return scale + fraction;
        }

        @Override
        public String toString() {
            return "A " + scale + "," + fraction;
        }
    }

    /** B with a size attribute (2.1.1.4). */
    record Bit(int size) implements Type {
        @Override
        public String toString() {
            return "B " + size;
        }
    }

    /** C with a size attribute (2.1.1.5). */
    record Char(int size) implements Type {
        @Override
        public String toString() {
            return "C " + size;
        }
    }

    /**
     * A status type (2.1.1.6).
     *
     * @param size the status-size: the number of bits excluding a sign bit
     */
    record Status(StatusList list, int size) implements Type {
        @Override
        public String toString() {
            return "STATUS " + size + " " + list;
        }
    }

    /** A pointer (2.1.1.7); untyped if {@code target} is null. */
    record Pointer(PointerTarget target) implements Type {
        public boolean untyped() {
            return target == null;
        }

        @Override
        public String toString() {
            return target == null ? "P" : "P " + target.name();
        }
    }

    /** A table or a table entry whose type class is table (2.1.2). */
    record Table(TableShape shape) implements Type {
        @Override
        public String toString() {
            return "TABLE " + shape.describe();
        }
    }

    /** A block (2.1.4); blocks have no type class but take part in parameter matching (3.3). */
    record Block(BlockShape shape) implements Type {
        @Override
        public String toString() {
            return "BLOCK " + shape.name();
        }
    }

    /** An optionally signed real literal whose type the context determines (8.3.1). */
    record RealLiteral() implements Type {
        @Override
        public String toString() {
            return "real literal";
        }
    }

    /** A status constant that belongs to more than one status type, or to none known yet. */
    record StatusConstant(String constant) implements Type {
        @Override
        public String toString() {
            return "status constant V(" + constant + ")";
        }
    }

    /** The pointer literal NULL, which any pointer type can hold (8.3.5). */
    record NullPointer() implements Type {
        @Override
        public String toString() {
            return "P";
        }
    }

    /**
     * A fixed quotient AA/BB with a fixed divisor: the exact result must be explicitly converted
     * (5.1.3); it is legal only as the operand of a fixed conversion.
     */
    record FixedQuotient() implements Type {
        @Override
        public String toString() {
            return "fixed quotient";
        }
    }

    /** The type of a formula with an error. */
    record Error() implements Type {
        @Override
        public String toString() {
            return "?";
        }
    }

    Type ERROR = new Error();
    Type REAL_LITERAL = new RealLiteral();
    Type NULL = new NullPointer();
    Type FIXED_QUOTIENT = new FixedQuotient();
    Type BOOLEAN = new Bit(1);

    /** The name of the type class, for messages. */
    default String className() {
        return switch (this) {
            case Int i -> "integer";
            case Float f -> "floating";
            case Fixed f -> "fixed";
            case Bit b -> "bit";
            case Char c -> "character";
            case Status s -> "status";
            case Pointer p -> "pointer";
            case NullPointer p -> "pointer";
            case Table t -> "table";
            case Block b -> "block";
            case RealLiteral r -> "real literal";
            case StatusConstant s -> "status";
            case FixedQuotient q -> "fixed";
            case Error e -> "?";
        };
    }

    default boolean isError() {
        return this instanceof Error;
    }

    default boolean isNumeric() {
        return this instanceof Int || this instanceof Float || this instanceof Fixed || this instanceof RealLiteral;
    }
}
