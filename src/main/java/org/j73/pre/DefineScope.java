package org.j73.pre;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

import org.j73.lex.Names;

/**
 * The define-names known at a point of the text, by scope (1589C 1.3.2, 2.4). A define-name is
 * known in the scope containing its declaration and may be redeclared in an inner scope. A name
 * declared in an inner scope for anything else hides an outer define-name of the same spelling:
 * within that scope the name is not a define-call.
 */
public final class DefineScope {

    /** What a name stands for in a scope: a definition, or (null definition) something else. */
    private record Entry(Definition definition) {}

    private final Deque<Map<String, Entry>> scopes = new ArrayDeque<>();

    public DefineScope() {
        scopes.push(new HashMap<>());
    }

    /** Opens a scope: a module, a subroutine, or a program-body. */
    public void enter() {
        scopes.push(new HashMap<>());
    }

    /** Closes the innermost scope. */
    public void exit() {
        if (scopes.size() > 1) {
            scopes.pop();
        }
    }

    /** The number of open scopes. */
    public int depth() {
        return scopes.size();
    }

    /** Declares a define-name in the innermost scope; returns the definition it replaces there. */
    public Definition define(Definition d) {
        Entry old = scopes.peek().put(Names.key(d.name()), new Entry(d));
        return old == null ? null : old.definition();
    }

    /** Declares a name that is not a define-name in the innermost scope. */
    public void declareOther(String name) {
        scopes.peek().put(Names.key(name), new Entry(null));
    }

    /** The definition a name refers to, or null if it is not a define-name here. */
    public Definition lookup(String name) {
        String key = Names.key(name);
        for (Map<String, Entry> scope : scopes) {
            Entry e = scope.get(key);
            if (e != null) {
                return e.definition();
            }
        }
        return null;
    }
}
