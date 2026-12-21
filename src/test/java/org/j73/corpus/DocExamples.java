package org.j73.corpus;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.j73.corpus.MarkdownDoc.Block;

/**
 * The cases made of the {@code jovial} blocks of the transcribed documents:
 * {@code testdata/doc/cases.tsv} and one {@code .jov} file per block.
 *
 * <p>Columns: {@code id}, {@code file} (relative to {@code testdata/doc}), {@code source}
 * (document file and line), {@code page}, {@code pdf}, {@code section}, {@code start} (a
 * {@link org.j73.spi.StartSymbol} or {@code none}), {@code expect} ({@code accept},
 * {@code reject} or {@code none}), {@code dialect}, {@code profile}, {@code flags}, {@code status}
 * ({@code draft}, {@code reviewed}, {@code disabled}, {@code orphaned}), {@code hash} (of the block
 * text) and {@code note}.
 *
 * <p>The extraction never changes the curated columns ({@code start}, {@code expect},
 * {@code profile}, {@code flags}, {@code status}, {@code note}) of an existing case and never
 * overwrites a {@code .jov} file. A case whose block is no longer in the documents becomes
 * {@code orphaned}. Values guessed by the extraction end with {@code ?} until a person reviews them.
 */
public final class DocExamples {

    public static final List<String> HEADER = List.of("id", "file", "source", "page", "pdf",
            "section", "start", "expect", "dialect", "profile", "flags", "status", "hash", "note");

    public static final Set<String> STATUSES = Set.of("draft", "reviewed", "disabled", "orphaned");

    private static final Pattern DECL = Pattern.compile(
            "^(ITEM|TABLE|TYPE|BLOCK|CONSTANT|DEFINE|PROC|DEF|REF|OVERLAY|STATIC|LABEL|INLINE)\\b");
    private static final Pattern STMT = Pattern.compile(
            "\\b(IF|FOR|WHILE|CASE|GOTO|RETURN|EXIT|STOP|ABORT|BEGIN)\\b|^[A-Z][A-Z0-9$']*(\\(.*\\))?\\s*=[^=]");
    private static final Pattern REJECT_HINT = Pattern.compile(
            "\\b(illegal|invalid|not legal|not valid|not permitted|not allowed|erroneous|in error|incorrect|is an error)\\b",
            Pattern.CASE_INSENSITIVE);

    private DocExamples() {}

    /** The result of an extraction. */
    public record Result(Tsv table, List<String> newFiles, List<String> problems) {}

    /**
     * Extracts the cases.
     *
     * @param docs the documents folder
     * @param testdata the test data folder
     * @param write whether to write {@code cases.tsv} and new {@code .jov} files
     */
    public static Result extract(Path docs, Path testdata, boolean write) throws IOException {
        Path dir = testdata.resolve("doc");
        Path tsvFile = dir.resolve("cases.tsv");
        List<Map<String, String>> old = Files.exists(tsvFile) ? Tsv.read(tsvFile).rows() : List.of();

        Map<String, List<Map<String, String>>> byKey = new HashMap<>();
        Map<String, Integer> maxNumber = new HashMap<>();
        for (Map<String, String> row : old) {
            byKey.computeIfAbsent(key(row.get("hash"), docFile(row.get("source"))), k -> new ArrayList<>())
                    .add(row);
            String id = row.get("id");
            String group = id.substring(0, id.lastIndexOf('-'));
            maxNumber.merge(group, Integer.parseInt(id.substring(id.lastIndexOf('-') + 1)), Math::max);
        }

        List<Map<String, String>> rows = new ArrayList<>();
        Set<Map<String, String>> used = new HashSet<>();
        List<String> newFiles = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        for (Docs.Source source : Docs.Source.values()) {
            for (MarkdownDoc doc : Docs.read(docs, source)) {
                for (Block b : doc.blocks("jovial")) {
                    String hash = Docs.hash(b.text());
                    Map<String, String> match = null;
                    for (Map<String, String> cand : byKey.getOrDefault(key(hash, doc.path()), List.of())) {
                        if (!used.contains(cand)) {
                            match = cand;
                            break;
                        }
                    }
                    Map<String, String> row = new LinkedHashMap<>();
                    if (match != null) {
                        used.add(match);
                        row.putAll(match);
                        if (row.get("status").equals("orphaned")) {
                            row.put("status", "draft");
                        }
                    } else {
                        String group = source.prefix + "-" + Docs.chapter(doc.path());
                        int n = maxNumber.merge(group, 1, Integer::sum);
                        String id = group + "-" + String.format("%04d", n);
                        String file = source.prefix + "/" + Docs.chapter(doc.path()) + "/" + id + ".jov";
                        row.put("id", id);
                        row.put("file", file);
                        row.put("dialect", Docs.dialect(source, doc.path()));
                        row.put("profile", source.profile);
                        guess(b, row);
                        row.put("status", "draft");
                        row.put("hash", hash);
                        row.put("note", "");
                        newFiles.add(file);
                        if (write) {
                            Path f = dir.resolve(file);
                            Files.createDirectories(f.getParent());
                            if (!Files.exists(f)) {
                                Files.writeString(f, b.text(), StandardCharsets.UTF_8);
                            }
                        }
                    }
                    row.put("source", doc.path() + ":" + b.origin().line());
                    row.put("page", b.origin().page());
                    row.put("pdf", Integer.toString(b.origin().pdf()));
                    row.put("section", b.origin().heading());
                    rows.add(row);
                }
            }
        }
        for (Map<String, String> row : old) {
            if (!used.contains(row)) {
                Map<String, String> orphan = new LinkedHashMap<>(row);
                orphan.put("status", "orphaned");
                rows.add(orphan);
                problems.add(row.get("id") + ": its block is no longer in " + docFile(row.get("source"))
                        + " (text changed or removed)");
            }
        }
        Tsv table = new Tsv(HEADER, rows);
        if (write) {
            table.write(tsvFile);
        }
        return new Result(table, newFiles, problems);
    }

    private static String key(String hash, String docFile) {
        return hash + "@" + docFile;
    }

    private static String docFile(String source) {
        int colon = source.lastIndexOf(':');
        return colon < 0 ? source : source.substring(0, colon);
    }

    /** Guesses start symbol, expectation and flags; the guesses end with '?'. */
    static void guess(Block b, Map<String, String> row) {
        String code = stripLiterals(b.text());
        List<String> flags = new ArrayList<>();
        if (code.contains("...") || code.contains(". . .")) {
            flags.add("fragmentary");
        }
        boolean form = Pattern.compile("[a-z]").matcher(code).find();
        if (form) {
            flags.add("form");
        }
        String first = code.strip();
        String start;
        if (first.startsWith("!")) {
            start = "DIRECTIVE";
        } else if (Pattern.compile("\\bSTART\\b").matcher(code).find()
                && Pattern.compile("\\bTERM\\b").matcher(code).find()) {
            start = "MODULE";
        } else if (DECL.matcher(first).find() && !STMT.matcher(afterDeclarations(code)).find()) {
            start = "DECLARATIONS";
        } else if (code.contains(";") || STMT.matcher(code).find()) {
            start = "STATEMENTS";
        } else if (first.lines().count() <= 2) {
            start = "FORMULA";
        } else {
            start = "STATEMENTS";
        }
        row.put("start", (form ? "none" : start) + "?");
        boolean reject = REJECT_HINT.matcher(b.before()).find();
        row.put("expect", form ? "none?" : (reject ? "reject?" : "accept?"));
        row.put("flags", String.join(",", flags));
    }

    private static String afterDeclarations(String code) {
        StringBuilder sb = new StringBuilder();
        for (String line : code.lines().toList()) {
            if (!DECL.matcher(line.strip()).find()) {
                sb.append(line).append('\n');
            }
        }
        return sb.toString();
    }

    /**
     * Replaces character literals ({@code '...'}, with {@code ''} for a prime) and comments
     * ({@code "..."} or {@code %...%}) by a blank, so that guesses look at code only (MIL-STD-1589C
     * 8.3.4, 8.4). A prime that follows a letter, digit, {@code $} or prime is part of a name.
     */
    static String stripLiterals(String text) {
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            char prev = i > 0 ? text.charAt(i - 1) : ' ';
            boolean nameChar = Character.isLetterOrDigit(prev) || prev == '$' || prev == '\'';
            if (c == '\'' && !nameChar) {
                int j = i + 1;
                while (j < text.length()) {
                    if (text.charAt(j) == '\'') {
                        if (j + 1 < text.length() && text.charAt(j + 1) == '\'') {
                            j += 2;
                            continue;
                        }
                        break;
                    }
                    j++;
                }
                sb.append(' ');
                i = j + 1;
            } else if (c == '"' || c == '%') {
                int j = text.indexOf(c, i + 1);
                sb.append(' ');
                i = j < 0 ? text.length() : j + 1;
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }
}
