package org.j73.sema.bound;

import java.util.List;
import org.j73.sema.ControlLetter;
import org.j73.sema.Symbol;
import org.j73.sema.Value;
import org.j73.source.Span;

/** A statement after semantic analysis (1589C 4). */
public sealed interface BStmt {

    /** The statement names of the labels before the statement. */
    List<Symbol.Label> labels();

    Span span();

    /** {@code targets = source;} The source is converted to the type of each target (4.1). */
    record Assign(List<Symbol.Label> labels, List<BFormula> targets, BFormula source, Span span) implements BStmt {}

    record While(List<Symbol.Label> labels, BFormula condition, BStmt body, Span span) implements BStmt {}

    /**
     * A loop with a for-clause (4.2): the control item is either a control letter or a variable.
     */
    record For(List<Symbol.Label> labels, ControlLetter letter, BFormula variable, BFormula initial, BFormula by,
            BFormula then, BFormula whilePhrase, BStmt body, Span span) implements BStmt {}

    record If(List<Symbol.Label> labels, BFormula condition, BStmt then, BStmt otherwise, Span span) implements BStmt {}

    /** A case index or range of a case-index-group, as values of the selector's type. */
    record CaseRange(Value lower, Value upper) {}

    /** A case alternative; the default option has no ranges. */
    record Alternative(List<CaseRange> ranges, boolean isDefault, BStmt body, boolean fallthru) {}

    record Case(List<Symbol.Label> labels, BFormula selector, List<Alternative> alternatives,
            List<Symbol.Label> endLabels, Span span) implements BStmt {}

    /** A procedure call (4.5). */
    record Call(List<Symbol.Label> labels, Symbol.Subroutine procedure, List<BFormula> inputs, List<BFormula> outputs,
            Symbol.Label abortLabel, Span span) implements BStmt {}

    record Return(List<Symbol.Label> labels, Span span) implements BStmt {}

    record Goto(List<Symbol.Label> labels, Symbol.Label target, Span span) implements BStmt {}

    record Exit(List<Symbol.Label> labels, Span span) implements BStmt {}

    record Stop(List<Symbol.Label> labels, BFormula code, Span span) implements BStmt {}

    record Abort(List<Symbol.Label> labels, Span span) implements BStmt {}

    record Null(List<Symbol.Label> labels, List<Symbol.Label> endLabels, Span span) implements BStmt {}

    record Compound(List<Symbol.Label> labels, List<BStmt> statements, List<Symbol.Label> endLabels, Span span)
            implements BStmt {}
}
