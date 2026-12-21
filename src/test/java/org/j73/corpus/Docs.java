package org.j73.corpus;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

/** The transcribed documents in the documents folder ({@code j73.docs}). */
public final class Docs {

    /**
     * The documents: folder, id prefix, dialect, profile of their examples. The workbook is
     * optional; the manual and the standard are required.
     */
    public enum Source {
        MANUAL("J73-Programming-Manual", "pm", "1589A", "pm16"),
        STANDARD("MIL-STD-1589C", "std", "1589C", "j73-32"),
        WORKBOOK("J73-Workbook", "wb", "1589A", "pm16");

        public final String folder;
        public final String prefix;
        public final String dialect;
        public final String profile;

        Source(String folder, String prefix, String dialect, String profile) {
            this.folder = folder;
            this.prefix = prefix;
            this.dialect = dialect;
            this.profile = profile;
        }
    }

    private Docs() {}

    /** Whether the documents folder contains the transcriptions. */
    public static boolean present(Path docs) {
        return Files.isDirectory(docs.resolve(Source.MANUAL.folder))
                && Files.isDirectory(docs.resolve(Source.STANDARD.folder));
    }

    /** The documents of a source, in file name order; none if its folder is missing. */
    public static List<MarkdownDoc> read(Path docs, Source source) throws IOException {
        List<MarkdownDoc> result = new ArrayList<>();
        if (!Files.isDirectory(docs.resolve(source.folder))) {
            return result;
        }
        try (Stream<Path> files = Files.list(docs.resolve(source.folder))) {
            for (Path f : files.filter(p -> p.toString().endsWith(".md")).sorted().toList()) {
                result.add(MarkdownDoc.read(f, source.folder + "/" + f.getFileName()));
            }
        }
        return result;
    }

    /**
     * The chapter key of a document file: its leading number ({@code 11-formulas.md} gives
     * {@code 11}, {@code 02-1-data-declarations.md} gives {@code 02}), or for other files a
     * short key ({@code appendix-a-...} gives {@code aa}, {@code index.md} gives {@code ix}).
     */
    public static String chapter(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        if (name.matches("^\\d\\d.*")) {
            return name.substring(0, 2);
        }
        if (name.startsWith("appendix-")) {
            return "a" + name.charAt("appendix-".length());
        }
        return name.substring(0, 2);
    }

    /**
     * The dialect of the examples of a document file: segments 13 to 15 of the workbook describe
     * the CHOL extensions, which are not part of any JOVIAL (J73) standard.
     */
    public static String dialect(Source source, String path) {
        if (source == Source.WORKBOOK && chapter(path).compareTo("13") >= 0) {
            return "CHOL";
        }
        return source.dialect;
    }

    /** The first 16 hex digits of the SHA-256 of a text (UTF-8). */
    public static String hash(String text) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
