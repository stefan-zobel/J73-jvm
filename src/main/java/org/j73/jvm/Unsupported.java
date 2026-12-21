package org.j73.jvm;

/** A construct that the compiler cannot translate yet; the program is not compiled. */
final class Unsupported extends RuntimeException {

    private static final long serialVersionUID = 1L;

    Unsupported(String what) {
        super(what, null, false, false);
    }
}
