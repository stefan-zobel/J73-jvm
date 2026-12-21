package org.j73.sema;

import org.j73.ast.Name;

/**
 * The type name of a typed pointer (2.1.1.7). A type name in a pointer-item-description may be
 * used before its declaration (2.0), so it is resolved when it is first needed.
 */
public final class PointerTarget {

    private final Name name;
    private final Scope scope;
    private Symbol.TypeName resolved;
    private boolean tried;

    public PointerTarget(Name name, Scope scope) {
        this.name = name;
        this.scope = scope;
    }

    /** A target that is already known. */
    public PointerTarget(Symbol.TypeName type) {
        this.name = type.declaration();
        this.scope = null;
        this.resolved = type;
        this.tried = true;
    }

    public String name() {
        return resolved != null ? resolved.name() : name.text();
    }

    public Name nameNode() {
        return name;
    }

    /** The type declaration the pointer refers to, or null if there is none. */
    public Symbol.TypeName type() {
        if (!tried) {
            tried = true;
            if (scope.lookup(name.key()) instanceof Symbol.TypeName t) {
                resolved = t;
            }
        }
        return resolved;
    }

    /** Whether the name was looked up and found to be no type name. */
    public boolean unresolved() {
        return type() == null;
    }
}
