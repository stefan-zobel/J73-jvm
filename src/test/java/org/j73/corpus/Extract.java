package org.j73.corpus;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Builds the parts of the test corpus that are extracted from the transcribed documents.
 *
 * <pre>
 * java -cp target/test-classes;target/classes org.j73.corpus.Extract [--check] [TESTDATA [DOCS]]
 * </pre>
 *
 * <p>Without {@code --check}, writes {@code doc/cases.tsv} with new {@code .jov} files,
 * {@code expr/expr.tsv}, {@code spec/clauses.tsv} and {@code coverage/constructs.tsv}. With
 * {@code --check}, writes nothing and exits with status 1 if a run would change anything.
 * {@code scripts/extract.ps1} and {@code scripts/extract.sh} compile and run it.
 */
public final class Extract {

    private Extract() {}

    public static void main(String[] args) throws IOException {
        List<String> rest = new ArrayList<>(List.of(args));
        boolean check = rest.remove("--check");
        Path testdata = Path.of(rest.isEmpty() ? "testdata" : rest.get(0)).toAbsolutePath().normalize();
        Path docs = Path.of(rest.size() < 2 ? ".." : rest.get(1)).toAbsolutePath().normalize();
        if (!Docs.present(docs)) {
            System.err.println("no transcribed documents in " + docs);
            System.exit(2);
        }
        List<String> changes = run(testdata, docs, !check);
        for (String c : changes) {
            System.out.println((check ? "would change: " : "") + c);
        }
        if (check && !changes.isEmpty()) {
            System.exit(1);
        }
    }

    /**
     * Runs all extractions.
     *
     * @return the changes (made, or that would be made when {@code write} is false) and problems
     */
    public static List<String> run(Path testdata, Path docs, boolean write) throws IOException {
        List<String> changes = new ArrayList<>();

        Path casesFile = testdata.resolve("doc/cases.tsv");
        String casesBefore = read(casesFile);
        DocExamples.Result doc = DocExamples.extract(docs, testdata, write);
        if (!doc.newFiles().isEmpty()) {
            changes.add("doc: " + doc.newFiles().size() + " new cases");
        }
        changes.addAll(doc.problems());
        changes.addAll(jovFileProblems(testdata, doc.table()));
        if (write && !doc.problems().isEmpty()) {
            changes.add("doc: orphaned cases are kept with status orphaned");
        }
        if (!write && doc.newFiles().isEmpty() && !casesBefore.equals(render(doc.table()))) {
            changes.add("doc/cases.tsv: positions (source, page, section) are out of date");
        }

        Path exprFile = testdata.resolve("expr/expr.tsv");
        String exprBefore = read(exprFile);
        ResultTables.Result expr = ResultTables.extract(docs, testdata, doc.table(), write);
        if (expr.added() > 0) {
            changes.add("expr: " + expr.added() + " new cases");
        }
        changes.addAll(expr.problems());
        if (!write && expr.added() == 0 && !exprBefore.equals(render(expr.table()))) {
            changes.add("expr/expr.tsv: positions (source, page, section) are out of date");
        }

        derived(testdata.resolve("spec/clauses.tsv"), SpecClauses.extract(docs), write, changes);
        derived(testdata.resolve("coverage/constructs.tsv"), CrossReference.extract(docs), write, changes);
        derivedText(grammarFile(testdata), Grammar.read(docs).render(), write, changes);
        return changes;
    }

    /** The extracted syntax equations: {@code docs/grammar-1589C.bnf} next to {@code testdata}. */
    public static Path grammarFile(Path testdata) {
        return testdata.getParent().resolve("docs/grammar-1589C.bnf");
    }

    private static void derivedText(Path file, String text, boolean write, List<String> changes)
            throws IOException {
        if (!read(file).equals(text)) {
            changes.add(file.getParent().getFileName() + "/" + file.getFileName()
                    + (write ? " written" : " differs"));
            if (write) {
                Files.writeString(file, text, StandardCharsets.UTF_8);
            }
        }
    }

    /** The problems of the {@code .jov} files of doc cases: missing, or text not the block text. */
    static List<String> jovFileProblems(Path testdata, Tsv cases) throws IOException {
        List<String> problems = new ArrayList<>();
        for (var row : cases.rows()) {
            if (row.get("status").equals("orphaned")) {
                continue;
            }
            Path f = testdata.resolve("doc").resolve(row.get("file"));
            if (!Files.exists(f)) {
                problems.add(row.get("id") + ": missing file doc/" + row.get("file"));
            } else if (!Docs.hash(Files.readString(f, StandardCharsets.UTF_8)).equals(row.get("hash"))) {
                problems.add(row.get("id") + ": doc/" + row.get("file") + " differs from the block in "
                        + row.get("source"));
            }
        }
        return problems;
    }

    private static void derived(Path file, Tsv table, boolean write, List<String> changes) throws IOException {
        String before = read(file);
        String after = render(table);
        if (!before.equals(after)) {
            changes.add(file.getParent().getFileName() + "/" + file.getFileName() + ": "
                    + table.rows().size() + " rows" + (write ? " written" : " differ"));
            if (write) {
                table.write(file);
            }
        }
    }

    private static String read(Path file) throws IOException {
        return Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
    }

    static String render(Tsv table) throws IOException {
        Path tmp = Files.createTempFile("j73", ".tsv");
        try {
            table.write(tmp);
            return Files.readString(tmp, StandardCharsets.UTF_8);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
