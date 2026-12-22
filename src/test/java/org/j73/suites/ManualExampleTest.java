package org.j73.suites;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import org.j73.testing.TestData;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * Checks the examples of the user's guide ({@code manual/examples}): every recorded output
 * {@code NAME.out} must be what J73-jvm gives now, and a program must give it on both engines.
 *
 * <p>The examples and their configuration files {@code NAME.cfg} are described in
 * {@code manual/tools/run_examples.py}, which records the outputs; this test runs them the same way.
 * Each example runs in a new temporary directory that holds its files and the profiles, in a
 * process of its own: {@code j73 ARGS} starts the main class {@code org.j73.cli.J73} with the
 * classes of J73-jvm ({@code target/classes}) on the class path, and in a {@code java} command the
 * name {@code j73-jvm.jar} stands for those classes. The test classes are not on the class path, so
 * that the test devices of {@code TestDevices} do not hide a device of the guide with the same name.
 *
 * <p>An example whose commands run a program without {@code --backend} runs a second time with
 * {@code --backend interp} added to those commands, and must give the same output, unless its
 * configuration has the line {@code engines: one}: the guide shows where the engines differ.
 * An example with {@code compare: no} is only checked for its exit status.
 */
class ManualExampleTest {

    private static final long TIMEOUT_SECONDS = 120;
    private static final Set<String> KEYS =
            Set.of("command", "files", "stdin", "exit", "compare", "mask", "engines", "device");

    /** An example: a session with a configuration, or a program without one. */
    record Example(String chapter, String name, Map<String, List<String>> cfg) {

        Path dir() {
            return examples().resolve(chapter);
        }

        boolean session() {
            return cfg.containsKey("command");
        }

        List<String> get(String key) {
            return cfg.getOrDefault(key, List.of());
        }

        String first(String key, String otherwise) {
            List<String> v = get(key);
            return v.isEmpty() ? otherwise : v.getFirst();
        }
    }

    /** The output of a run as the guide shows it, and the exit status of its last command. */
    record Output(String text, int status) {}

    private static Path examples() {
        return TestData.source().resolve("manual/examples");
    }

    @TestFactory
    Stream<DynamicTest> examplesOfTheGuide() throws IOException {
        Assumptions.assumeTrue(Files.isDirectory(examples()), "manual/examples is missing");
        Assumptions.assumeTrue(Files.isDirectory(TestData.source().resolve("target/classes")),
                "target/classes is missing");
        return find().stream().map(e -> DynamicTest.dynamicTest(e.chapter() + "/" + e.name(), () -> check(e)));
    }

    private static void check(Example e) throws Exception {
        int expected = Integer.parseInt(e.first("exit", "0"));
        Output out = run(e, false);
        Assertions.assertEquals(expected, out.status(), "exit status of " + e.name());
        if (!e.first("compare", "yes").equals("no")) {
            Path recorded = e.dir().resolve(e.name() + ".out");
            String old = Files.exists(recorded) ? Files.readString(recorded, StandardCharsets.UTF_8) : "";
            Assertions.assertEquals(old.replace("\r\n", "\n"), out.text(), "recorded output of " + e.name());
        }
        if (!e.first("engines", "both").equals("one") && commands(e).stream().anyMatch(c -> interp(c) != null)) {
            Output again = run(e, true);
            Assertions.assertEquals(out.status(), again.status(), "exit status with the interpreter");
            if (!e.first("compare", "yes").equals("no")) {
                Assertions.assertEquals(out.text(), again.text(), "output with the interpreter");
            }
        }
    }

    /** The examples, as run_examples.py finds them. */
    static List<Example> find() throws IOException {
        List<Example> found = new ArrayList<>();
        Set<String> used = new TreeSet<>();
        List<Path> chapters;
        try (Stream<Path> s = Files.list(examples())) {
            chapters = s.filter(Files::isDirectory).sorted().toList();
        }
        for (Path d : chapters) {
            String chapter = d.getFileName().toString();
            List<String> names;
            try (Stream<Path> s = Files.list(d)) {
                names = s.map(p -> p.getFileName().toString()).sorted().toList();
            }
            Set<String> sessions = new TreeSet<>();
            for (String f : names) {
                if (f.endsWith(".cfg")) {
                    Map<String, List<String>> cfg = config(d.resolve(f));
                    for (String v : cfg.getOrDefault("files", List.of())) {
                        for (String n : v.split("\\s+")) {
                            used.add(chapter + "/" + n);
                        }
                    }
                    String name = f.substring(0, f.length() - 4);
                    sessions.add(name);
                    found.add(new Example(chapter, name, cfg));
                }
            }
            for (String f : names) {
                String name = f.endsWith(".jov") ? f.substring(0, f.length() - 4) : null;
                if (name != null && !sessions.contains(name) && !used.contains(chapter + "/" + f)) {
                    found.add(new Example(chapter, name, Map.of()));
                }
            }
        }
        return found;
    }

    static Map<String, List<String>> config(Path p) throws IOException {
        Map<String, List<String>> cfg = new LinkedHashMap<>();
        int n = 0;
        for (String line : Files.readAllLines(p, StandardCharsets.UTF_8)) {
            n++;
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            int colon = line.indexOf(':');
            Assertions.assertTrue(colon > 0, p + ":" + n + ": not a line 'key: value'");
            String key = line.substring(0, colon).strip();
            Assertions.assertTrue(KEYS.contains(key), p + ":" + n + ": unknown key " + key);
            cfg.computeIfAbsent(key, k -> new ArrayList<>()).add(line.substring(colon + 1).strip());
        }
        return cfg;
    }

    private static List<String> commands(Example e) {
        return e.session() ? e.get("command") : List.of("j73 run --profile mil1750a.properties " + e.name() + ".jov");
    }

    /**
     * The command with {@code --backend interp} after the word {@code run} of the tool, or null if
     * the command runs no program or names its engine.
     */
    static String interp(String command) {
        List<String> words = List.of(command.split("\\s+"));
        if (words.contains("--backend")) {
            return null;
        }
        for (int i = 1; i < words.size(); i++) {
            String before = words.get(i - 1);
            if (words.get(i).equals("run") && (before.equals("j73") || before.equals("j73-jvm.jar")
                    || before.equals("org.j73.cli.J73"))) {
                List<String> out = new ArrayList<>(words);
                out.addAll(i + 1, List.of("--backend", "interp"));
                return String.join(" ", out);
            }
        }
        return null;
    }

    private static Output run(Example e, boolean interpreter) throws Exception {
        Path tmp = Files.createTempDirectory("j73-manual-");
        try {
            try (Stream<Path> s = Files.list(TestData.root().resolve("profiles"))) {
                for (Path p : s.filter(p -> p.toString().endsWith(".properties")).toList()) {
                    Files.copy(p, tmp.resolve(p.getFileName()));
                }
            }
            List<String> files = new ArrayList<>();
            for (String v : e.get("files")) {
                files.addAll(List.of(v.split("\\s+")));
            }
            if (Files.exists(e.dir().resolve(e.name() + ".jov"))) {
                files.add(e.name() + ".jov");
            }
            for (String f : files) {
                Files.copy(e.dir().resolve(f), tmp.resolve(f));
            }
            for (String device : e.get("device")) {
                buildDevice(e.dir().resolve(device), tmp.resolve(device + ".jar"));
            }
            String stdin = e.first("stdin", null);
            StringBuilder out = new StringBuilder();
            int status = 0;
            for (String command : commands(e)) {
                String actual = interpreter && interp(command) != null ? interp(command) : command;
                ProcessBuilder pb = new ProcessBuilder(argv(actual, tmp)).directory(tmp.toFile())
                        .redirectErrorStream(true);
                pb.redirectInput(stdin == null ? ProcessBuilder.Redirect.from(empty(tmp).toFile())
                        : ProcessBuilder.Redirect.from(e.dir().resolve(stdin).toFile()));
                Process p = pb.start();
                byte[] bytes;
                try (InputStream in = p.getInputStream()) {
                    bytes = in.readAllBytes();
                }
                if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                    Assertions.fail(e.name() + ": timed out");
                }
                String text = new String(bytes, StandardCharsets.UTF_8).replace("\r\n", "\n");
                for (String m : e.get("mask")) {
                    int arrow = m.indexOf(" -> ");
                    text = text.replaceAll(m.substring(0, arrow), m.substring(arrow + 4));
                }
                status = p.exitValue();
                if (e.session()) {
                    out.append("$ ").append(command).append('\n');
                }
                out.append(text);
                if (e.session() && status != 0) {
                    if (!text.isEmpty() && !text.endsWith("\n")) {
                        out.append('\n');
                    }
                    out.append("$ echo $?\n").append(status).append('\n');
                }
            }
            return new Output(out.toString(), status);
        } finally {
            delete(tmp);
        }
    }

    private static Path empty(Path tmp) throws IOException {
        Path p = tmp.resolve(".stdin");
        if (!Files.exists(p)) {
            Files.createFile(p);
        }
        return p;
    }

    /** The process for a command of the guide: {@code j73 ARGS} or {@code java ARGS}. */
    private static List<String> argv(String command, Path tmp) {
        String launcher = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classes = TestData.source().resolve("target/classes").toString();
        String[] words = command.split("\\s+");
        List<String> argv = new ArrayList<>();
        argv.add(launcher);
        if (words[0].equals("j73")) {
            argv.addAll(List.of("-cp", classes, "org.j73.cli.J73"));
            argv.addAll(List.of(words).subList(1, words.length));
            return argv;
        }
        Assertions.assertEquals("java", words[0], "a command begins with j73 or java: " + command);
        for (int i = 1; i < words.length; i++) {
            String w = words[i];
            String before = words[i - 1];
            if (before.equals("-cp") || before.equals("-classpath")) {
                List<String> parts = new ArrayList<>();
                for (String part : w.split(":")) {
                    parts.add(part.equals("j73-jvm.jar") ? classes : tmp.resolve(part).toString());
                }
                argv.add(String.join(java.io.File.pathSeparator, parts));
            } else if (w.equals("-jar") && i + 1 < words.length && words[i + 1].equals("j73-jvm.jar")) {
                argv.addAll(List.of("-cp", classes, "org.j73.cli.J73"));
                i++;
            } else {
                argv.add(w);
            }
        }
        return argv;
    }

    /** Compiles the Java sources of a device and writes them with its other files to a jar. */
    private static void buildDevice(Path source, Path jar) throws IOException {
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        Assumptions.assumeTrue(javac != null, "no Java compiler");
        Path classes = Files.createDirectories(jar.resolveSibling(jar.getFileName() + ".classes"));
        List<Path> all;
        try (Stream<Path> s = Files.walk(source)) {
            all = s.filter(Files::isRegularFile).sorted().toList();
        }
        List<String> args = new ArrayList<>(List.of("-cp", TestData.source().resolve("target/classes").toString(),
                "-d", classes.toString()));
        all.stream().filter(p -> p.toString().endsWith(".java")).forEach(p -> args.add(p.toString()));
        java.io.ByteArrayOutputStream messages = new java.io.ByteArrayOutputStream();
        int rc = javac.run(null, messages, messages, args.toArray(String[]::new));
        Assertions.assertEquals(0, rc, "javac: " + messages.toString(StandardCharsets.UTF_8));
        try (OutputStream os = Files.newOutputStream(jar); JarOutputStream z = new JarOutputStream(os)) {
            List<Path> compiled;
            try (Stream<Path> s = Files.walk(classes)) {
                compiled = s.filter(Files::isRegularFile).sorted().toList();
            }
            for (Path p : compiled) {
                add(z, classes.relativize(p), p);
            }
            for (Path p : all) {
                if (!p.toString().endsWith(".java")) {
                    add(z, source.relativize(p), p);
                }
            }
        }
    }

    private static void add(JarOutputStream z, Path name, Path file) throws IOException {
        z.putNextEntry(new JarEntry(name.toString().replace(java.io.File.separatorChar, '/')));
        z.write(Files.readAllBytes(file));
        z.closeEntry();
    }

    private static void delete(Path dir) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }
}
