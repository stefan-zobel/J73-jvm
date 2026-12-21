package org.j73.rt;

/**
 * A subroutine passed as an actual parameter (3.3): the number by which compiled code selects its
 * method, and the frame of the invocation it was passed from when it is a nested subroutine (the
 * environment in which it is then invoked).
 */
public final class Proc {

    public final int id;
    public final Object[] env;

    public Proc(int id, Object[] env) {
        this.id = id;
        this.env = env;
    }
}
