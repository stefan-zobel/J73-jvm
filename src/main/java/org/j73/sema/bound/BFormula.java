package org.j73.sema.bound;

import java.util.List;
import org.j73.lex.TokenKind;
import org.j73.sema.ControlLetter;
import org.j73.sema.Symbol;
import org.j73.sema.Type;
import org.j73.sema.Value;
import org.j73.source.Span;

/**
 * A formula after semantic analysis: every name is resolved and every formula has its type
 * (1589C 5, 6, 7). {@link #value()} is the value if it is known at compile time (5.0), else null.
 */
public sealed interface BFormula {

    Type type();

    Span span();

    default Value value() {
        return null;
    }

    /** A literal, machine parameter value or folded compile-time value. */
    record Literal(Value value, Type type, Span span) implements BFormula {}

    /**
     * An item (6.1); {@code pointer} is the block dereference of an item declared in a block type,
     * else null. {@code value} is the value of a constant item if known at compile time.
     */
    record ItemRef(Symbol.Item item, BFormula pointer, Type type, Value value, Span span) implements BFormula {}

    /** A table (no subscript) or table entry (6.1, 6.2). */
    record TableRef(Symbol.Table table, List<BFormula> subscript, BFormula pointer, Type type, Span span)
            implements BFormula {}

    /** An item of a table (6.1, 6.2); {@code pointer} is the table or block dereference, or null. */
    record TableItemRef(Symbol.TableItem item, List<BFormula> subscript, BFormula pointer, Type type, Span span)
            implements BFormula {}

    /** A block reference (6.1). */
    record BlockRef(Symbol.Block block, BFormula pointer, Type type, Span span) implements BFormula {}

    /** The object a typed pointer designates: {@code @ptr} with an optional subscript (6.1). */
    record Deref(BFormula pointer, List<BFormula> subscript, Type type, Span span) implements BFormula {}

    /** A control letter (6.2). */
    record LetterRef(ControlLetter letter, Type type, Span span) implements BFormula {}

    /** The name of a function as the target of an assignment within its body (3.2, 6.1). */
    record FunctionResult(Symbol.Subroutine function, Type type, Span span) implements BFormula {}

    /** A call of a user-defined function (6.3). */
    record Call(Symbol.Subroutine function, List<BFormula> inputs, List<BFormula> outputs, Type type, Span span)
            implements BFormula {}

    /** An intrinsic function call (6.3.1-6.3.12), also BIT and BYTE as variables. */
    record Intrinsic(TokenKind function, List<BFormula> arguments, Type type, Value value, Span span)
            implements BFormula {}

    /** A machine parameter (1.4). */
    record MachineParameter(String name, List<BFormula> arguments, Type type, Value value, Span span)
            implements BFormula {}

    /** A sign or NOT (5.1, 5.2). */
    record Unary(TokenKind operator, BFormula operand, Type type, Value value, Span span) implements BFormula {}

    /** An infix operator (5.1, 5.2). */
    record Binary(TokenKind operator, BFormula left, BFormula right, Type type, Value value, Span span)
            implements BFormula {}

    /** An explicit conversion (7.0); {@code rounding} is R, T, Z or blank. */
    record Convert(Type target, char rounding, BFormula operand, Type type, Value value, Span span)
            implements BFormula {}

    /** A REP conversion (7.0), also as a variable (6.1). */
    record Rep(BFormula operand, Type type, Span span) implements BFormula {}

    /** An implicit conversion of a formula to the type a context requires (7.0, 8.3.1). */
    record Implicit(BFormula operand, Type type, Value value, Span span) implements BFormula {}

    /**
     * A name used as an argument: a statement name, subroutine name, type name or block name
     * (LOC, size functions, bounds functions, actual parameters).
     */
    record NameArg(Symbol symbol, Type type, Span span) implements BFormula {}

    /** A formula with an error. */
    record Invalid(Span span) implements BFormula {
        @Override
        public Type type() {
            return Type.ERROR;
        }
    }
}
