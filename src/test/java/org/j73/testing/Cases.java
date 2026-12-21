package org.j73.testing;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.j73.corpus.Tsv;
import org.j73.spi.SourceSet;

/** Reading the case tables and case folders of the corpus. */
public final class Cases {

    private Cases() {}

    /** The rows of a table that should run: reviewed ones, and drafts with {@code -Dj73.drafts=true}. */
    public static List<Map<String, String>> runnable(Tsv table) {
        return table.rows().stream().filter(r -> {
            String s = r.get("status");
            return s.equals("reviewed") || (TestData.drafts() && s.equals("draft"));
        }).toList();
    }

    /** A value without the trailing '?' that marks a guess. */
    public static String plain(String value) {
        return value.endsWith("?") ? value.substring(0, value.length() - 1) : value;
    }

    /** A golden case: a folder with {@code src.jov}, {@code stdout.txt} and {@code case.json}. */
    public record Golden(String id, Path dir, Map<String, Object> meta) {

        public String text(String file) throws IOException {
            Path f = dir.resolve(file);
            return Files.exists(f) ? Files.readString(f, StandardCharsets.UTF_8) : "";
        }

        public String status() {
            return String.valueOf(meta.getOrDefault("status", "draft"));
        }

        public String profile() {
            return String.valueOf(meta.getOrDefault("profile", "j73-32"));
        }

        public int exitStatus() {
            Object v = meta.getOrDefault("exit_status", 0L);
            return v instanceof Long l ? l.intValue() : 0;
        }

        /** The command line arguments: the lines of {@code args.txt}, if present. */
        public List<String> args() throws IOException {
            Path f = dir.resolve("args.txt");
            return Files.exists(f) ? Files.readAllLines(f, StandardCharsets.UTF_8) : List.of();
        }

        /** The shared data files below {@code testdata/data/} that the program reads ({@code "data"}). */
        public List<String> data() {
            Object v = meta.get("data");
            List<String> r = new ArrayList<>();
            if (v instanceof List<?> l) {
                l.forEach(x -> r.add(String.valueOf(x)));
            }
            return r;
        }

        /**
         * The shared copy files below {@code testdata/golden/lib/} that the program names in
         * copy-directives ({@code "lib"}).
         */
        public List<String> lib() {
            return names("lib");
        }

        /**
         * The engines that run the case (key {@code engines}); empty means every engine. A case
         * that the interpreter runs too slowly for the test suite names only the compiler engines.
         */
        public List<String> engines() {
            return names("engines");
        }

        /** Whether the engine runs the case. */
        public boolean runsOn(String engine) {
            List<String> engines = engines();
            return engines.isEmpty() || engines.contains(engine);
        }

        /** Further source units of the case, files of its own folder (key {@code units}). */
        public List<String> units() {
            return names("units");
        }

        private List<String> names(String key) {
            Object v = meta.get(key);
            List<String> r = new ArrayList<>();
            if (v instanceof List<?> l) {
                l.forEach(x -> r.add(String.valueOf(x)));
            }
            return r;
        }

        /** The source units of the program: {@code src.jov}, then the shared copy files. */
        public SourceSet sources() throws IOException {
            List<SourceSet.Unit> units = new ArrayList<>();
            units.add(new SourceSet.Unit("src.jov", text("src.jov")));
            for (String name : lib()) {
                units.add(new SourceSet.Unit(name, Files.readString(libDir().resolve(name), StandardCharsets.UTF_8)));
            }
            for (String name : units()) {
                units.add(new SourceSet.Unit(name, Files.readString(dir.resolve(name), StandardCharsets.UTF_8)));
            }
            return new SourceSet(units);
        }

        /** Whether the program needs a working directory of its own (files/ or shared data). */
        public boolean needsWorkDir() {
            return Files.isDirectory(dir.resolve("files")) || !data().isEmpty();
        }
    }

    /** The folder of the shared copy files of the golden programs. */
    public static Path libDir() {
        return TestData.root().resolve("golden").resolve("lib");
    }

    /** The golden cases below {@code golden/}: folders {@code <Task>/<prog>/}. */
    public static List<Golden> golden() throws IOException {
        return programs("golden", 2);
    }

    /**
     * The hand-written construct cases below {@code constructs/}: folders {@code <Name>/}, laid out
     * like golden cases; their expected output follows from the clauses named in {@code clauses}.
     */
    public static List<Golden> constructs() throws IOException {
        return programs("constructs", 1);
    }

    private static List<Golden> programs(String rootName, int depth) throws IOException {
        Path root = TestData.root().resolve(rootName);
        List<Golden> result = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            return result;
        }
        try (Stream<Path> files = Files.walk(root, depth)) {
            for (Path dir : files.filter(p -> Files.isRegularFile(p.resolve("case.json"))).sorted().toList()) {
                String id = root.relativize(dir).toString().replace('\\', '/');
                Map<String, Object> meta = Json.object(Files.readString(dir.resolve("case.json"),
                        StandardCharsets.UTF_8));
                result.add(new Golden(id, dir, meta));
            }
        }
        return result;
    }
}
