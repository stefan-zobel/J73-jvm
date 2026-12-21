package org.j73.corpus;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.j73.corpus.MarkdownDoc.Table;

/**
 * The constructs of the J73 syntax from the cross-reference index of MIL-STD-1589C:
 * {@code testdata/coverage/constructs.tsv}. Derived data, regenerated completely.
 *
 * <p>Columns: {@code construct}, {@code terminal} ({@code yes} for terminal symbols, which are
 * upper case or punctuation), {@code definition} (the defining section, empty for terminals),
 * {@code references} (the sections that use the construct), {@code page}, {@code pdf}.
 */
public final class CrossReference {

    public static final List<String> HEADER =
            List.of("construct", "terminal", "definition", "references", "page", "pdf");

    static final String FILE = "appendix-cross-reference-index.md";

    private CrossReference() {}

    public static Tsv extract(Path docs) throws IOException {
        MarkdownDoc doc = MarkdownDoc.read(docs.resolve(Docs.Source.STANDARD.folder).resolve(FILE),
                Docs.Source.STANDARD.folder + "/" + FILE);
        List<Map<String, String>> rows = new ArrayList<>();
        for (Table t : doc.tables()) {
            if (t.header().isEmpty() || !t.header().getFirst().equalsIgnoreCase("Construct")) {
                continue;
            }
            for (List<String> cells : t.rows()) {
                String construct = cells.get(0).replace("`", "").strip();
                if (construct.isEmpty() || construct.equalsIgnoreCase("Construct")) {
                    continue;
                }
                Map<String, String> row = new LinkedHashMap<>();
                row.put("construct", construct);
                row.put("terminal", construct.chars().noneMatch(Character::isLowerCase) ? "yes" : "no");
                row.put("definition", cells.size() > 1 ? cells.get(1).strip() : "");
                row.put("references", cells.size() > 2 ? cells.get(2).strip() : "");
                row.put("page", t.origin().page());
                row.put("pdf", Integer.toString(t.origin().pdf()));
                rows.add(row);
            }
        }
        return new Tsv(HEADER, rows);
    }
}
