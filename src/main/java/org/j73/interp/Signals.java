package org.j73.interp;

import org.j73.sema.Symbol;

/** The transfers of control that leave a subroutine invocation other than by a normal return. */
final class Signals {

    private Signals() {}

    /** A STOP statement, or an ABORT without an active abort phrase (4.9, 4.10). */
    static final class Stop extends RuntimeException {
        private static final long serialVersionUID = 1L;
        /** The value of the stop formula, or null if there is none. */
        final Long code;
        /** Whether the stop is the effect of an ABORT statement. */
        final boolean abort;

        Stop(Long code, boolean abort) {
            super(null, null, false, false);
            this.code = code;
            this.abort = abort;
        }
    }

    /** An ABORT statement, passed to the most recent call with an abort phrase (4.10). */
    static final class Abort extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Abort() {
            super(null, null, false, false);
        }
    }

    /** A GOTO to a formal statement-name parameter: a jump into an invoking routine (4.7). */
    static final class Goto extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final Symbol.Label label;
        final Frame frame;

        Goto(Symbol.Label label, Frame frame) {
            super(null, null, false, false);
            this.label = label;
            this.frame = frame;
        }
    }
}
