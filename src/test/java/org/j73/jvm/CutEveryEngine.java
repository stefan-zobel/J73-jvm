package org.j73.jvm;

/**
 * The bytecode compiler with every statement of a program body that can be cut out as a method of
 * its own: a test of the runs of statements as methods (Cuts), which large bodies need.
 */
public final class CutEveryEngine extends JvmEngine {

    public CutEveryEngine() {
        super("jvmcut", "every");
    }
}
