package org.j73.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarFile;
import org.j73.jvm.Launcher;
import org.j73.spi.Profile;
import org.j73.testing.TestData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The command line tool: the first file is analyzed, with the compools it names and the procedure
 * modules given with it, and unused files are reported; programs run compiled, or with the
 * interpreter when the compiler declines them; programs compiled ahead of time run with the
 * launcher.
 */
class CliTest {

    private static final String COMPOOL = """
            START COMPOOL SHARED;
            REF PROC TWICE(XX) S 15;
              ITEM XX S 15;
            TERM
            """;

    /** A program whose second call of TWICE has the wrong number of parameters. */
    private static final String PROGRAM = """
            START !COMPOOL ('shared.jov');
            PROGRAM USER;
            BEGIN
              ITEM NN S 15;
              NN = TWICE(1);
              NN = TWICE(1, 2);
            END
            TERM
            """;

    private record Outcome(int status, String out, String err) {}

    private static Outcome check(Path dir, String... files) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        String[] args = new String[files.length + 3];
        args[0] = "check";
        args[1] = "--profile";
        args[2] = TestData.root().resolve("profiles/j73-32.properties").toString();
        for (int i = 0; i < files.length; i++) {
            args[i + 3] = dir.resolve(files[i]).toString();
        }
        int status = J73.run(args, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new Outcome(status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private static void write(Path dir) throws IOException {
        Files.writeString(dir.resolve("shared.jov"), COMPOOL);
        Files.writeString(dir.resolve("user.jov"), PROGRAM);
    }

    private static Outcome j73(String... args) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int status = J73.run(args, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new Outcome(status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    /** The resources of the supplied profiles are the profiles of the test data, all of them. */
    @Test
    void suppliedProfilesAreThoseOfTheTestData() throws IOException {
        List<String> names;
        try (var files = Files.list(TestData.root().resolve("profiles"))) {
            names = files.map(p -> p.getFileName().toString()).filter(f -> f.endsWith(".properties"))
                    .map(f -> f.substring(0, f.length() - ".properties".length())).sorted().toList();
        }
        assertEquals(names, Profile.SUPPLIED);
        for (String name : names) {
            assertEquals(TestData.profile(name), Profile.supplied(name));
        }
    }

    /** A bare name is a supplied profile; a file may extend a supplied profile or one beside it. */
    @Test
    void profileByNameAndByFile(@TempDir Path dir) throws IOException {
        Path program = dir.resolve("last.jov");
        Files.writeString(program, "START PROGRAM FINAL; BEGIN STOP MAXSTOP; END TERM\n");
        Files.writeString(dir.resolve("board.properties"), "extends=mil1750a\nMAXSTOP=200\n");
        Files.writeString(dir.resolve("board2.properties"), "extends=board\nMAXSTOP=100\n");
        Files.writeString(dir.resolve("orphan.properties"), "extends=nowhere\n");
        String file = program.toString();
        assertEquals(TestData.profile("mil1750a").get("MAXSTOP"),
                j73("run", "--profile", "mil1750a", file).status());
        assertEquals(200, j73("run", "--profile", dir.resolve("board.properties").toString(), file).status());
        assertEquals(100, j73("run", "--profile", dir.resolve("board2.properties").toString(), file).status());
        for (String command : List.of("check", "run")) {
            Outcome o = j73(command, "--profile", "mil1750", file);
            assertEquals(2, o.status());
            assertTrue(o.err().startsWith("error: no supplied profile mil1750 (there are j73-32, j73-64, mil1750a"), o.err());
        }
        Outcome o = j73("run", "--profile", dir.resolve("orphan.properties").toString(), file);
        assertEquals(2, o.status());
        assertTrue(o.err().contains("no such file") && o.err().contains("nowhere.properties"), o.err());
    }

    @Test
    void version() throws IOException {
        Outcome o = j73("--version");
        assertEquals(0, o.status());
        assertTrue(o.out().strip().matches("J73-jvm \\d+\\.\\d+\\.\\d+(-\\w+)?"), o.out());
    }

    @Test
    void programFirstIsAnalyzedWithItsCompool(@TempDir Path dir) throws IOException {
        write(dir);
        Outcome o = check(dir, "user.jov", "shared.jov");
        assertEquals(1, o.status(), o.err());
        assertTrue(o.err().contains("user.jov:6:"), o.err());
        assertFalse(o.err().contains("not used"), o.err());
    }

    @Test
    void fileThatNoDirectiveNamesIsReported(@TempDir Path dir) throws IOException {
        write(dir);
        Outcome o = check(dir, "shared.jov", "user.jov");
        assertTrue(o.err().contains("user.jov: warning: this file is not used"), o.err());
    }

    /** A compool in the file limits.jov, which a compool-directive names without the extension. */
    private static final String LIMITS = """
            START COMPOOL LIMITS;
            CONSTANT ITEM TOP S 15 = 3;
            TERM
            """;

    /** A procedure module in a file of its own. */
    private static final String SQUARES = """
            START !COMPOOL ('J73IO');
            DEF PROC SHOWSQ(XX);
              BEGIN
              ITEM XX S 15;
              PUTI(SYSOUT, XX * XX, 0);
              ENDREC(SYSOUT);
              END
            TERM
            """;

    /** A main program that uses the compool LIMITS and the procedure SHOWSQ of another file. */
    private static final String MAIN = """
            START !COMPOOL ('LIMITS');
            REF PROC SHOWSQ(XX);
              ITEM XX S 15;
            PROGRAM MAIN;
            BEGIN
              ITEM II S 15;
              FOR II : 1 BY 1 WHILE II <= TOP;
                SHOWSQ(II);
            END
            TERM
            """;

    private static void writeProgram(Path dir) throws IOException {
        Files.writeString(dir.resolve("limits.jov"), LIMITS);
        Files.writeString(dir.resolve("squares.jov"), SQUARES);
        Files.writeString(dir.resolve("main.jov"), MAIN);
    }

    @Test
    void compoolIsFoundWithoutExtensionAndProcedureModuleIsLinked(@TempDir Path dir) throws IOException {
        writeProgram(dir);
        Outcome c = check(dir, "main.jov", "limits.jov", "squares.jov");
        assertEquals(0, c.status(), c.err());
        assertEquals("", c.err());
        String[] files = {dir.resolve("main.jov").toString(), dir.resolve("squares.jov").toString(),
            dir.resolve("limits.jov").toString()};
        Outcome jvm = command("run", "--profile", profile(), files[0], files[1], files[2]);
        Outcome interp = command("run", "--profile", profile(), "--backend", "interp", files[0], files[1], files[2]);
        assertEquals(0, jvm.status(), jvm.err());
        assertEquals("1\n4\n9\n", jvm.out());
        assertEquals("", jvm.err());
        assertEquals(interp, jvm);
    }

    @Test
    void errorsOfALinkedModuleAreReportedInItsFile(@TempDir Path dir) throws IOException {
        writeProgram(dir);
        Files.writeString(dir.resolve("squares.jov"), SQUARES.replace("XX * XX", "XX * YY"));
        Outcome c = check(dir, "main.jov", "limits.jov", "squares.jov");
        assertEquals(1, c.status(), c.err());
        assertTrue(c.err().contains("squares.jov:5:"), c.err());
    }

    @Test
    void missingFileIsReportedWithoutAStackTrace(@TempDir Path dir) throws IOException {
        String missing = dir.resolve("nosuch.jov").toString();
        for (String command : List.of("check", "run")) {
            Outcome o = command(command, "--profile", profile(), missing);
            assertEquals(2, o.status(), o.err());
            assertEquals("error: no such file: " + missing, o.err().strip());
        }
    }

    @Test
    void procedureModulesAloneAreNoProgramToRun(@TempDir Path dir) throws IOException {
        writeProgram(dir);
        for (String backend : List.of("jvm", "interp")) {
            Outcome o = command("run", "--profile", profile(), "--backend", backend,
                    dir.resolve("squares.jov").toString());
            assertEquals(1, o.status(), o.err());
            assertEquals("error: the complete program contains no main program module (1.1)", o.err().strip());
        }
    }

    @Test
    void mainProgramAfterAProcedureModuleIsReported(@TempDir Path dir) throws IOException {
        writeProgram(dir);
        Outcome c = check(dir, "squares.jov", "main.jov", "limits.jov");
        assertTrue(c.err().contains("main.jov: warning: this file is not used"), c.err());
        // the compool is named only by the program that is left out
        assertTrue(c.err().contains("limits.jov: warning: this file is not used"), c.err());
    }

    /** A program that writes to standard output and standard error, and ends with STOP 3. */
    private static final String OUTPUT = """
            START !COMPOOL ('J73IO');
            PROGRAM SQUARES;
            BEGIN
              ITEM II S 15;
              FOR II : 1 BY 1 WHILE II <= 3;
                BEGIN
                PUTI(SYSOUT, II * II, 0);
                ENDREC(SYSOUT);
                END
              PUTA(SYSERR, 'done', 0);
              ENDREC(SYSERR);
              STOP 3;
            END
            TERM
            """;

    /** A program that passes a routine of the library as a parameter, which the compiler declines. */
    private static final String LIBRARY_PARAMETER = """
            START !COMPOOL ('J73IO');
            PROGRAM LIBPAR;
            BEGIN
              TWICE(ENDREC);
              PROC TWICE(PP);
                BEGIN
                PROC PP(UNIT);
                  ITEM UNIT IOUNIT;
                PUTA(SYSOUT, 'A', 0);
                PP(SYSOUT);
                PUTA(SYSOUT, 'B', 0);
                PP(SYSOUT);
                END
            END
            TERM
            """;

    private static Outcome command(String... args) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int status = J73.run(args, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new Outcome(status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private static String profile() {
        return TestData.root().resolve("profiles/j73-32.properties").toString();
    }

    @Test
    void runCompilesByDefaultAndKeepsTheInterpreterAsAnOption(@TempDir Path dir) throws IOException {
        Path src = dir.resolve("output.jov");
        Files.writeString(src, OUTPUT);
        Outcome jvm = command("run", "--profile", profile(), src.toString());
        Outcome interp = command("run", "--profile", profile(), "--backend", "interp", src.toString());
        assertEquals(3, jvm.status(), jvm.err());
        assertEquals("1\n4\n9\n", jvm.out());
        assertEquals("done\n", jvm.err());
        assertEquals(interp, jvm);
    }

    @Test
    void programTheCompilerDeclinesRunsWithTheInterpreter(@TempDir Path dir) throws IOException {
        Path src = dir.resolve("libpar.jov");
        Files.writeString(src, LIBRARY_PARAMETER);
        Outcome o = command("run", "--profile", profile(), src.toString());
        assertEquals(0, o.status(), o.err());
        assertEquals("A\nB\n", o.out());
        assertTrue(o.err().startsWith("warning: not supported by the bytecode compiler: "), o.err());
        assertTrue(o.err().contains("the program runs with the interpreter"), o.err());
    }

    /** Loads a program compiled ahead of time and runs it with the launcher, as its main method would. */
    private static Outcome launch(Path classPath, String... args) throws Exception {
        try (java.net.URLClassLoader loader = new java.net.URLClassLoader(
                new java.net.URL[] {classPath.toUri().toURL()}, CliTest.class.getClassLoader())) {
            Class<?> program = loader.loadClass("j73.p.Program");
            assertNotNull(program.getMethod("main", String[].class));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            int status = Launcher.run(program, List.of(args), new java.io.ByteArrayInputStream(new byte[0]),
                    new PrintStream(out, true, StandardCharsets.UTF_8),
                    new PrintStream(err, true, StandardCharsets.UTF_8));
            return new Outcome(status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
        }
    }

    @Test
    void compiledDirectoryRunsWithTheLauncher(@TempDir Path dir) throws Exception {
        Path src = dir.resolve("output.jov");
        Files.writeString(src, OUTPUT);
        Path classes = dir.resolve("classes");
        Outcome c = command("compile", "--profile", profile(), "-d", classes.toString(), src.toString());
        assertEquals(0, c.status(), c.err());
        assertTrue(Files.isRegularFile(classes.resolve("j73/p/Program.class")));
        assertTrue(Files.readString(classes.resolve("j73/p/" + Launcher.PROFILE_RESOURCE))
                .contains("profile.name=j73-32"));
        assertEquals(new Outcome(3, "1\n4\n9\n", "done\n"), launch(classes));
    }

    @Test
    void compiledJarHasAMainClassAndRunsWithTheLauncher(@TempDir Path dir) throws Exception {
        Path src = dir.resolve("output.jov");
        Files.writeString(src, OUTPUT);
        Path jar = dir.resolve("output.jar");
        Outcome c = command("compile", "--profile", profile(), "-d", jar.toString(), src.toString());
        assertEquals(0, c.status(), c.err());
        try (JarFile j = new JarFile(jar.toFile())) {
            assertEquals("j73.p.Program", j.getManifest().getMainAttributes().getValue("Main-Class"));
            assertNotNull(j.getEntry("j73/p/Program.class"));
            assertNotNull(j.getEntry("j73/p/" + Launcher.PROFILE_RESOURCE));
        }
        assertEquals(new Outcome(3, "1\n4\n9\n", "done\n"), launch(jar));
    }

    @Test
    void compileRejectsWhatTheCompilerDeclines(@TempDir Path dir) throws IOException {
        Path src = dir.resolve("libpar.jov");
        Files.writeString(src, LIBRARY_PARAMETER);
        Path classes = dir.resolve("classes");
        Outcome c = command("compile", "--profile", profile(), "-d", classes.toString(), src.toString());
        assertEquals(1, c.status());
        assertTrue(c.err().contains("not supported by the bytecode compiler: "), c.err());
        assertFalse(Files.exists(classes));
    }
}
