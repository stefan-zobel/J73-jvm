package org.j73.testing;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.j73.spi.Profile;

/**
 * The locations of the test data, set by Maven as system properties (see {@code pom.xml}); when
 * a test runs outside Maven, the defaults assume the project folder as working directory.
 */
public final class TestData {

    private TestData() {}

    /** The test corpus ({@code j73.testdata}, default {@code testdata}). */
    public static Path root() {
        return Path.of(System.getProperty("j73.testdata", "testdata")).toAbsolutePath().normalize();
    }

    /** The folder with the transcribed documents ({@code j73.docs}, default {@code ..}). */
    public static Path docs() {
        return Path.of(System.getProperty("j73.docs", "..")).toAbsolutePath().normalize();
    }

    /** The project folder ({@code j73.source}, default the working directory). */
    public static Path source() {
        return Path.of(System.getProperty("j73.source", ".")).toAbsolutePath().normalize();
    }

    /** The folder for reports ({@code target}). */
    public static Path reports() throws IOException {
        return Files.createDirectories(source().resolve("target"));
    }

    /** Whether pass lists may be rewritten ({@code -Dj73.update=true}). */
    public static boolean update() {
        return Boolean.getBoolean("j73.update");
    }

    /** Whether cases with status {@code draft} run too ({@code -Dj73.drafts=true}). */
    public static boolean drafts() {
        return Boolean.getBoolean("j73.drafts");
    }

    /** The names of the profiles in {@code profiles/}. */
    public static List<String> profileNames() throws IOException {
        List<String> names = new ArrayList<>();
        try (Stream<Path> files = Files.list(root().resolve("profiles"))) {
            for (Path p : files.sorted().toList()) {
                String n = p.getFileName().toString();
                if (n.endsWith(".properties")) {
                    names.add(n.substring(0, n.length() - ".properties".length()));
                }
            }
        }
        return names;
    }

    /** Loads a profile from {@code profiles/}. */
    public static Profile profile(String name) throws IOException {
        return Profile.load(root().resolve("profiles"), name);
    }
}
