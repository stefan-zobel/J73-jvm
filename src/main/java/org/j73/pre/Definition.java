package org.j73.pre;

import java.util.List;

import org.j73.source.Span;

/**
 * A define-declaration (1589C 2.4).
 *
 * @param name the define-name as written
 * @param parameters the formal define parameters, upper case; empty if there is no list
 * @param hasParameterList whether the declaration has a formal define parameter list
 * @param body the text between the quotation marks of the define-string, as written
 * @param span the declaration
 */
public record Definition(String name, List<Character> parameters, boolean hasParameterList, String body,
        Span span) {

    public Definition {
        parameters = List.copyOf(parameters);
    }
}
