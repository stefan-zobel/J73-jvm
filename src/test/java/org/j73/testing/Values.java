package org.j73.testing;

import java.math.BigDecimal;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.j73.spi.Profile;

/** Comparing the values and types an engine computes with the values and types of the documents. */
public final class Values {

    private static final Pattern NUMBER = Pattern.compile("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)([Ee][+-]?\\d+)?");
    private static final Pattern BIT_LITERAL = Pattern.compile("([1-5])B'([0-9A-V]*)'");
    private static final Pattern PARAMETER = Pattern.compile("\\b[A-Z]{6,}\\b");

    private Values() {}

    /**
     * Whether an actual value matches the expected one.
     *
     * <p>The expected value may list alternatives separated by {@code |}. Numbers match if they
     * agree to the number of decimals the document prints (it rounds: {@code .6763} matches
     * 0.67628...). Other values match if they are equal after removing blanks; letters are
     * compared without regard to case.
     */
    public static boolean valueMatches(String expected, String actual) {
        if (actual == null) {
            return false;
        }
        for (String alt : expected.split("\\|")) {
            if (single(alt.strip(), actual.strip())) {
                return true;
            }
        }
        return false;
    }

    private static boolean single(String expected, String actual) {
        if (NUMBER.matcher(expected).matches() && NUMBER.matcher(actual).matches()) {
            BigDecimal e = new BigDecimal(expected.startsWith("+") ? expected.substring(1) : expected);
            BigDecimal a = new BigDecimal(actual.startsWith("+") ? actual.substring(1) : actual);
            int scale = Math.max(e.scale(), 0);
            BigDecimal tolerance = BigDecimal.ONE.movePointLeft(scale).divide(BigDecimal.TWO);
            return a.subtract(e).abs().compareTo(tolerance) <= 0;
        }
        String eb = bits(expected);
        String ab = bits(actual);
        if (eb != null && ab != null) {
            return eb.equals(ab);
        }
        return normalize(expected).equalsIgnoreCase(normalize(actual));
    }

    /**
     * The binary digits of a bit literal ({@code 3B'77'}) or of the boolean literals TRUE and FALSE
     * (MIL-STD-1589C 8.3.2), or null if the text is no such literal.
     */
    static String bits(String s) {
        String t = s.strip().toUpperCase(java.util.Locale.ROOT);
        if (t.equals("TRUE")) {
            return "1";
        }
        if (t.equals("FALSE")) {
            return "0";
        }
        Matcher m = BIT_LITERAL.matcher(t);
        if (!m.matches()) {
            return null;
        }
        int bead = m.group(1).charAt(0) - '0';
        StringBuilder sb = new StringBuilder();
        for (char c : m.group(2).toCharArray()) {
            int d = Character.digit(c, 32);
            String b = Integer.toBinaryString(d);
            sb.append("0".repeat(Math.max(0, bead - b.length()))).append(b);
        }
        return sb.toString();
    }

    /**
     * Whether an actual type matches the expected one; an empty expected type matches every type.
     * Names of implementation parameters in the expected type (such as {@code FLOATPRECISION}) are
     * replaced by their values in the profile.
     */
    public static boolean typeMatches(String expected, String actual, Profile profile) {
        if (expected == null || expected.isBlank()) {
            return true;
        }
        if (actual == null) {
            return false;
        }
        Matcher m = PARAMETER.matcher(expected);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String v = profile.values().get(m.group());
            m.appendReplacement(sb, v != null && v.matches("\\d+") ? v : m.group());
        }
        m.appendTail(sb);
        return normalize(sb.toString()).equalsIgnoreCase(normalize(actual));
    }

    private static String normalize(String s) {
        return s.replaceAll("\\s+", "");
    }
}
