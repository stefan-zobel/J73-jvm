package org.j73.rt;

/** The transfers of control of a compiled program that leave invocations: STOP, ABORT and a jump to a formal label. */
public abstract class Signal extends RuntimeException {

    private static final long serialVersionUID = 1L;

    Signal() {
        super(null, null, false, false);
    }

    /** A STOP statement (4.9): the exit status of the program. */
    public static final class Stop extends Signal {
        private static final long serialVersionUID = 1L;
        public final int status;

        public Stop(int status) {
            this.status = status;
        }
    }

    /** An ABORT statement (4.10). */
    public static final class Abort extends Signal {
        private static final long serialVersionUID = 1L;
        public static final Abort INSTANCE = new Abort();
    }

    /** The time limit of the run is exceeded, or the run was interrupted. */
    public static final class Timeout extends Signal {
        private static final long serialVersionUID = 1L;
    }

    /**
     * A jump to an actual statement name passed as a parameter (4.7): the label's number in the
     * invocation that {@code frame} identifies.
     */
    public static final class Goto extends Signal {
        private static final long serialVersionUID = 1L;
        public final Object frame;
        public final int label;

        public Goto(Object frame, int label) {
            this.frame = frame;
            this.label = label;
        }
    }
}
