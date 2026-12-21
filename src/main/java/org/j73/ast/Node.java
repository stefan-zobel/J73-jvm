package org.j73.ast;

import org.j73.source.Span;

/** A node of the syntax tree. */
public interface Node {

    /** The text the node was parsed from (in the text where its first symbol stands). */
    Span span();
}
