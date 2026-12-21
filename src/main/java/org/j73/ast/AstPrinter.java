package org.j73.ast;

import java.lang.reflect.RecordComponent;
import java.util.List;

import org.j73.lex.Token;
import org.j73.source.Span;

/** Prints a syntax tree as indented S-expressions, for debugging and tests. Spans are left out. */
public final class AstPrinter {

    private AstPrinter() {}

    public static String print(Object node) {
        StringBuilder sb = new StringBuilder();
        print(node, 0, sb);
        return sb.toString();
    }

    private static void print(Object o, int indent, StringBuilder sb) {
        switch (o) {
            case null -> sb.append("-");
            case Name n -> sb.append(n.text());
            case Token t -> sb.append(t.text());
            case String s -> sb.append('"').append(s.replace("\"", "\\\"")).append('"');
            case Character c -> sb.append(c == ' ' ? "-" : String.valueOf(c));
            case List<?> list -> {
                if (list.isEmpty()) {
                    sb.append("[]");
                    return;
                }
                sb.append('[');
                for (Object e : list) {
                    sb.append('\n').append("  ".repeat(indent + 1));
                    print(e, indent + 1, sb);
                }
                sb.append(']');
            }
            case Record r -> {
                sb.append('(').append(r.getClass().getSimpleName());
                for (RecordComponent c : r.getClass().getRecordComponents()) {
                    if (c.getType() == Span.class || c.getName().equals("after")) {
                        continue;
                    }
                    Object v;
                    try {
                        v = c.getAccessor().invoke(r);
                    } catch (ReflectiveOperationException e) {
                        throw new IllegalStateException(e);
                    }
                    if (v == null || (v instanceof List<?> l && l.isEmpty()) || Boolean.FALSE.equals(v)
                            || (v instanceof Character ch && ch == ' ')) {
                        continue;
                    }
                    sb.append(' ').append(c.getName()).append('=');
                    print(v, indent + 1, sb);
                }
                sb.append(')');
            }
            default -> sb.append(o);
        }
    }
}
