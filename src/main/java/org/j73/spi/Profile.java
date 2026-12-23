package org.j73.spi;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;

/**
 * The implementation parameters of MIL-STD-1589C 1.4 for a target machine.
 *
 * <p>A profile is read from a properties file {@code <name>.properties}; the key {@code extends}
 * names a profile whose values are inherited: one in the same directory or else a supplied one. The
 * supplied profiles ({@link #SUPPLIED}) are resources of J73-jvm, made from {@code testdata/profiles};
 * the {@code README.md} there gives the meaning of the keys.
 *
 * @param name the name of the profile
 * @param values the values, with inherited ones resolved; never contains {@code extends}
 */
public record Profile(String name, Map<String, String> values) {

    /** The names of the supplied profiles. */
    public static final List<String> SUPPLIED = List.of("j73-32", "j73-64", "mil1750a", "pm16", "tiny16");

    /** The scalar parameters every profile must define. */
    public static final List<String> SCALARS = List.of(
            "BITSINBYTE", "BITSINWORD", "LOCSINWORD", "BYTESINWORD", "BITSINPOINTER",
            "INTPRECISION", "FLOATPRECISION", "FIXEDPRECISION", "FLOATRADIX",
            "MAXFLOATPRECISION", "MAXFIXEDPRECISION", "MAXINTSIZE", "MAXBITS", "MAXBYTES",
            "MAXTABLESIZE", "MAXSTOP", "MINSTOP", "MAXSIGDIGITS");

    /** The parameters with an argument, given as ascending lists. */
    public static final List<String> LISTS = List.of(
            "IMPLINTSIZE", "IMPLFLOATPRECISION", "IMPLFIXEDPRECISION", "BYTEPOS");

    /** The representation keys. */
    public static final List<String> REPRESENTATION = List.of("INTREPRESENTATION", "FLOATFORMAT");

    public Profile {
        values = Collections.unmodifiableMap(new TreeMap<>(values));
    }

    /** Reads the supplied profile {@code name}, one of {@link #SUPPLIED}. */
    public static Profile supplied(String name) throws IOException {
        return new Profile(name, resolve(null, name, new LinkedHashSet<>()));
    }

    /** Reads the profile {@code name} from the directory, resolving {@code extends}. */
    public static Profile load(Path directory, String name) throws IOException {
        return new Profile(name, resolve(directory, name, new LinkedHashSet<>()));
    }

    /** The profile file in the directory; the supplied profile if the directory is null. */
    private static Reader open(Path directory, String name) throws IOException {
        if (directory != null) {
            return Files.newBufferedReader(directory.resolve(name + ".properties"), StandardCharsets.UTF_8);
        }
        InputStream in = SUPPLIED.contains(name)
                ? Profile.class.getResourceAsStream("/org/j73/profiles/" + name + ".properties") : null;
        if (in == null) {
            throw new IOException("no supplied profile " + name);
        }
        return new InputStreamReader(in, StandardCharsets.UTF_8);
    }

    private static Map<String, String> resolve(Path directory, String name, Set<String> seen)
            throws IOException {
        if (!seen.add(name)) {
            throw new IOException("cyclic 'extends' in profile " + name + ": " + seen);
        }
        Properties p = new Properties();
        try (Reader r = open(directory, name)) {
            p.load(r);
        }
        Map<String, String> result = new TreeMap<>();
        String parent = p.getProperty("extends");
        if (parent != null) {
            String base = parent.strip();
            boolean own = directory != null
                    && (Files.exists(directory.resolve(base + ".properties")) || !SUPPLIED.contains(base));
            result.putAll(resolve(own ? directory : null, base, seen));
        }
        for (String key : p.stringPropertyNames()) {
            if (!key.equals("extends")) {
                result.put(key, p.getProperty(key).strip());
            }
        }
        return result;
    }

    /**
     * The problems of this profile: missing or malformed keys, unknown keys, inconsistent values.
     *
     * @return the problems; empty if the profile is valid
     */
    public List<String> problems() {
        List<String> problems = new ArrayList<>();
        for (String key : SCALARS) {
            if (!values.containsKey(key)) {
                problems.add("missing " + key);
            } else if (!values.get(key).matches("-?\\d+")) {
                problems.add(key + " is not an integer: " + values.get(key));
            }
        }
        for (String key : LISTS) {
            if (!values.containsKey(key)) {
                problems.add("missing " + key);
                continue;
            }
            try {
                List<Long> list = list(key);
                for (int i = 1; i < list.size(); i++) {
                    if (list.get(i) <= list.get(i - 1)) {
                        problems.add(key + " is not ascending: " + values.get(key));
                        break;
                    }
                }
            } catch (NumberFormatException e) {
                problems.add(key + " is not a list of integers: " + values.get(key));
            }
        }
        for (String key : REPRESENTATION) {
            if (!values.containsKey(key)) {
                problems.add("missing " + key);
            }
        }
        for (String key : values.keySet()) {
            if (!SCALARS.contains(key) && !LISTS.contains(key) && !REPRESENTATION.contains(key)) {
                problems.add("unknown key " + key);
            }
        }
        if (problems.isEmpty()) {
            if (get("BYTESINWORD") != get("BITSINWORD") / get("BITSINBYTE")) {
                problems.add("BYTESINWORD must be BITSINWORD / BITSINBYTE");
            }
            if (list("BYTEPOS").size() != get("BYTESINWORD")) {
                problems.add("BYTEPOS must have BYTESINWORD entries");
            }
            if (get("MAXBYTES") > get("MAXBITS") / get("BITSINBYTE")) {
                problems.add("MAXBYTES must not exceed MAXBITS / BITSINBYTE (1589C 1.4)");
            }
            if (!"twos-complement".equals(values.get("INTREPRESENTATION"))) {
                problems.add("unsupported INTREPRESENTATION " + values.get("INTREPRESENTATION"));
            }
        }
        return problems;
    }

    /** The value of a scalar parameter. */
    public long get(String key) {
        String v = values.get(key);
        if (v == null) {
            throw new IllegalArgumentException("profile " + name + " has no " + key);
        }
        return Long.parseLong(v);
    }

    /** The value of a list parameter. */
    public List<Long> list(String key) {
        String v = values.get(key);
        if (v == null) {
            throw new IllegalArgumentException("profile " + name + " has no " + key);
        }
        return java.util.Arrays.stream(v.split(",")).map(String::strip).map(Long::parseLong).toList();
    }

    /** IMPLINTSIZE(size), IMPLFLOATPRECISION(precision): the first list entry not below the argument. */
    public long implSize(String key, long argument) {
        for (long v : list(key)) {
            if (v >= argument) {
                return v;
            }
        }
        throw new IllegalArgumentException(key + "(" + argument + ") exceeds the profile " + name);
    }

    /** MAXINT(size): the largest value representable in size+1 bits, including the sign bit. */
    public static BigInteger maxInt(int size) {
        return BigInteger.ONE.shiftLeft(size).subtract(BigInteger.ONE);
    }

    /** MININT(size) in two's complement. */
    public static BigInteger minInt(int size) {
        return BigInteger.ONE.shiftLeft(size).negate();
    }

    @Override
    public String toString() {
        return "Profile " + name + " " + values;
    }
}
