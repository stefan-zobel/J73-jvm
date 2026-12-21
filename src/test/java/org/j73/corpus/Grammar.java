package org.j73.corpus;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.j73.corpus.MarkdownDoc.Block;

/**
 * The syntax equations of MIL-STD-1589C, read from the {@code bnf} blocks of the transcription.
 *
 * <p>The equations are taken as printed: misprints are not corrected here but listed in
 * {@code docs/grammar-notes.md}. A non-terminal that the transcription splits across two lines
 * ({@code <integer-machine-} / {@code parameter>}) is joined; a block that starts with an
 * alternative ({@code | ...}) continues the last production of the previous block (the equation
 * was split by a page break). The cross-reference numbers at the right margin, such as
 * {@code (5.1.1)}, are dropped.
 */
public record Grammar(Map<String, Production> productions) {

    /**
     * One production.
     *
     * @param name the non-terminal, without angle brackets
     * @param alternatives the alternatives, whitespace normalized
     * @param section the section of the standard that defines it
     * @param page the printed page where the definition starts
     * @param source file and line of the block in the transcription
     */
    public record Production(String name, List<String> alternatives, String section, String page,
            String source) {}

    /** A non-terminal reference: {@code <name>}, lower case, possibly with blanks (misprints). */
    static final Pattern REFERENCE = Pattern.compile("<([a-z][a-z0-9$' -]*)>");

    /** An opening bracket of a non-terminal that is not closed on the same alternative. */
    static final Pattern UNCLOSED = Pattern.compile("<([a-z][a-z0-9$'-]*)(?![a-z0-9$' -]*>)");

    private static final Pattern START = Pattern.compile("^\\s*<([a-z][^<>]*)>\\s*::=(.*)$");
    private static final Pattern CROSS_REFERENCE = Pattern.compile("\\(\\d+(?:\\.\\d+)*\\)\\s*$");
    private static final Pattern SPLIT_NAME = Pattern.compile("<[a-z][a-z0-9$'-]*-\\s*$");
    private static final Pattern SECTION = Pattern.compile("^(\\d+(?:\\.\\d+)*)\\b");

    /** Reads the equations of the standard below {@code docs}. */
    public static Grammar read(Path docs) throws IOException {
        Map<String, Production> result = new LinkedHashMap<>();
        Builder current = null;
        List<Builder> all = new ArrayList<>();
        for (MarkdownDoc doc : Docs.read(docs, Docs.Source.STANDARD)) {
            if (doc.path().contains("/00-")) {
                continue; // the front matter explains the notation with sample equations
            }
            for (Block b : doc.blocks("bnf")) {
                List<String> stripped = new ArrayList<>();
                for (String raw : b.text().lines().toList()) {
                    String line = CROSS_REFERENCE.matcher(raw).replaceFirst("").stripTrailing();
                    // a cross reference may stand right after the text: "<formula>(5.1.1)"
                    stripped.add(line.replaceAll("\\(\\d+(?:\\.\\d+)+\\)", " ").stripTrailing());
                }
                for (String line : joinSplitNames(stripped)) {
                    if (line.isBlank()) {
                        continue;
                    }
                    Matcher m = START.matcher(line);
                    if (m.matches()) {
                        Matcher s = SECTION.matcher(b.origin().heading());
                        current = new Builder(m.group(1).strip(), s.find() ? s.group(1) : "?",
                                b.origin().page(), b.origin().path() + ":" + b.origin().line());
                        all.add(current);
                        current.append(m.group(2));
                    } else if (current != null) {
                        current.append(line);
                    } else {
                        throw new IOException("equation text before the first production in "
                                + b.origin());
                    }
                }
            }
        }
        for (Builder bld : all) {
            Production p = bld.build();
            Production old = result.putIfAbsent(p.name(), p);
            if (old != null) {
                throw new IOException("<" + p.name() + "> is defined twice: " + old.source() + " and "
                        + p.source());
            }
        }
        return new Grammar(result);
    }

    /** Joins a line that ends inside a split non-terminal with the next line. */
    static List<String> joinSplitNames(List<String> lines) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            while (SPLIT_NAME.matcher(line).find() && i + 1 < lines.size()) {
                line = line.stripTrailing() + lines.get(++i).strip();
            }
            out.add(line);
        }
        return out;
    }

    private static final class Builder {
        final String name;
        final String section;
        final String page;
        final String source;
        final StringBuilder text = new StringBuilder();

        Builder(String name, String section, String page, String source) {
            this.name = name;
            this.section = section;
            this.page = page;
            this.source = source;
        }

        void append(String s) {
            text.append(' ').append(s.strip());
        }

        Production build() {
            List<String> alts = new ArrayList<>();
            for (String a : text.toString().split("\\|", -1)) {
                alts.add(a.strip().replaceAll("\\s+", " "));
            }
            // "NULL |" at the end of a line of the reserved-word list leaves an empty alternative
            return new Production(name, List.copyOf(alts), section, page, source);
        }
    }

    /** The names of all non-terminals referenced on right-hand sides. */
    public Set<String> referenced() {
        Set<String> refs = new TreeSet<>();
        for (Production p : productions.values()) {
            for (String a : p.alternatives()) {
                Matcher m = REFERENCE.matcher(a);
                while (m.find()) {
                    refs.add(m.group(1));
                }
            }
        }
        return refs;
    }

    /** Referenced non-terminals that no production defines. */
    public Set<String> undefined() {
        Set<String> u = new TreeSet<>(referenced());
        u.removeAll(productions.keySet());
        return u;
    }

    /** Opening brackets of non-terminals that are never closed, as {@code <name}. */
    public Set<String> unclosed() {
        Set<String> u = new TreeSet<>();
        for (Production p : productions.values()) {
            for (String a : p.alternatives()) {
                Matcher m = UNCLOSED.matcher(a);
                while (m.find()) {
                    u.add("<" + m.group(1));
                }
            }
        }
        return u;
    }

    /** Productions that no right-hand side references (start symbols and unused definitions). */
    public Set<String> unreferenced() {
        Set<String> u = new LinkedHashSet<>(productions.keySet());
        u.removeAll(referenced());
        return u;
    }

    /** The equations as text, one production per paragraph, in the order of the standard. */
    public String render() {
        StringBuilder sb = new StringBuilder();
        sb.append("# MIL-STD-1589C syntax equations, extracted from the transcription in\n");
        sb.append("# ../MIL-STD-1589C. Generated by org.j73.corpus.Extract; do not edit.\n");
        sb.append("# Misprints are kept as printed; see grammar-notes.md.\n");
        sb.append("# Notation (1589C Foreword): [x] optional, x... one or more, x,... one or more\n");
        sb.append("# separated by commas, x:... one or more separated by colons.\n");
        for (Production p : productions.values()) {
            sb.append('\n');
            sb.append("# ").append(p.section()).append(", page ").append(p.page()).append('\n');
            String head = "<" + p.name() + "> ::= ";
            sb.append(head).append(p.alternatives().getFirst()).append('\n');
            String pad = " ".repeat(head.length() - 2);
            for (String a : p.alternatives().subList(1, p.alternatives().size())) {
                sb.append(pad).append("| ").append(a).append('\n');
            }
        }
        return sb.toString();
    }
}
