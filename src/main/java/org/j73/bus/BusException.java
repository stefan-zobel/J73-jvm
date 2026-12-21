package org.j73.bus;

/** A device rejects the options or the window given to BUSOPEN (docs/runtime-bus.md). */
public final class BusException extends Exception {

    /** What the device rejects; BUSOPEN gives the status constant of the same name. */
    public enum Kind {
        /** The options. */
        OPTION,
        /** The window: too few words, or words that the device cannot use. */
        WINDOW
    }

    private final Kind kind;

    public BusException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
