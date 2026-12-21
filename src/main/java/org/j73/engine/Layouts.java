package org.j73.engine;

import java.util.ArrayList;
import java.util.List;
import org.j73.lex.Names;
import org.j73.parse.FrontEnd;
import org.j73.parse.ParseResult;
import org.j73.sema.Analysis;
import org.j73.sema.Symbol;
import org.j73.sema.TableShape;
import org.j73.sema.Type;
import org.j73.sema.Types;
import org.j73.spi.LayoutResult;
import org.j73.spi.Profile;
import org.j73.spi.SourceSet;
import org.j73.spi.StartSymbol;

/** Computes the storage layout of a declared data object (the LAYOUT capability). */
final class Layouts {

    private Layouts() {}

    static LayoutResult layout(String declarations, String name, Profile profile) {
        FrontEnd front = new FrontEnd(SourceSet.of("layout.jov", declarations));
        ParseResult r = front.parse(StartSymbol.DECLARATIONS);
        List<org.j73.spi.Diagnostic> diags = new ArrayList<>();
        r.diagnostics().forEach(d -> diags.add(d.toSpi()));
        if (r.hasErrors()) {
            return new LayoutResult(-1, -1, List.of(), diags);
        }
        Analysis a = InterpEngine.analyze(front, r, profile);
        a.diagnostics().forEach(d -> diags.add(d.toSpi()));
        Symbol sym = a.scope() == null ? null : a.scope().lookup(Names.key(name));
        Types types = new Types(new org.j73.sema.Machine(profile));
        List<LayoutResult.Item> items = new ArrayList<>();
        switch (sym) {
            case Symbol.Table t -> {
                TableShape shape = t.shape;
                for (Symbol.TableItem i : shape.entryItems()) {
                    items.add(new LayoutResult.Item(i.name(), i.word, i.bit, i.bits));
                }
                int wpe = shape.wordsPerEntry > 0 ? shape.wordsPerEntry : shape.entryShape().wordsPerEntry;
                return new LayoutResult(types.tableBits(shape), wpe, items, diags);
            }
            case Symbol.Item i -> {
                long bits = types.storageBits(i.type);
                return new LayoutResult(types.bitSize(i.type), types.words(bits), items, diags);
            }
            case Symbol.Block b -> {
                return new LayoutResult(types.bitSize(new Type.Block(b.shape)), b.shape.contents().words, items, diags);
            }
            case null, default -> {
                return new LayoutResult(-1, -1, items, diags);
            }
        }
    }
}
