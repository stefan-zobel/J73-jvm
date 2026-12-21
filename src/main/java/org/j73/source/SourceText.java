package org.j73.source;

import java.util.Arrays;

/**
 * The text of a source unit, or of a text produced during scanning: the expansion of a
 * define-call or the contents of a copied file. Such a text has an {@link Origin} that leads back
 * to the place in the enclosing text where it was substituted.
 */
public final class SourceText {

    private final String name;
    private final String text;
    private final Origin origin;
    private final int[] lineStarts;

    /** A source unit as submitted. */
    public SourceText(String name, String text) {
        this(name, text, null);
    }

    /** A text substituted at {@code origin}, or a source unit if {@code origin} is null. */
    public SourceText(String name, String text, Origin origin) {
        this.name = name;
        this.text = text;
        this.origin = origin;
        int[] starts = new int[16];
        int n = 1;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                if (n == starts.length) {
                    starts = Arrays.copyOf(starts, n * 2);
                }
                starts[n++] = i + 1;
            }
        }
        this.lineStarts = Arrays.copyOf(starts, n);
    }

    public String name() {
        return name;
    }

    public String text() {
        return text;
    }

    /** Where this text was substituted, or null for a source unit. */
    public Origin origin() {
        return origin;
    }

    public int length() {
        return text.length();
    }

    /** The 1-based line and column of an offset. */
    public Position position(int offset) {
        int i = Arrays.binarySearch(lineStarts, offset);
        int line = i >= 0 ? i : -i - 2;
        return new Position(line + 1, offset - lineStarts[line] + 1);
    }

    @Override
    public String toString() {
        return name;
    }
}
