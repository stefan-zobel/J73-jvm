package org.j73.ast;

import java.util.List;

import org.j73.source.Span;

/** Statements (1589C 4). Every statement carries the labels written before it. */
public sealed interface Stmt extends Node {

    /** The labels before the statement. */
    List<Name> labels();

    /** {@code variable,... = formula ;} (4.1). */
    record Assignment(List<Name> labels, List<Formula> targets, Formula value, Span span) implements Stmt {}

    /** {@code WHILE formula ; statement} (4.2). */
    record While(List<Name> labels, Formula condition, Stmt body, Span span) implements Stmt {}

    /**
     * {@code FOR control : initial [BY f | THEN f] [WHILE f] ; statement} (4.2), the phrases in
     * either order.
     *
     * @param control the control item: a name or a single letter
     * @param by the by-formula, or null
     * @param then the formula of the then-phrase, or null
     * @param whilePhrase the formula of the while-phrase, or null
     */
    record For(List<Name> labels, Name control, Formula initial, Formula by, Formula then,
            Formula whilePhrase, Stmt body, Span span) implements Stmt {}

    /** {@code IF formula ; statement [ELSE statement]} (4.3). */
    record If(List<Name> labels, Formula condition, Stmt then, Stmt otherwise, Span span) implements Stmt {}

    /** {@code CASE formula ; BEGIN alternative... [label...] END} (4.4). */
    record Case(List<Name> labels, Formula selector, List<Alternative> alternatives, List<Name> endLabels,
            Span span) implements Stmt {}

    /**
     * A case-alternative (4.4).
     *
     * @param indexes the case indexes; empty for {@code (DEFAULT)}
     */
    record Alternative(List<CaseIndex> indexes, Stmt body, boolean fallthru, Span span) implements Node {}

    /**
     * A case-index (4.4): a formula, or a range {@code lower : upper}.
     *
     * @param upper null for a single formula
     */
    record CaseIndex(Formula lower, Formula upper, Span span) implements Node {}

    /**
     * A procedure-call-statement (4.5).
     *
     * @param inputs null without a parameter list
     * @param outputs null without a colon in the parameter list
     * @param abortLabel the statement name of the abort-phrase, or null
     */
    record Call(List<Name> labels, Name procedure, List<Formula> inputs, List<Formula> outputs,
            Name abortLabel, Span span) implements Stmt {}

    /** RETURN (4.6). */
    record Return(List<Name> labels, Span span) implements Stmt {}

    /** GOTO (4.7). */
    record Goto(List<Name> labels, Name target, Span span) implements Stmt {}

    /** EXIT (4.8). */
    record Exit(List<Name> labels, Span span) implements Stmt {}

    /** {@code STOP [formula] ;} (4.9). */
    record Stop(List<Name> labels, Formula code, Span span) implements Stmt {}

    /** ABORT (4.10). */
    record Abort(List<Name> labels, Span span) implements Stmt {}

    /**
     * A null-statement (4.0): {@code ;} or {@code BEGIN [label...] END}.
     *
     * @param endLabels the labels between BEGIN and END
     */
    record Null(List<Name> labels, List<Name> endLabels, Span span) implements Stmt {}

    /** {@code BEGIN statement... [label...] END} (4.0). */
    record Compound(List<Name> labels, List<Stmt> statements, List<Name> endLabels, Span span)
            implements Stmt {}
}
