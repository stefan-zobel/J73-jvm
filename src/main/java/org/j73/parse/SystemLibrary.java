package org.j73.parse;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * The compools the implementation supplies (docs/runtime-io.md, docs/runtime-bus.md). A
 * compool-directive or copy-directive whose file name names none of the units of the source set
 * finds them here; the name is compared without regard to case, and a trailing {@code .jov} is
 * ignored.
 */
public final class SystemLibrary {

    /** The names of the supplied compools. */
    public static final List<String> NAMES = List.of("J73IO", "J73BUS");

    private SystemLibrary() {
    }

    /** The source text of the supplied compool with this file name, or null if there is none. */
    public static String text(String fileName) {
        String name = fileName.strip().toUpperCase(Locale.ROOT);
        if (name.endsWith(".JOV")) {
            name = name.substring(0, name.length() - 4);
        }
        if (!NAMES.contains(name)) {
            return null;
        }
        try (InputStream in = SystemLibrary.class.getResourceAsStream("/org/j73/lib/" + name + ".jov")) {
            if (in == null) {
                return null;
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
