package org.j73.jvm;

import java.io.BufferedOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.function.Supplier;
import org.j73.sema.Machine;
import org.j73.spi.Profile;
import org.j73.spi.RunResult;

/**
 * Starts a program that {@code j73 compile} translated ahead of time. The generated class has a
 * method {@code main(String[])} that calls {@link #main(Class, String[])}; the implementation
 * parameters it was compiled for are the resource {@value #PROFILE_RESOURCE} next to the class.
 *
 * <pre>
 * java -cp j73-jvm.jar:program.jar j73.p.Program ARGUMENT...
 * </pre>
 *
 * <p>The program runs as {@code j73 run} runs it: standard input is read to its end when the
 * program first reads it, the arguments are those of GETARG, and the exit status is the program's.
 * Since the class is loaded by the application class loader, an AOT cache can hold it.
 */
public final class Launcher {

    /** The name of the resource, next to the program class, with the profile it was compiled for. */
    public static final String PROFILE_RESOURCE = "profile.properties";
    /** The key of the profile resource that holds the name of the profile. */
    public static final String NAME_KEY = "profile.name";
    private static final int BUFFER = 1 << 16;

    private Launcher() {}

    /** Runs the program and ends the process with its exit status. */
    public static void main(Class<?> program, String[] args) {
        PrintStream out = console(FileDescriptor.out, "stdout.encoding", false);
        PrintStream err = console(FileDescriptor.err, "stderr.encoding", true);
        int status = run(program, List.of(args), System.in, out, err);
        out.flush();
        err.flush();
        System.exit(status);
    }

    /** Runs the program with the given streams and returns its exit status. */
    public static int run(Class<?> program, List<String> args, InputStream in, PrintStream out, PrintStream err) {
        Profile profile = profile(program);
        Supplier<String> stdin = () -> {
            try {
                return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
            } catch (IOException e) {
                return "";
            }
        };
        RunResult r = JvmEngine.execute(() -> program, new Machine(profile), stdin, args, null, null, out, err);
        return exitStatus(r, out, err);
    }

    /**
     * Writes what a run reports beyond the program's own output, and gives the exit status of the
     * command line: the program's, 1 for a rejected program, 124 for a time limit exceeded and 3
     * for an internal error.
     */
    public static int exitStatus(RunResult r, PrintStream out, PrintStream err) {
        out.print(r.stdout());
        out.flush();
        err.print(r.stderr());
        return switch (r.outcome()) {
            case COMPLETED -> r.exitStatus();
            case REJECTED -> 1;
            case TIMEOUT -> {
                err.println("time limit exceeded");
                yield 124;
            }
            case INTERNAL_ERROR -> 3;
        };
    }

    /**
     * A buffered stream on a standard file descriptor, in the encoding the JVM chose for it. Without
     * automatic flushing (standard output) it is flushed when the program writes standard error and
     * when it ends, not at every line; with it (standard error) at every line.
     */
    public static PrintStream console(FileDescriptor fd, String encodingProperty, boolean autoFlush) {
        String name = System.getProperty(encodingProperty);
        Charset cs;
        try {
            cs = name == null ? Charset.defaultCharset() : Charset.forName(name);
        } catch (RuntimeException e) {
            cs = Charset.defaultCharset();
        }
        return new PrintStream(new BufferedOutputStream(new FileOutputStream(fd), BUFFER), autoFlush, cs);
    }

    /** The text of the profile resource for a profile. */
    public static String profileText(Profile profile) {
        StringBuilder sb = new StringBuilder("# The implementation parameters the program was compiled for.\n");
        sb.append(NAME_KEY).append('=').append(profile.name()).append('\n');
        for (Map.Entry<String, String> e : profile.values().entrySet()) {
            sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }
        return sb.toString();
    }

    /** The profile a compiled program was compiled for, from its resource. */
    static Profile profile(Class<?> program) {
        try (InputStream s = program.getResourceAsStream(PROFILE_RESOURCE)) {
            if (s == null) {
                throw new IllegalStateException("the compiled program has no resource " + PROFILE_RESOURCE);
            }
            Properties p = new Properties();
            try (Reader r = new java.io.InputStreamReader(s, StandardCharsets.UTF_8)) {
                p.load(r);
            }
            Map<String, String> values = new TreeMap<>();
            for (String key : p.stringPropertyNames()) {
                if (!key.equals(NAME_KEY)) {
                    values.put(key, p.getProperty(key));
                }
            }
            return new Profile(p.getProperty(NAME_KEY, "compiled"), values);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
