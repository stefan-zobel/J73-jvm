package org.j73.pre;

/**
 * Finds the text named by an implementation-dependent file name: the {@code <character-literal>}
 * of a copy-directive (1589C 9.2.1) or the {@code <compool-file-name>} of a compool-directive (9.1).
 */
@FunctionalInterface
public interface SourceResolver {

    /** No files at all. */
    SourceResolver NONE = name -> null;

    /** The text of the file, or null if there is none. */
    String resolve(String fileName);
}
