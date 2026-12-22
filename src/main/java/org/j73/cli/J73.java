package org.j73.cli;

import java.io.FileDescriptor;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.j73.ast.AstPrinter;
import org.j73.ast.Node;
import org.j73.diag.Diagnostic;
import org.j73.diag.Diagnostics;
import org.j73.lex.Token;
import org.j73.lex.TokenKind;
import org.j73.parse.FrontEnd;
import org.j73.parse.ParseResult;
import org.j73.pre.DefineScope;
import org.j73.pre.TokenStream;
import org.j73.engine.InterpEngine;
import org.j73.jvm.JvmEngine;
import org.j73.jvm.Launcher;
import org.j73.sema.Analysis;
import org.j73.sema.bound.BoundPrinter;
import org.j73.source.SourceText;
import org.j73.spi.Profile;
import org.j73.spi.RunResult;
import org.j73.spi.SourceSet;
import org.j73.spi.StartSymbol;

/**
 * Command line tool.
 *
 * <pre>
 * j73 parse [--start MODULE|DECLARATIONS|STATEMENTS|FORMULA|DIRECTIVE] [--tokens] [--ast] FILE [FILE...]
 * j73 check --profile PROFILE [--start S] [--bound] FILE [FILE...]
 * j73 run --profile PROFILE [--backend jvm|interp] [--time SECONDS] FILE [FILE...] [-- ARGUMENT...]
 * j73 compile --profile PROFILE -d DIRECTORY|PROGRAM.jar FILE [FILE...]
 * j73 --version
 * </pre>
 *
 * <p>PROFILE is the name of a supplied profile ({@link Profile#SUPPLIED}) or a profile file: a path
 * that ends in {@code .properties} or names a directory.
 *
 * <p>{@code parse} checks the syntax; {@code check} also analyzes the semantics for the
 * implementation parameters of the profile, and {@code --bound} prints the analyzed program. The
 * first file is analyzed; the others are the files that copy-directives and compool-directives
 * can name, by their file names. Exit status: 0 without errors, 1 with errors, 2 for wrong usage.
 *
 * <p>{@code run} compiles the main program of the first file to a JVM class and runs it, or with
 * {@code --backend interp} executes it with the interpreter. A program that the bytecode compiler
 * cannot translate runs with the interpreter, after a warning. Standard input is read to its end
 * when the program first reads it; the arguments after {@code --} are the command line arguments of
 * the program (GETARG). The exit status is the program's (docs/runtime-io.md); a program that the
 * front end or the semantic analysis rejects gives 1, a run that exceeds the time limit 124.
 *
 * <p>{@code compile} translates the main program ahead of time into the class {@code j73.p.Program}
 * and writes it, with the profile it was compiled for, to a directory or a jar file. It runs with
 * {@code java -cp j73-jvm.jar:PROGRAM.jar j73.p.Program ARGUMENT...} (see {@link org.j73.jvm.Launcher}).
 */
public final class J73 {

    private J73() {}

    public static void main(String[] args) throws IOException {
        PrintStream out = Launcher.console(FileDescriptor.out, "stdout.encoding", false);
        PrintStream err = Launcher.console(FileDescriptor.err, "stderr.encoding", true);
        int status = run(args, out, err);
        out.flush();
        err.flush();
        System.exit(status);
    }

    private static final String USAGE = "usage: j73 parse [--start S] [--tokens] [--ast] FILE [FILE...]\n"
            + "       j73 check --profile PROFILE [--start S] [--bound] FILE [FILE...]\n"
            + "       j73 run --profile PROFILE [--backend jvm|interp] [--time SECONDS] FILE [FILE...]"
            + " [-- ARGUMENT...]\n"
            + "       j73 compile --profile PROFILE -d DIRECTORY|PROGRAM.jar FILE [FILE...]\n"
            + "       j73 --version\n"
            + "PROFILE is the target machine: a supplied profile (" + String.join(", ", Profile.SUPPLIED) + ")\n"
            + "or a file NAME.properties.\n"
            + "The first FILE is the module to parse, check or run. A further file is read when a\n"
            + "compool-directive or copy-directive names it (by file name, or by file name without its\n"
            + "extension: !COMPOOL ('LIMITS') reads limits.jov); a further file that no directive names and\n"
            + "that holds procedure modules is linked with the program.";

    static int run(String[] args, PrintStream out, PrintStream err) throws IOException {
        try {
            return dispatch(args, out, err);
        } catch (java.nio.file.NoSuchFileException e) {
            err.println("error: no such file: " + e.getFile());
            return 2;
        } catch (java.nio.file.AccessDeniedException e) {
            err.println("error: access denied: " + e.getFile());
            return 2;
        }
    }

    private static int dispatch(String[] args, PrintStream out, PrintStream err) throws IOException {
        if (args.length == 1 && args[0].equals("--version")) {
            out.println("J73-jvm " + version());
            return 0;
        }
        if (args.length == 0 || !List.of("parse", "check", "run", "compile").contains(args[0])) {
            err.println(USAGE);
            return 2;
        }
        if (args[0].equals("run")) {
            return runProgram(args, out, err);
        }
        if (args[0].equals("compile")) {
            return compileProgram(args, out, err);
        }
        boolean check = args[0].equals("check");
        StartSymbol start = StartSymbol.MODULE;
        boolean tokens = false;
        boolean ast = false;
        boolean bound = false;
        String profileName = null;
        List<SourceSet.Unit> units = new ArrayList<>();
        for (int i = 1; i < args.length; i++) {
            switch (args[i]) {
                case "--start" -> start = StartSymbol.valueOf(args[++i]);
                case "--tokens" -> tokens = true;
                case "--ast" -> ast = true;
                case "--bound" -> bound = true;
                case "--profile" -> profileName = args[++i];
                default -> {
                    Path p = Path.of(args[i]);
                    units.add(new SourceSet.Unit(p.getFileName().toString(),
                            Files.readString(p, StandardCharsets.UTF_8)));
                }
            }
        }
        if (units.isEmpty()) {
            err.println("no file");
            return 2;
        }
        if (check && profileName == null) {
            err.println("check needs --profile PROFILE, a supplied profile ("
                    + String.join(", ", Profile.SUPPLIED) + ") or a file NAME.properties");
            return 2;
        }
        SourceSet set = new SourceSet(units);
        FrontEnd fe = new FrontEnd(set);
        if (tokens) {
            Diagnostics d = new Diagnostics();
            SourceSet.Unit u = units.getFirst();
            TokenStream ts = new TokenStream(new SourceText(u.name(), u.text()), d, new DefineScope(), fe.resolver());
            for (Token t = ts.next(true); !t.is(TokenKind.EOF); t = ts.next(true)) {
                out.println(t.span().root().position() + " " + t.kind() + " " + t.text());
            }
        }
        ParseResult r = fe.parse(start);
        warnUnnamed(fe, err);
        if (ast) {
            for (Node n : r.nodes()) {
                out.println(AstPrinter.print(n));
            }
            r.directives().forEach(d -> out.println(AstPrinter.print(d)));
        }
        for (Diagnostic d : r.diagnostics()) {
            err.println(d);
        }
        if (!check || r.hasErrors()) {
            return r.hasErrors() ? 1 : 0;
        }
        Profile profile = profile(profileName, err);
        if (profile == null) {
            return 2;
        }
        Analysis a = InterpEngine.analyze(fe, r, profile);
        if (bound) {
            out.print(BoundPrinter.print(a));
        }
        for (Diagnostic d : a.diagnostics()) {
            err.println(d);
        }
        return a.hasErrors() ? 1 : 0;
    }

    /**
     * Warns about the files after the first that play no part: no directive names them, and they
     * hold a compool or a main program rather than procedure modules (a program given after its
     * compool, say).
     */
    private static void warnUnnamed(FrontEnd fe, PrintStream err) {
        for (SourceSet.Unit u : fe.unnamedUnits()) {
            err.println(u.name() + ": warning: this file is not used: only the first file is analyzed;"
                    + " the others are read when a compool-directive or copy-directive names them,"
                    + " or linked when they hold procedure modules");
        }
    }

    /**
     * The profile that the option {@code --profile} names; null, after a message, if there is no such
     * supplied profile or the values of the profile are not valid.
     */
    private static Profile profile(String name, PrintStream err) throws IOException {
        Path path = Path.of(name);
        Profile profile;
        if (name.endsWith(".properties") || path.getNameCount() > 1 || path.isAbsolute()) {
            String file = path.getFileName().toString();
            profile = Profile.load(path.toAbsolutePath().getParent(),
                    file.endsWith(".properties") ? file.substring(0, file.length() - ".properties".length()) : file);
        } else if (Profile.SUPPLIED.contains(name)) {
            profile = Profile.supplied(name);
        } else {
            err.println("error: no supplied profile " + name + " (there are " + String.join(", ", Profile.SUPPLIED)
                    + "); a profile of your own is named by its file, NAME.properties");
            return null;
        }
        List<String> problems = profile.problems();
        if (!problems.isEmpty()) {
            err.println("profile " + name + ": " + problems);
            return null;
        }
        return profile;
    }

    /** The version of J73-jvm, which the build writes into a resource. */
    private static String version() throws IOException {
        java.util.Properties p = new java.util.Properties();
        try (java.io.InputStream in = J73.class.getResourceAsStream("/org/j73/version.properties")) {
            p.load(in);
        }
        return p.getProperty("version");
    }

    private static int runProgram(String[] args, PrintStream out, PrintStream err) throws IOException {
        String profileName = null;
        long seconds = 0;
        String backend = "jvm";
        List<SourceSet.Unit> units = new ArrayList<>();
        List<String> programArgs = new ArrayList<>();
        for (int i = 1; i < args.length; i++) {
            switch (args[i]) {
                case "--profile" -> profileName = args[++i];
                case "--time" -> seconds = Long.parseLong(args[++i]);
                case "--backend" -> backend = args[++i];
                case "--" -> {
                    programArgs.addAll(List.of(args).subList(i + 1, args.length));
                    i = args.length;
                }
                default -> {
                    Path p = Path.of(args[i]);
                    units.add(new SourceSet.Unit(p.getFileName().toString(),
                            Files.readString(p, StandardCharsets.UTF_8)));
                }
            }
        }
        if (units.isEmpty() || profileName == null || !(backend.equals("interp") || backend.equals("jvm"))) {
            err.println(USAGE);
            return 2;
        }
        Profile profile = profile(profileName, err);
        if (profile == null) {
            return 2;
        }
        java.util.function.Supplier<String> stdin = () -> {
            try {
                return new String(System.in.readAllBytes(), StandardCharsets.ISO_8859_1);
            } catch (IOException e) {
                return "";
            }
        };
        FrontEnd fe = new FrontEnd(new SourceSet(units));
        fe.parse(StartSymbol.MODULE);
        warnUnnamed(fe, err);
        Duration limit = seconds > 0 ? Duration.ofSeconds(seconds) : null;
        RunResult r = null;
        if (backend.equals("jvm")) {
            r = new JvmEngine().run(new SourceSet(units), stdin, programArgs, profile, limit, null, out, err);
            String unsupported = unsupported(r.diagnostics());
            if (unsupported != null) {
                // nothing has run yet: the compiler declines a program before it starts
                err.println("warning: " + unsupported + "; the program runs with the interpreter");
                r = null;
            }
        }
        if (r == null) {
            long t0 = System.nanoTime();
            r = new InterpEngine().run(new SourceSet(units), stdin, programArgs, profile, limit, null);
            if (Boolean.getBoolean("j73.timing")) {
                err.printf(java.util.Locale.ROOT, "j73.timing run %.1f ms%n", (System.nanoTime() - t0) / 1e6);
            }
        }
        for (org.j73.spi.Diagnostic d : r.diagnostics()) {
            err.println(d);
        }
        return Launcher.exitStatus(r, out, err);
    }

    /** The diagnostic of a program the bytecode compiler cannot translate, or null. */
    private static String unsupported(List<org.j73.spi.Diagnostic> diagnostics) {
        for (org.j73.spi.Diagnostic d : diagnostics) {
            if (d.message().startsWith(JvmEngine.NOT_SUPPORTED)) {
                return d.message();
            }
        }
        return null;
    }

    private static int compileProgram(String[] args, PrintStream out, PrintStream err) throws IOException {
        String profileName = null;
        Path target = null;
        List<SourceSet.Unit> units = new ArrayList<>();
        for (int i = 1; i < args.length; i++) {
            switch (args[i]) {
                case "--profile" -> profileName = args[++i];
                case "-d" -> target = Path.of(args[++i]);
                default -> {
                    Path p = Path.of(args[i]);
                    units.add(new SourceSet.Unit(p.getFileName().toString(),
                            Files.readString(p, StandardCharsets.UTF_8)));
                }
            }
        }
        if (units.isEmpty() || profileName == null || target == null) {
            err.println(USAGE);
            return 2;
        }
        Profile profile = profile(profileName, err);
        if (profile == null) {
            return 2;
        }
        FrontEnd fe = new FrontEnd(new SourceSet(units));
        fe.parse(StartSymbol.MODULE);
        warnUnnamed(fe, err);
        JvmEngine.ProgramClass c = JvmEngine.compileProgram(new SourceSet(units), profile);
        for (org.j73.spi.Diagnostic d : c.diagnostics()) {
            err.println(d);
        }
        if (c.classFile() == null) {
            return 1;
        }
        byte[] profileText = Launcher.profileText(profile).getBytes(StandardCharsets.UTF_8);
        String dir = "j73/p/";
        if (target.getFileName().toString().endsWith(".jar")) {
            java.util.jar.Manifest mf = new java.util.jar.Manifest();
            mf.getMainAttributes().put(java.util.jar.Attributes.Name.MANIFEST_VERSION, "1.0");
            mf.getMainAttributes().put(java.util.jar.Attributes.Name.MAIN_CLASS, "j73.p.Program");
            if (target.toAbsolutePath().getParent() != null) {
                Files.createDirectories(target.toAbsolutePath().getParent());
            }
            try (java.util.jar.JarOutputStream jar = new java.util.jar.JarOutputStream(
                    Files.newOutputStream(target), mf)) {
                jar.putNextEntry(new java.util.jar.JarEntry(dir + "Program.class"));
                jar.write(c.classFile());
                jar.closeEntry();
                jar.putNextEntry(new java.util.jar.JarEntry(dir + Launcher.PROFILE_RESOURCE));
                jar.write(profileText);
                jar.closeEntry();
            }
        } else {
            Path p = target.resolve(dir);
            Files.createDirectories(p);
            Files.write(p.resolve("Program.class"), c.classFile());
            Files.write(p.resolve(Launcher.PROFILE_RESOURCE), profileText);
        }
        return 0;
    }
}
