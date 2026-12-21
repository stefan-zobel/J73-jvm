package org.j73.ast;

import java.util.List;

import org.j73.source.Span;

/** Modules (1589C 1.2). */
public sealed interface Module extends Node {

    /** {@code START COMPOOL name ; [compool-declaration...] TERM} (1.2.1). */
    record Compool(Name name, List<Decl> declarations, Span span) implements Module {}

    /** {@code START [declaration...] [non-nested-subroutine...] TERM} (1.2.2). */
    record Procedures(List<Decl> declarations, List<Decl.SubroutineDefinition> subroutines, Span span)
            implements Module {}

    /**
     * {@code START [declaration...] PROGRAM name ; program-body [non-nested-subroutine...] TERM}
     * (1.2.3).
     */
    record MainProgram(List<Decl> declarations, Name name, Decl.Body body,
            List<Decl.SubroutineDefinition> subroutines, Span span) implements Module {}
}
