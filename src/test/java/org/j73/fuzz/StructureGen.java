package org.j73.fuzz;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Function;
import java.util.function.Supplier;
import org.j73.spi.SourceSet;

/**
 * Random J73 programs about the constructs that {@link ProgramGen} leaves out; {@link Census}
 * showed which these are. A program draws from:
 *
 * <ul>
 *   <li>items, table entries, parameters of every binding and function results of all types:
 *       integers, floating, fixed, bits, characters, status values and pointers;
 *   <li>type names of items, tables and blocks, LIKE, status lists with and without values;
 *   <li>tables with 0 to 3 dimensions, also of status values, packed, tight and specified ones,
 *       constant tables, presets with repetitions, positions and omitted values;
 *   <li>blocks with components, presets and block types, block assignment and block parameters;
 *   <li>functions within formulas, INLINE, RENT and REC, procedures as parameters, ABORT and
 *       abort phrases, nested subroutines that use the data around them;
 *   <li>defines with and without parameters, several targets of an assignment, labels, loops
 *       without a while-phrase or over status values and pointers;
 *   <li>a compool and a procedure module with DEF and REF names.
 * </ul>
 *
 * <p>The programs keep the rules described in {@link ProgramGen}: values stay within small
 * bounds, every program terminates, no actual parameter is also reached in another way (3.3), and
 * functions within a formula change nothing but their own data, so that the order of evaluation
 * does not matter.
 */
public final class StructureGen {

    /** A type: its class letter, its size, and the text of its declaration. */
    private record T(char k, int n, String text) {
        boolean integer() {
            return k == 'S' || k == 'U';
        }
    }

    /** A dimension: the bounds of an integer or status index, or the number of entries of a * dimension. */
    private record Dim(int lo, int hi, StatusType status, String star) {
        static Dim of(int lo, int hi) {
            return new Dim(lo, hi, null, null);
        }

        String text() {
            return star != null ? "*" : status != null ? status.values.get(lo) + " : " + status.values.get(hi)
                    : lo == 0 ? Integer.toString(hi) : lo + " : " + hi;
        }
    }

    /** A variable or constant: its text, in which {@code #} stands for the index list. */
    private record Var(String text, T type, List<Dim> dims, String base, boolean set) {}

    /** A table as a whole; {@code items} holds its entry (one unnamed item) or its items. */
    private record Tab(String name, String shape, List<Dim> dims, T entry, boolean set, String description) {}

    private static final class StatusType {
        String name;
        final List<String> values = new ArrayList<>();
        /** Whether the values are 0, 1, 2 ..., as NEXT, FIRST and LAST need (6.3.2). */
        boolean plain;
    }

    private static final class Formal {
        String name;
        /** I item, T table, B block, P procedure. */
        char what = 'I';
        T type;
        Tab table;
        String binding = "";
        boolean output;
    }

    private static final class Sub {
        String name;
        T result;
        String attribute = "";
        boolean pure;
        boolean aborts;
        boolean external;
        int order;
        Sub parent;
        final List<Formal> formals = new ArrayList<>();
        final List<Sub> nested = new ArrayList<>();
    }

    /** What a statement or formula may use. */
    private static final class Ctx {
        Ctx up;
        Sub sub;
        /** Usable directly, never as an actual parameter by reference. */
        final List<Var> shared = new ArrayList<>();
        /** Data of this body alone, which it may pass. */
        final List<Var> own = new ArrayList<>();
        final List<Tab> ownTables = new ArrayList<>();
        final List<String> ownBlocks = new ArrayList<>();
        List<Letter> letters = new ArrayList<>();
        int loops;
        int depth;

        Ctx inner(boolean loop) {
            Ctx c = new Ctx();
            c.up = up;
            c.sub = sub;
            c.shared.addAll(shared);
            c.own.addAll(own);
            c.ownTables.addAll(ownTables);
            c.ownBlocks.addAll(ownBlocks);
            c.letters = new ArrayList<>(letters);
            c.loops = loops + (loop ? 1 : 0);
            c.depth = depth + 1;
            return c;
        }
    }

    private record Letter(char c, int lo, int hi) {}

    /** An integer formula with the bounds of its value. */
    private record E(String t, int lo, int hi) {}

    private static final int LIMIT = 32000;

    private final Random rnd;
    private final long seed;
    private final List<StatusType> statuses = new ArrayList<>();
    private final List<T> types = new ArrayList<>();
    private final List<Sub> subs = new ArrayList<>();
    private final List<Var> constants = new ArrayList<>();
    private final List<String> decls = new ArrayList<>();
    private final List<String> init = new ArrayList<>();
    private final List<String> dump = new ArrayList<>();
    private final List<String> pool = new ArrayList<>();
    private final List<String> module = new ArrayList<>();
    private final List<String> defines = new ArrayList<>();
    /** Statements of the main program about data that only they use. */
    private final List<Supplier<String>> special = new ArrayList<>();
    /** The subroutines of these statements. */
    private final List<String> specialSubs = new ArrayList<>();
    private T pointer;
    private T small;
    private boolean modules;
    private boolean blocks;
    private boolean blockFormals;
    private int count;
    private int budget;
    /** How many indexes, one within the other, the formula being written is in. */
    private int indexes;

    private StructureGen(long seed) {
        this.seed = seed;
        rnd = new Random(seed * 0x9E3779B97F4A7C15L + 0x2545F4914F6CDD1DL);
    }

    /** The source units of the program of a seed; the main program module comes first. */
    public static SourceSet generate(long seed) {
        return new StructureGen(seed).program();
    }

    private boolean chance(double p) {
        return rnd.nextDouble() < p;
    }

    private int between(int lo, int hi) {
        return lo + rnd.nextInt(hi - lo + 1);
    }

    private <X> X pick(List<X> xs) {
        return xs.get(rnd.nextInt(xs.size()));
    }

    private String fresh(String prefix) {
        return prefix + (++count);
    }

    private static String num(int v) {
        return v < 0 ? "(" + v + ")" : Integer.toString(v);
    }

    // ---------------------------------------------------------------- the program

    private SourceSet program() {
        modules = chance(0.4);
        blocks = chance(0.6);
        // the bytecode compiler does not translate them
        blockFormals = blocks && chance(0.2);
        budget = between(40, 90);
        Ctx main = new Ctx();
        typeDeclarations();
        constants();
        data(main);
        records(main);
        if (blocks) {
            blocks(main);
        }
        if (chance(0.5)) {
            overlay(main);
        }
        if (modules) {
            externals(main);
        }
        if (chance(0.6)) {
            representations();
        }
        if (chance(0.5)) {
            targets(main);
        }
        if (chance(0.6)) {
            tablesOfItems();
        }
        ownTables = main.ownTables;
        int functions = between(1, 4);
        int procedures = between(1, 4);
        for (int i = 0; i < functions + procedures; i++) {
            Sub s = signature(i >= procedures, null);
            s.order = subs.size();
            subs.add(s);
        }
        // subroutines call later ones only; pure functions come last
        List<String> bodies = new ArrayList<>();
        for (Sub s : subs) {
            if (!s.external) {
                bodies.addAll(definition(s, main));
            }
        }
        List<String> inline = new ArrayList<>();
        for (Sub s : subs) {
            if (!s.external && s.attribute.isEmpty() && s.nested.isEmpty() && chance(0.25)) {
                inline.add(s.name);
            }
        }
        List<String> body = new ArrayList<>(init);
        int phases = between(2, 3);
        for (int i = 0; i < phases; i++) {
            body.addAll(statements(main, between(3, 7)));
            for (Sub s : subs) {
                if (!s.pure && chance(0.8)) {
                    body.addAll(call(main, s));
                }
            }
            for (int j = 0; j < special.size() / 3; j++) {
                body.addAll(List.of(pick(special).get().split("\n")));
            }
            body.add("DUMP;");
        }
        List<String> text = new ArrayList<>();
        String poolName = "POOL" + seed + ".jov";
        text.add("START !COMPOOL ('J73IO');" + (modules ? " !COMPOOL ('" + poolName + "');" : ""));
        text.add("PROGRAM STRUCT;");
        text.add("BEGIN");
        text.addAll(defines);
        text.addAll(decls);
        if (!inline.isEmpty()) {
            text.add("INLINE " + String.join(", ", inline) + ";");
        }
        text.addAll(body);
        text.addAll(bodies);
        text.addAll(specialSubs);
        if (actions) {
            text.addAll(List.of("PROC ACTONE(ACA);", "BEGIN", "ITEM ACA S 15;", "PUTI(SYSOUT, ACA, 6);",
                    "ENDREC(SYSOUT);", "END"));
            text.addAll(List.of("PROC ACTTWO(ACB);", "BEGIN", "ITEM ACB S 15;", "FUEL = FUEL - ACB MOD 3;", "END"));
        }
        text.add("PROC DUMP;");
        text.add("BEGIN");
        text.addAll(dump);
        text.add("END");
        text.add("END");
        text.add("TERM");
        List<SourceSet.Unit> units = new ArrayList<>();
        units.add(new SourceSet.Unit("seed" + seed + ".jov", indent(text)));
        if (modules) {
            pool.add(0, "START COMPOOL POOL" + seed + ";");
            pool.add("TERM");
            module.add(0, "START !COMPOOL ('" + poolName + "');");
            module.add("TERM");
            units.add(new SourceSet.Unit(poolName, indent(pool)));
            units.add(new SourceSet.Unit("MOD" + seed + ".jov", indent(module)));
        }
        return new SourceSet(units);
    }

    private static String indent(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        int depth = 0;
        for (String l : lines) {
            if (l.startsWith("END") && !l.startsWith("ENDREC")) {
                depth--;
            }
            sb.append("  ".repeat(Math.max(0, depth))).append(l).append('\n');
            if (l.equals("BEGIN") || l.endsWith(" BEGIN")) {
                depth++;
            }
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- types and constants

    private void typeDeclarations() {
        int n = between(1, 3);
        for (int i = 1; i <= n; i++) {
            StatusType s = new StatusType();
            s.name = "ST" + i;
            s.plain = i == 1 || chance(0.5);
            int m = between(2, 6);
            StringBuilder sb = new StringBuilder();
            int value = 0;
            for (int j = 0; j < m; j++) {
                String v = j == 1 && chance(0.4) ? "V(BOTH)" : "V(S" + i + (char) ('A' + j) + ")";
                s.values.add(v);
                sb.append(j == 0 ? "" : ", ");
                if (!s.plain && (j == 0 || chance(0.4))) {
                    value += between(1, 5);
                    sb.append(value).append(' ');
                }
                value++;
                sb.append(v);
            }
            declare("TYPE " + s.name + " STATUS " + (chance(0.3) ? "6 " : "") + "(" + sb + ");");
            statuses.add(s);
        }
        small = new T('S', 15, "S 15");
        types.add(small);
        types.add(new T('U', 8, "U 8"));
        types.add(new T('F', 0, "F"));
        types.add(new T('A', 6, chance(0.5) ? "A 7,6" : "A,R 7,6"));
        types.add(new T('B', 1, "B 1"));
        int b = between(2, 16);
        types.add(new T('B', b, "B " + b));
        int c = between(1, 9);
        types.add(new T('C', c, "C " + c));
        for (int i = 0; i < statuses.size(); i++) {
            types.add(new T('V', i, statuses.get(i).name));
        }
        if (chance(0.5)) {
            int s = between(7, 14);
            declare("TYPE TINT S " + s + ";");
            types.add(new T('S', s, "TINT"));
        }
        if (chance(0.5)) {
            int s = between(2, 12);
            declare("TYPE TCHR C " + s + ";");
            types.add(new T('C', s, "TCHR"));
        }
        if (chance(0.5)) {
            declare("TYPE TFLT F 20;");
            types.add(new T('F', 20, "TFLT"));
        }
        if (chance(0.5)) {
            define("DEFINE DTEN \"10\";");
            define("DEFINE DWRAP(A) \"((!A) MOD DTEN)\";");
            define("DEFINE DSUM(A, B) \"((!A) + (!B))\";");
        }
    }

    private void declare(String text) {
        (modules ? pool : decls).add(text);
    }

    private void define(String text) {
        (modules ? pool : defines).add(text);
    }

    private boolean hasDefines() {
        return (modules ? pool : defines).stream().anyMatch(s -> s.startsWith("DEFINE"));
    }

    private void constants() {
        int n = between(1, 3);
        for (int i = 0; i < n; i++) {
            T t = pick(types);
            String name = fresh("KI");
            declare("CONSTANT ITEM " + name + " " + t.text + " = " + literal(t) + ";");
            constants.add(new Var(name, t, List.of(), name, false));
        }
        n = between(0, 2);
        for (int i = 0; i < n; i++) {
            T t = pick(types);
            List<Dim> dims = dims(1);
            String name = fresh("KT");
            declare("CONSTANT TABLE " + name + dimText(dims) + " " + t.text + " = " + presets(t, dims, false) + ";");
            constants.add(new Var(name + "(#)", t, dims, name, false));
            dumpTable(name + "(#)", t, dims, dump);
        }
    }

    private String dimText(List<Dim> dims) {
        if (dims.isEmpty()) {
            return "";
        }
        List<String> d = new ArrayList<>();
        dims.forEach(x -> d.add(x.text()));
        return " (" + String.join(", ", d) + ")";
    }

    private List<Dim> dims(int most) {
        int n = between(1, most);
        List<Dim> r = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            StatusType s = statuses.get(0);
            if (chance(0.2)) {
                int lo = between(0, s.values.size() - 2);
                r.add(new Dim(lo, between(lo + 1, s.values.size() - 1), s, null));
            } else {
                int lo = pick(List.of(0, 0, 1, -1));
                r.add(Dim.of(lo, lo + between(1, n == 1 ? 5 : 2)));
            }
        }
        return r;
    }

    private static int entries(List<Dim> dims) {
        int n = 1;
        for (Dim d : dims) {
            n *= d.hi - d.lo + 1;
        }
        return n;
    }

    /** A table preset for all entries, or for a part of them. */
    private String presets(T t, List<Dim> dims, boolean partial) {
        int n = entries(dims);
        int k = rnd.nextInt(partial ? 5 : 3);
        List<String> v = new ArrayList<>();
        switch (k) {
            case 0 -> {
                return n + "(" + literal(t) + ")";
            }
            case 1 -> {
                int m = between(1, n);
                v.add(m + "(" + literal(t) + ")");
                for (int i = m; i < n; i++) {
                    v.add(literal(t));
                }
            }
            case 2 -> {
                for (int i = 0; i < n; i++) {
                    v.add(literal(t));
                }
            }
            case 3 -> {
                for (int i = 0; i < n; i++) {
                    v.add(i > 0 && i < n - 1 && chance(0.4) ? "" : literal(t));
                }
            }
            default -> {
                v.add(literal(t));
                List<String> at = new ArrayList<>();
                for (Dim d : dims) {
                    at.add(d.status != null ? d.status.values.get(d.hi) : Integer.toString(d.hi));
                }
                v.add("POS (" + String.join(", ", at) + "): " + literal(t));
            }
        }
        return String.join(", ", v);
    }

    /** A value of a type, computable at compile time. */
    private String literal(T t) {
        return switch (t.k) {
            case 'S' -> Integer.toString(between(-99, 99));
            case 'U' -> Integer.toString(between(0, 99));
            case 'F' -> between(-90, 90) + pick(List.of(".5", ".25", ".0", ".125"));
            case 'A' -> between(-40, 40) + pick(List.of(".5", ".25", ".0"));
            case 'B' -> t.n == 1 ? pick(List.of("TRUE", "FALSE", "1B'1'", "1B'0'"))
                    : String.format("4B'%X'", rnd.nextInt(1 << Math.min(16, t.n)));
            case 'C' -> "'" + word(between(1, t.n)) + "'";
            case 'V' -> pick(statuses.get(t.n).values);
            default -> "NULL";
        };
    }

    private String word(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append("ABCDEFGH xyz019".charAt(rnd.nextInt(15)));
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- data

    private void data(Ctx main) {
        decls.add("ITEM FUEL S 15 = " + between(40, 90) + ";");
        dump.add("PUTI(SYSOUT, FUEL, 5);");
        dump.add("ENDREC(SYSOUT);");
        for (T t : types) {
            for (int i = 0; i < (chance(0.5) ? 2 : 1); i++) {
                String name = fresh("G" + t.k);
                decls.add("ITEM " + name + " " + t.text + " = " + literal(t) + ";");
                (chance(0.5) ? main.own : main.shared).add(new Var(name, t, List.of(), name, true));
                dump.addAll(show(t, name));
            }
        }
        int n = between(1, 4);
        for (int i = 0; i < n; i++) {
            T t = pick(types);
            table(main, t, dims(3), chance(0.6));
        }
        // two tables of one shape, for assignments and parameters
        T t = pick(types);
        List<Dim> d = List.of(Dim.of(0, 3));
        table(main, t, d, true);
        table(main, t, d, true);
        if (chance(0.6)) {
            packed(main);
        }
        if (chance(0.3)) {
            String name = fresh("GZ");
            decls.add("TABLE " + name + ";");
            decls.add("BEGIN");
            T u = pick(types);
            decls.add("ITEM " + name + "A " + u.text + " = " + literal(u) + ";");
            decls.add("END");
            main.shared.add(new Var(name + "A", u, List.of(), name, true));
            dump.addAll(show(u, name + "A"));
        }
    }

    private void table(Ctx c, T t, List<Dim> dims, boolean own) {
        String name = fresh("GT");
        String shape = "";
        if (t.k == 'U' && chance(0.4) || t.k == 'S' && t.n == 15 && chance(0.2)) {
            shape = t.k == 'U' ? "T 8 " : "PARALLEL ";
        }
        boolean preset = chance(0.7);
        decls.add("TABLE " + name + (chance(0.2) ? " STATIC" : "") + dimText(dims) + " " + shape + t.text
                + (preset ? " = " + presets(t, dims, t.k != 'V') : "") + ";");
        Var v = new Var(name + "(#)", t, dims, name, true);
        if (!preset) {
            everyEntry(v, init);
        }
        (own ? c.own : c.shared).add(v);
        if (own) {
            c.ownTables.add(new Tab(name, shape, dims, t, true, null));
        }
        dumpTable(name + "(#)", t, dims, dump);
    }

    /** Writes loops over integer dimensions, with the letters X, Y and Z; returns the text with them as the index. */
    private static String loops(List<Dim> dims, List<String> out, String text) {
        List<String> ix = new ArrayList<>();
        for (int i = 0; i < dims.size(); i++) {
            Dim d = dims.get(i);
            String l = "" + "XYZ".charAt(i);
            if (d.star != null && d.star.startsWith("=")) {
                ix.add(d.star.substring(1));
                continue;
            }
            ix.add(l);
            if (d.star != null) {
                out.add("FOR " + l + " : 0 BY 1 WHILE " + l + " < " + d.star + ";");
            } else {
                out.add("FOR " + l + " : " + d.lo + " BY 1 WHILE " + l + " <= " + d.hi + ";");
            }
        }
        return text.replace("#", String.join(", ", ix));
    }

    /** Writes statements for every entry; status dimensions are written out value by value. */
    private static void entries(String text, List<Dim> dims, List<String> out, Function<String, List<String>> action) {
        for (int i = 0; i < dims.size(); i++) {
            Dim d = dims.get(i);
            if (d.status != null) {
                // a mark in the index list keeps the place of the value
                List<Dim> rest = new ArrayList<>(dims);
                for (int v = d.lo; v <= d.hi; v++) {
                    rest.set(i, new Dim(0, 0, null, "=" + d.status.values.get(v)));
                    entries(text, rest, out, action);
                }
                return;
            }
        }
        String x = loops(dims, out, text);
        out.add("BEGIN");
        out.addAll(action.apply(x));
        out.add("END");
    }

    private void dumpTable(String text, T t, List<Dim> dims, List<String> out) {
        entries(text, dims, out, x -> show(t, x));
    }

    /** Statements that print a value. */
    private List<String> show(T t, String x) {
        List<String> r = new ArrayList<>();
        switch (t.k) {
            case 'S', 'U' -> r.add("PUTI(SYSOUT, " + x + ", 7);");
            case 'F' -> r.add("PUTE(SYSOUT, " + x + ", 14, 5);");
            case 'A' -> r.add("PUTF(SYSOUT, (* F 20 *)(" + x + "), 14, 6);");
            case 'B' -> r.add("PUTB(SYSOUT, " + x + ", 1, " + t.n + ");");
            case 'C' -> r.add("PUTA(SYSOUT, " + x + ", " + t.n + ");");
            case 'V' -> r.add("PUTB(SYSOUT, (* B 6 *)(" + x + "), 1, 6);");
            default -> {
                r.add("IF " + x + " = NULL;");
                r.add("PUTA(SYSOUT, 'null', 4);");
                r.add("ELSE");
                r.add("PUTI(SYSOUT, RKEY @ (" + x + "), 6);");
            }
        }
        r.add("ENDREC(SYSOUT);");
        return r;
    }

    /** A table of several items: packed, tight or specified. */
    private void packed(Ctx c) {
        String name = fresh("GP");
        List<Dim> dims = List.of(Dim.of(0, between(1, 4)));
        int form = rnd.nextInt(4);
        String[] heading = {"", " " + pick(List.of("N", "M", "D")), " W 3", " V"};
        decls.add("TABLE " + name + dimText(dims) + heading[form] + ";");
        decls.add("BEGIN");
        int n = form >= 2 ? 3 : between(2, 4);
        for (int i = 0; i < n; i++) {
            T t = pick(types);
            while (form >= 2 && !(t.integer() || t.k == 'B' || t.k == 'V' || t.k == 'C' && t.n == 1)) {
                t = pick(types);
            }
            String item = name + (char) ('A' + i);
            // variable-length entries: every entry uses its first word only
            String pos = form == 2 ? " POS (0, " + i + ")" : form == 3 ? " POS (0, 0)" : "";
            if (form == 3 && i > 0) {
                break;
            }
            boolean preset = form != 3 && chance(0.5);
            decls.add("ITEM " + item + " " + t.text + pos + (preset ? " = " + presets(t, dims, false) : "") + ";");
            Var v = new Var(item + "(#)", t, dims, name, true);
            if (!preset) {
                everyEntry(v, init);
            }
            (chance(0.5) && form == 0 ? c.own : c.shared).add(v);
            dumpTable(v.text, t, dims, dump);
        }
        decls.add("END");
    }

    /** A table type with a key and a link, a type that is LIKE it, and pointers to its entries. */
    private void records(Ctx c) {
        T a = pick(types);
        T b = pick(types);
        declare("TYPE RNODE TABLE;");
        declare("BEGIN");
        declare("ITEM RKEY S 15;");
        declare("ITEM RVAL " + a.text + ";");
        declare("ITEM RNEXT P RNODE;");
        declare("END");
        pointer = new T('P', 0, "P RNODE");
        decls.add("TABLE RTAB (1 : 4) RNODE;");
        decls.add("ITEM PHEAD P RNODE;");
        init.add("FOR I : 1 BY 1 WHILE I <= 4;");
        init.add("BEGIN");
        init.add("PHEAD = LOC(RTAB(I));");
        init.add("RKEY @ PHEAD = I * " + between(2, 20) + ";");
        init.add("RVAL @ PHEAD = " + literal(a) + ";");
        init.add("RNEXT @ PHEAD = NULL;");
        init.add("IF I < 4;");
        init.add("RNEXT @ PHEAD = LOC(RTAB(I + 1));");
        init.add("END");
        init.add("PHEAD = LOC(RTAB(1));");
        dump.add("FOR P : PHEAD THEN RNEXT @ (P) WHILE P <> NULL;");
        dump.add("BEGIN");
        dump.addAll(show(small, "RKEY @ (P)"));
        dump.addAll(show(a, "RVAL @ (P)"));
        dump.add("END");
        for (int i = 0; i < 3; i++) {
            String name = fresh("GQ");
            decls.add("ITEM " + name + " P RNODE;");
            init.add(name + " = " + (i == 0 ? "NULL" : "LOC(RTAB(" + between(1, 4) + "))") + ";");
            (i < 2 ? c.own : c.shared).add(new Var(name, pointer, List.of(), name, true));
            dump.addAll(show(pointer, name));
        }
        // PSET always points to an entry, so its items are variables like any other
        decls.add("ITEM PSET P RNODE;");
        init.add("PSET = LOC(RTAB(" + between(1, 4) + "));");
        c.shared.add(new Var("RKEY @ PSET", small, List.of(), "RTAB", true));
        c.shared.add(new Var("RVAL @ PSET", a, List.of(), "RTAB", true));
        if (chance(0.5)) {
            declare("TYPE RMORE TABLE LIKE RNODE;");
            declare("ITEM REXTRA " + b.text + ";");
            decls.add("TABLE RTWO (0 : 1) RMORE;");
            decls.add("ITEM PMORE P RMORE;");
            init.add("PMORE = LOC(RTWO(1));");
            init.add("REXTRA @ PMORE = " + literal(b) + ";");
            init.add("RKEY @ PMORE = " + between(-99, 99) + ";");
            c.shared.add(new Var("REXTRA @ PMORE", b, List.of(), "RTWO", true));
            c.shared.add(new Var("RKEY @ ((* P RNODE *)(PMORE))", small, List.of(), "RTWO", false));
            dump.addAll(show(b, "REXTRA @ PMORE"));
        }
    }

    // ---------------------------------------------------------------- blocks

    private T blockItem;

    private void blocks(Ctx c) {
        T a = pick(types);
        T b = pick(types);
        String name = fresh("BL");
        decls.add("BLOCK " + name + ";");
        decls.add("BEGIN");
        List<Dim> dims = dims(2);
        decls.add("ITEM " + name + "A " + a.text + " = " + literal(a) + ";");
        decls.add("TABLE " + name + "T" + dimText(dims) + " " + b.text + " = " + presets(b, dims, false) + ";");
        if (chance(0.5)) {
            decls.add("BLOCK " + name + "N;");
            decls.add("BEGIN");
            decls.add("ITEM " + name + "B " + b.text + " = " + literal(b) + ";");
            decls.add("END");
            c.own.add(new Var(name + "B", b, List.of(), name + "B", true));
            dump.addAll(show(b, name + "B"));
        }
        if (chance(0.5)) {
            decls.add("ITEM " + name + "X S 15;");
            decls.add("ITEM " + name + "Y B 16;");
            decls.add("OVERLAY " + name + "X : " + name + "Y;");
            init.add(name + "X = " + between(-99, 99) + ";");
            c.shared.add(new Var(name + "Y", new T('B', 16, "B 16"), List.of(), name + "Y", true));
            dump.addAll(show(small, name + "X"));
        }
        decls.add("END");
        (chance(0.5) ? c.own : c.shared).add(new Var(name + "A", a, List.of(), name + "A", true));
        c.shared.add(new Var(name + "T(#)", b, dims, name + "T", true));
        dump.addAll(show(a, name + "A"));
        dumpTable(name + "T(#)", b, dims, dump);

        blockItem = pick(types);
        declare("TYPE SHAPE BLOCK");
        declare("BEGIN");
        declare("ITEM BNUM S 15;");
        declare("ITEM BVAL " + blockItem.text + ";");
        declare("TABLE BTAB (1 : 3) S 15;");
        declare("BLOCK BINNER;");
        declare("BEGIN");
        declare("ITEM BFLAG B 1;");
        declare("END");
        declare("END");
        decls.add("BLOCK BONE SHAPE = " + between(-99, 99) + ", " + literal(blockItem) + ", (" + between(1, 9)
                + ", 2(" + between(1, 9) + ")), (TRUE);");
        decls.add("BLOCK BTWO SHAPE;");
        decls.add("BLOCK BTRE SHAPE;");
        decls.add("ITEM PBL P SHAPE;");
        init.add("BTWO = BONE;");
        init.add("BTRE = BONE;");
        init.add("PBL = (* P SHAPE *)(LOC(BTRE));");
        c.ownBlocks.add("BONE");
        c.ownBlocks.add("BTWO");
        c.shared.add(new Var("BNUM @ PBL", small, List.of(), "BTRE", true));
        c.shared.add(new Var("BVAL @ PBL", blockItem, List.of(), "BTRE", true));
        c.shared.add(new Var("BTAB(#) @ PBL", small, List.of(Dim.of(1, 3)), "BTRE", true));
        for (String s : List.of("BONE", "BTWO", "BTRE")) {
            dump.add("PBL = (* P SHAPE *)(LOC(" + s + "));");
            dump.addAll(show(small, "BNUM @ PBL"));
            dump.addAll(show(blockItem, "BVAL @ PBL"));
            dump.addAll(show(small, "BTAB(3) @ PBL"));
            dump.addAll(show(new T('B', 1, "B 1"), "BFLAG @ PBL"));
        }
    }

    private void overlay(Ctx c) {
        decls.add("ITEM OVA S 15;");
        decls.add("ITEM OVB U 15;");
        decls.add("TABLE OVT (0 : 3) S 15;");
        decls.add("ITEM OVD B 16;");
        decls.add(pick(List.of("OVERLAY OVA, W 1, OVB : OVT;", "OVERLAY OVT : W 2, OVA, OVB;",
                "OVERLAY OVT : (OVA : OVD), OVB;", "OVERLAY OVT : OVA, (OVB : OVD), W 1;")));
        if (chance(0.5)) {
            decls.add("!INTERFERENCE OVA : OVT;");
        }
        init.add("FOR I : 0 BY 1 WHILE I <= 3;");
        init.add("OVT(I) = I * " + between(1, 30) + ";");
        init.add("OVA = " + between(0, 99) + ";");
        init.add("OVB = " + between(0, 99) + ";");
        init.add("OVD = 4B'0011';");
        c.shared.add(new Var("OVA", small, List.of(), "OVA", true));
        c.shared.add(new Var("OVB", new T('U', 15, "U 15"), List.of(), "OVB", true));
        c.shared.add(new Var("OVT(#)", small, List.of(Dim.of(0, 3)), "OVT", true));
        dump.addAll(show(small, "OVA"));
        dump.addAll(show(small, "OVB"));
        dumpTable("OVT(#)", small, List.of(Dim.of(0, 3)), dump);
    }

    // ---------------------------------------------------------------- data of special statements

    private String at(int hi) {
        return Integer.toString(between(0, hi));
    }

    /** REP as a target and as a value (6.3.1), for items and table entries of every type. */
    private void representations() {
        for (int i = 0; i < 2; i++) {
            T t = pick(types);
            String n = fresh("RP");
            decls.add("BEGIN");
            decls.add("ITEM " + n + "A " + t.text + " = " + literal(t) + ";");
            decls.add("ITEM " + n + "B " + t.text + " = " + literal(t) + ";");
            decls.add("END");
            decls.add("TABLE " + n + "T (3) " + t.text + " = " + presets(t, List.of(Dim.of(0, 3)), false) + ";");
            decls.add("TABLE " + n + "U (3) W 2;");
            decls.add("BEGIN");
            T u = pick(List.of(new T('S', 7, "S 7"), new T('U', 8, "U 8"), new T('C', 1, "C 1"), new T('B', 5, "B 5")));
            decls.add("ITEM " + n + "C " + u.text + " POS (3, 1);");
            decls.add("END");
            init.add("FOR I : 0 BY 1 WHILE I <= 3;");
            init.add(n + "C(I) = " + literal(u) + ";");
            special.add(() -> "REP(" + n + "A) = REP(" + n + "B);");
            special.add(() -> n + "B = " + literal(t) + ";");
            special.add(() -> "REP(" + n + "T(" + at(3) + ")) = REP(" + n + pick(List.of("A", "B")) + ");");
            special.add(() -> "REP(" + n + "A) = REP(" + n + "T(" + at(3) + "));");
            special.add(() -> "REP(" + n + "C(" + at(3) + ")) = REP(" + n + "C(" + at(3) + "));");
            special.add(() -> n + "C(" + at(3) + ") = " + literal(u) + ";");
            special.add(() -> n + "SEE(REP(" + n + "C(" + at(3) + ")));");
            specialSubs.addAll(List.of("PROC " + n + "SEE(" + n + "X);", "BEGIN", "ITEM " + n + "X B 5;",
                    "PUTB(SYSOUT, " + n + "X, 1, 5);", "ENDREC(SYSOUT);", "END"));
            dump.addAll(show(t, n + "A"));
            dumpTable(n + "T(#)", t, List.of(Dim.of(0, 3)), dump);
            dumpTable(n + "C(#)", u, List.of(Dim.of(0, 3)), dump);
        }
    }

    /** Pointers to items and tables, untyped pointers, and LOC of data of every type. */
    private void targets(Ctx c) {
        T t = pick(types);
        T u = pick(types);
        declare("TYPE TCELL " + t.text + ";");
        declare("TYPE TROW TABLE (0 : 3) " + u.text + ";");
        T cell = new T(t.k, t.n, "TCELL");
        decls.add("ITEM TGA TCELL = " + literal(t) + ";");
        decls.add("ITEM TGB TCELL = " + literal(t) + ";");
        decls.add("TABLE TGR TROW = " + presets(u, List.of(Dim.of(0, 3)), false) + ";");
        decls.add("ITEM TPC P TCELL;");
        decls.add("ITEM TPR P TROW;");
        decls.add("ITEM TPU P;");
        decls.add("ITEM TPV P = NULL;");
        decls.add("ITEM TPL " + t.text + " = " + literal(t) + ";");
        init.add("TPC = (* P TCELL *)(LOC(TGA));");
        init.add("TPR = (* P TROW *)(LOC(TGR));");
        init.add("TPU = LOC(TPL);");
        special.add(() -> "@ TPC = " + value(c, t, 1) + ";");
        special.add(() -> "@ TPR (" + at(3) + ") = " + value(c, u, 1) + ";");
        special.add(() -> "@ TPR (" + at(3) + ") = @ TPR (" + at(3) + ");");
        special.add(() -> "TPC = (* P TCELL *)(LOC(" + pick(List.of("TGA", "TGB")) + "));");
        special.add(() -> "TPU = " + pick(List.of("TPC", "TPR", "LOC(TPL)", "TFUN(TPU)", "TFUN(TPC)")) + ";");
        special.add(() -> "TPV = " + pick(List.of("TPU", "NULL", "TFUN(TPR)")) + ";");
        special.add(() -> "IF " + pick(List.of("TPU = TPV", "TPU <> TPV", "TPV <> NULL", "TPU = TPC", "TPC = TFUN(TPC)",
                "TPC <> (* P TCELL *)(LOC(TGB))")) + ";\nTSAY(1);\nELSE\nTSAY(0);");
        if (t.k == 'C') {
            special.add(() -> "BYTE(@ TPC, 0, 1) = 'Q';");
        }
        special.add(() -> "TSET(" + at(3) + " : @ TPC, TPL);");
        special.add(() -> "TSKIP;");
        specialSubs.addAll(List.of("PROC TFUN(TFA) P;", "BEGIN", "ITEM TFA P;", "TFUN = TFA;", "END",
                "PROC TSAY(TSA);", "BEGIN", "ITEM TSA S 15;", "PUTI(SYSOUT, TSA, 3);", "ENDREC(SYSOUT);", "END",
                "PROC TSET(TSB : TSC, BYREF TSD);", "BEGIN", "ITEM TSB S 15;", "ITEM TSC TCELL;", "ITEM TSD " + t.text
                        + ";", "TSD = TSC;", "IF TSB > 1;", "TSC = " + literal(cell) + ";", "END",
                "PROC TSKIP;", "FUEL = FUEL - 1;"));
        dump.addAll(show(t, "TGA"));
        dump.addAll(show(t, "TGB"));
        dump.addAll(show(t, "TPL"));
        dumpTable("TGR(#)", u, List.of(Dim.of(0, 3)), dump);
    }

    /** Tables of several items: assigned as a whole and by entry, and as parameters. */
    private void tablesOfItems() {
        int n = between(1, 3);
        List<T> ts = new ArrayList<>();
        List<String> places = new ArrayList<>();
        boolean words = chance(0.4);
        for (int i = 0; i < n; i++) {
            T t = pick(types);
            while (words && !t.integer() && t.k != 'B' && t.k != 'V') {
                t = pick(types);
            }
            ts.add(t);
            places.add(words ? " POS (0, " + i + ")" : "");
        }
        String shape = words ? " W " + n : pick(List.of("", "", " M", " D"));
        // items of a parallel table lie within one word (2.1.2.1)
        if (!words && ts.stream().allMatch(t -> "SUVAB".indexOf(t.k) >= 0 || t.k == 'C' && t.n <= 2) && chance(0.6)) {
            shape = " PARALLEL";
        }
        String description = shape;
        Function<String, List<String>> items = p -> {
            List<String> r = new ArrayList<>(List.of("BEGIN"));
            for (int i = 0; i < ts.size(); i++) {
                r.add("ITEM " + p + (char) ('A' + i) + " " + ts.get(i).text + places.get(i) + ";");
            }
            r.add("END");
            return r;
        };
        List<Dim> dims = List.of(Dim.of(0, 3));
        for (String name : List.of("MTA", "MTB")) {
            decls.add("TABLE " + name + " (3)" + description + ";");
            decls.addAll(items.apply(name));
            for (int i = 0; i < n; i++) {
                Var v = new Var(name + (char) ('A' + i) + "(#)", ts.get(i), dims, name, true);
                everyEntry(v, init);
                T t = ts.get(i);
                special.add(() -> v.text.replace("#", at(3)) + " = " + literal(t) + ";");
                dumpTable(v.text, t, dims, dump);
            }
        }
        // one entry without a dimension
        decls.add("TABLE MTO" + (description.equals(" PARALLEL") ? "" : description) + ";");
        decls.addAll(items.apply("MTO"));
        boolean parallel = description.equals(" PARALLEL");
        special.add(() -> "MTA = MTB;");
        // the interpreter cannot treat an entry of a parallel table as a whole
        if (!parallel) {
            special.add(() -> "MTB(" + at(3) + ") = MTA(" + at(3) + ");");
            special.add(() -> "MTO = MTA(" + at(3) + ");\nMTB(" + at(3) + ") = MTO;");
        }
        String[] in = {"", "BYREF ", "BYVAL "};
        String[] out = {"", "BYREF ", "BYVAL ", "BYRES "};
        int bi = rnd.nextInt(3);
        int bo = rnd.nextInt(4);
        boolean star = bi < 2 && bo < 2 && !parallel && chance(0.5);
        String d = star ? " (*)" : " (3)";
        special.add(() -> "MCOPY(MTA, " + at(3) + " : MTB);");
        special.add(() -> "MCOPY(MTB, " + at(3) + " : MTA);");
        specialSubs.add("PROC MCOPY(" + in[bi] + "MFI, MFK : " + out[bo] + "MFO);");
        specialSubs.add("BEGIN");
        specialSubs.add("TABLE MFI" + d + description + ";");
        specialSubs.addAll(items.apply("MFI"));
        specialSubs.add("TABLE MFO" + d + description + ";");
        specialSubs.addAll(items.apply("MFO"));
        specialSubs.add("ITEM MFK S 15;");
        if (bo == 3) {
            specialSubs.add("MFO = MFI;");
        }
        specialSubs.add(parallel ? "MFOA(MFK) = MFIA(3 - MFK);" : "MFO(MFK) = MFI(3 - MFK);");
        for (int i = 0; i < n; i++) {
            char l = (char) ('A' + i);
            specialSubs.add("MFO" + l + "(0) = " + pick(List.of(literal(ts.get(i)), "MFI" + l + "(MFK)")) + ";");
        }
        specialSubs.add("IF MFK = 1;");
        specialSubs.add("RETURN;");
        specialSubs.add(parallel ? "MFOA(MFK) = MFOA(0);" : "MFO(MFK) = MFO(0);");
        specialSubs.add("END");
    }

    // ---------------------------------------------------------------- other modules

    private void externals(Ctx c) {
        T a = pick(types);
        T b = pick(types);
        List<Dim> dims = dims(2);
        String t = "TABLE XTAB" + dimText(dims) + " " + b.text;
        pool.add("REF BEGIN");
        pool.add("ITEM XONE " + a.text + ";");
        pool.add(t + ";");
        pool.add("END");
        module.add("DEF BEGIN");
        module.add("ITEM XONE " + a.text + " = " + literal(a) + ";");
        module.add(t + " = " + presets(b, dims, false) + ";");
        module.add("END");
        module.add("ITEM XHIDE S 15 = " + between(-99, 99) + ";");
        if (chance(0.5)) {
            // the presets of the compool hold for the block instance (2.5.1)
            pool.addAll(List.of("REF BLOCK XBL;", "BEGIN", "ITEM XBA " + a.text + " = " + literal(a) + ";",
                    "TABLE XBT (1 : 3) S 15 = 2(" + between(-9, 9) + "), 5;", "END", "REF ITEM XSOLE " + b.text + ";"));
            module.add("DEF BLOCK INSTANCE XBL;");
            module.add("DEF ITEM XSOLE " + b.text + " = " + literal(b) + ";");
            c.shared.add(new Var("XBA", a, List.of(), "XBA", true));
            c.shared.add(new Var("XBT(#)", small, List.of(Dim.of(1, 3)), "XBT", true));
            c.shared.add(new Var("XSOLE", b, List.of(), "XSOLE", true));
            dump.addAll(show(a, "XBA"));
            dumpTable("XBT(#)", small, List.of(Dim.of(1, 3)), dump);
            dump.addAll(show(b, "XSOLE"));
        }
        c.shared.add(new Var("XONE", a, List.of(), "XONE", true));
        c.shared.add(new Var("XTAB(#)", b, dims, "XTAB", true));
        dump.addAll(show(a, "XONE"));
        dumpTable("XTAB(#)", b, dims, dump);

        T r = pick(types);
        Sub f = new Sub();
        f.name = "XFUN";
        f.result = r;
        f.external = true;
        f.pure = true;
        Formal x = formal(r, false);
        x.binding = "";
        f.formals.add(x);
        Formal y = formal(small, false);
        y.binding = "";
        f.formals.add(y);
        subs.add(f);
        reference(f);
        module.add("DEF " + heading(f));
        module.add("BEGIN");
        module.addAll(formalDeclarations(f));
        module.add("XFUN = " + x.name + ";");
        module.add("IF " + y.name + " > 0;");
        module.add("XFUN = " + literal(r) + ";");
        module.add("END");

        Sub p = new Sub();
        p.name = "XPROC";
        p.external = true;
        p.aborts = chance(0.4);
        p.formals.add(x);
        Formal o = formal(r, true);
        o.binding = pick(List.of("", "BYREF", "BYRES"));
        p.formals.add(o);
        subs.add(p);
        reference(p);
        module.add("DEF " + heading(p));
        module.add("BEGIN");
        module.addAll(formalDeclarations(p));
        module.add("XHIDE = (XHIDE * 3) MOD 97;");
        module.add(o.name + " = " + x.name + ";");
        if (p.aborts) {
            module.add("IF XHIDE > 0;");
            module.add("ABORT;");
        }
        module.add("END");
    }

    private void reference(Sub s) {
        pool.add("REF " + heading(s));
        pool.add("BEGIN");
        pool.addAll(formalDeclarations(s));
        pool.add("END");
    }

    // ---------------------------------------------------------------- subroutines

    private Formal formal(T t, boolean output) {
        Formal f = new Formal();
        f.name = fresh(output ? "FO" : "FI");
        f.type = t;
        f.output = output;
        f.binding = chance(0.5) ? "" : pick(output ? List.of("BYREF", "BYVAL", "BYRES") : List.of("BYREF", "BYVAL"));
        return f;
    }

    private Sub signature(boolean pure, Sub parent) {
        Sub s = new Sub();
        s.name = fresh(pure ? "FN" : "PR");
        s.pure = pure;
        s.parent = parent;
        List<T> all = new ArrayList<>(types);
        all.add(pointer);
        if (pure || chance(0.3)) {
            s.result = pick(all);
        }
        if (chance(0.3)) {
            s.attribute = pure || chance(0.5) ? "RENT" : "REC";
        }
        if (s.attribute.equals("REC")) {
            Formal f = formal(small, false);
            f.binding = "";
            f.name = fresh("DE");
            s.formals.add(f);
        }
        int n = between(0, 3);
        for (int i = 0; i < n; i++) {
            s.formals.add(formal(pick(all), false));
        }
        List<Tab> tabs = ownTables;
        if (parent == null && !tabs.isEmpty() && chance(0.5)) {
            s.formals.add(tableFormal(pick(tabs), false));
        }
        if (parent == null && blockFormals && chance(0.6)) {
            Formal f = formal(null, !pure && chance(0.5));
            f.what = 'B';
            f.binding = "";
            s.formals.add(f);
        }
        if (parent == null && !pure && chance(0.3)) {
            Formal f = formal(small, false);
            f.what = 'P';
            f.binding = "";
            f.name = fresh("FP");
            s.formals.add(f);
        }
        if (!pure) {
            n = between(0, 3);
            for (int i = 0; i < n; i++) {
                s.formals.add(formal(pick(all), true));
            }
            if (parent == null && !tabs.isEmpty() && chance(0.5)) {
                s.formals.add(tableFormal(pick(tabs), true));
            }
            s.aborts = chance(0.4);
        }
        // the inputs come before the outputs
        List<Formal> in = new ArrayList<>();
        List<Formal> out = new ArrayList<>();
        s.formals.forEach(f -> (f.output ? out : in).add(f));
        s.formals.clear();
        s.formals.addAll(in);
        s.formals.addAll(out);
        return s;
    }

    private List<Tab> ownTables = new ArrayList<>();

    private Formal tableFormal(Tab t, boolean output) {
        Formal f = formal(t.entry, output);
        f.what = 'T';
        boolean star = t.dims.stream().allMatch(d -> d.status == null) && t.shape.isEmpty() && chance(0.4);
        if (star) {
            f.binding = f.binding.equals("BYVAL") || f.binding.equals("BYRES") ? "BYREF" : f.binding;
        }
        List<Dim> dims = new ArrayList<>();
        for (int i = 0; i < t.dims.size(); i++) {
            // the lower bound of a * dimension is 0
            dims.add(!star ? t.dims.get(i) : new Dim(0, 0, null, t.dims.size() == 1 && chance(0.5)
                    ? "NENT(" + f.name + ")" : "(UBOUND(" + f.name + ", " + i + ") + 1)"));
        }
        f.table = new Tab(f.name, t.shape, dims, t.entry, output, null);
        return f;
    }

    private String heading(Sub s) {
        StringBuilder sb = new StringBuilder("PROC ").append(s.name);
        if (!s.attribute.isEmpty()) {
            sb.append(' ').append(s.attribute);
        }
        List<String> in = new ArrayList<>();
        List<String> out = new ArrayList<>();
        for (Formal f : s.formals) {
            (f.output ? out : in).add((f.binding + " " + f.name).trim());
        }
        if (!in.isEmpty() || !out.isEmpty()) {
            sb.append(" (").append(String.join(", ", in));
            if (!out.isEmpty()) {
                sb.append(" : ").append(String.join(", ", out));
            }
            sb.append(')');
        }
        if (s.result != null) {
            sb.append(' ').append(s.result.text);
        }
        return sb.append(';').toString();
    }

    private List<String> formalDeclarations(Sub s) {
        List<String> r = new ArrayList<>();
        for (Formal f : s.formals) {
            switch (f.what) {
                case 'I' -> r.add("ITEM " + f.name + " " + f.type.text + ";");
                case 'T' -> r.add("TABLE " + f.name + dimText(f.table.dims) + " " + f.table.shape + f.type.text + ";");
                case 'B' -> r.add("BLOCK " + f.name + " SHAPE;");
                default -> {
                    r.add("PROC " + f.name + "(" + f.name + "A);");
                    r.add("ITEM " + f.name + "A S 15;");
                }
            }
        }
        return r;
    }

    private List<String> definition(Sub s, Ctx outer) {
        Ctx c = new Ctx();
        c.up = outer;
        c.sub = s;
        c.shared.addAll(outer.shared);
        List<String> d = new ArrayList<>(formalDeclarations(s));
        List<String> b = new ArrayList<>();
        List<String> end = new ArrayList<>();
        if (s.result != null) {
            b.add(s.name + " = " + (s.result.k == 'P' ? "NULL" : literal(s.result)) + ";");
        }
        for (Formal f : s.formals) {
            switch (f.what) {
                case 'I' -> {
                    Var v = new Var(f.name, f.type, List.of(), f.name, f.output);
                    c.own.add(v);
                    if (f.binding.equals("BYRES")) {
                        b.add(f.name + " = " + literal(f.type) + ";");
                    }
                }
                case 'T' -> {
                    Var v = new Var(f.name + "(#)", f.type, f.table.dims, f.name, f.output);
                    c.own.add(v);
                    c.ownTables.add(f.table);
                    if (f.binding.equals("BYRES")) {
                        everyEntry(v, b);
                    }
                }
                case 'B' -> {
                    String p = fresh("PB");
                    d.add("ITEM " + p + " P SHAPE;");
                    b.add(p + " = (* P SHAPE *)(LOC(" + f.name + "));");
                    c.own.add(new Var("BNUM @ " + p, small, List.of(), f.name, f.output));
                    c.own.add(new Var("BVAL @ " + p, blockItem, List.of(), f.name, f.output));
                    c.own.add(new Var("BTAB(#) @ " + p, small, List.of(Dim.of(1, 3)), f.name, f.output));
                }
                default -> {
                }
            }
        }
        int n = between(0, 3);
        for (int i = 0; i < n; i++) {
            T t = pick(types);
            String name = fresh("L" + t.k);
            boolean fixed = !s.pure && chance(0.2);
            d.add("ITEM " + name + (fixed ? " STATIC " : " ") + t.text + (fixed ? " = " + literal(t) : "") + ";");
            if (!fixed) {
                b.add(name + " = " + literal(t) + ";");
            }
            (chance(0.5) ? c.own : c.shared).add(new Var(name, t, List.of(), name, true));
            if (!s.pure) {
                end.addAll(show(t, name));
            }
        }
        if (chance(0.4)) {
            T t = pick(types);
            List<Dim> dims = dims(2);
            String name = fresh("LT");
            d.add("TABLE " + name + dimText(dims) + " " + t.text + ";");
            Var v = new Var(name + "(#)", t, dims, name, true);
            everyEntry(v, b);
            if (chance(0.5)) {
                c.own.add(v);
                c.ownTables.add(new Tab(name, "", dims, t, true, null));
            } else {
                c.shared.add(v);
            }
            if (!s.pure) {
                dumpTable(v.text, t, dims, end);
            }
        }
        if (chance(0.15)) {
            T t = pick(types);
            String name = fresh("LB");
            d.addAll(List.of("BLOCK " + name + ";", "BEGIN", "ITEM " + name + "A " + t.text + ";",
                    "TABLE " + name + "T (0 : 2)" + (chance(0.5) ? " T 8 U 8;" : " U 8;"), "END"));
            Var v = new Var(name + "A", t, List.of(), name, true);
            Var w = new Var(name + "T(#)", new T('U', 8, "U 8"), List.of(Dim.of(0, 2)), name, true);
            everyEntry(v, b);
            everyEntry(w, b);
            c.shared.add(v);
            c.shared.add(w);
            if (!s.pure) {
                end.addAll(show(t, v.text));
            }
        }
        if (!s.pure) {
            b.add("IF FUEL <= 0;");
            b.add("RETURN;");
            b.add("FUEL = FUEL - 1;");
            if (s.parent == null && chance(0.4)) {
                Sub q = signature(chance(0.5), s);
                q.order = s.order;
                q.aborts = false;
                q.external = false;
                s.nested.add(q);
            }
        }
        b.addAll(statements(c, s.pure ? between(1, 3) : between(2, 5)));
        if (s.attribute.equals("REC")) {
            b.add("IF " + s.formals.get(0).name + " > 0;");
            b.add("BEGIN");
            b.addAll(call(c, s));
            b.add("END");
        }
        if (s.aborts) {
            b.add("IF " + condition(c, 1) + ";");
            b.add("ABORT;");
        }
        if (s.result != null) {
            b.add(s.name + " = " + value(c, s.result, 2) + ";");
        }
        List<String> r = new ArrayList<>();
        r.add(heading(s));
        r.add("BEGIN");
        r.addAll(d);
        r.addAll(b);
        r.addAll(end);
        for (Sub q : s.nested) {
            r.addAll(definition(q, c));
        }
        r.add("END");
        return r;
    }

    /** Sets all entries. */
    private void everyEntry(Var v, List<String> out) {
        entries(v.text, v.dims, out, x -> List.of(x + " = " + literal(v.type) + ";"));
    }

    /** The subroutines a body may call. */
    private List<Sub> callable(Ctx c, boolean pure) {
        List<Sub> r = new ArrayList<>();
        for (Sub s : subs) {
            if (s.pure == pure && (c.sub == null || s.external || s.order > c.sub.order && c.sub.parent == null)) {
                r.add(s);
            }
        }
        if (c.sub != null) {
            for (Sub s : c.sub.nested) {
                if (s.pure == pure) {
                    r.add(s);
                }
            }
        }
        return r;
    }

    // ---------------------------------------------------------------- calls

    /** The actual parameters, or null if there is nothing to pass to one of them. */
    private String arguments(Ctx c, Sub s, int depth) {
        if (s.formals.isEmpty()) {
            return "";
        }
        List<String> in = new ArrayList<>();
        List<String> out = new ArrayList<>();
        List<String> used = new ArrayList<>();
        boolean self = c.sub == s;
        for (Formal f : s.formals) {
            String a;
            switch (f.what) {
                case 'I' -> {
                    if (f.name.startsWith("DE")) {
                        a = self ? f.name + " - 1" : Integer.toString(between(0, 2));
                    } else if (f.output) {
                        a = variable(c, f.type, used, true);
                    } else {
                        a = chance(0.5) ? variable(c, f.type, used, false) : null;
                        if (!f.binding.equals("BYREF") && chance(0.15)) {
                            a = constant(c, f.type);
                        }
                        if (a == null) {
                            a = computed(c, f.type, depth);
                        }
                    }
                }
                case 'T' -> a = table(c, f, used);
                case 'B' -> {
                    List<String> bs = new ArrayList<>(c.ownBlocks);
                    bs.removeAll(used);
                    a = bs.isEmpty() ? null : pick(bs);
                    if (a != null) {
                        used.add(a);
                    }
                }
                default -> {
                    if (c.sub == null) {
                        actions = true;
                        a = pick(List.of("ACTONE", "ACTTWO"));
                    } else {
                        a = null;
                        for (Formal g : c.sub.formals) {
                            a = g.what == 'P' ? g.name : a;
                        }
                    }
                }
            }
            if (a == null) {
                return null;
            }
            (f.output ? out : in).add(a);
        }
        return "(" + String.join(", ", in) + (out.isEmpty() ? "" : " : " + String.join(", ", out)) + ")";
    }

    private boolean actions;

    /** A variable of the body's own with exactly this type, used by no other parameter. */
    private String variable(Ctx c, T t, List<String> used, boolean set) {
        List<Var> r = new ArrayList<>();
        for (Var v : c.own) {
            if (v.type.text.equals(t.text) && !used.contains(v.base) && (v.set || !set)) {
                r.add(v);
            }
        }
        if (r.isEmpty()) {
            return null;
        }
        Var v = pick(r);
        used.add(v.base);
        return use(c, v);
    }

    /** A constant, a loop letter or a part of a string as an actual parameter by value, or null. */
    private String constant(Ctx c, T t) {
        if (t.k == 'S' && t.n == 15 && !c.letters.isEmpty() && chance(0.5)) {
            return String.valueOf(pick(c.letters).c);
        }
        if (t.k == 'C' && chance(0.3)) {
            Var v = some(c, "C", t.text);
            return v == null ? null : "BYTE(" + use(c, v) + ", 0, 1)";
        }
        for (Var v : constants) {
            if (v.type.text.equals(t.text)) {
                return use(c, v);
            }
        }
        return null;
    }

    private String table(Ctx c, Formal f, List<String> used) {
        List<String> r = new ArrayList<>();
        for (Tab t : c.ownTables) {
            boolean fits = t.entry.text.equals(f.type.text) && t.shape.equals(f.table.shape) && !used.contains(t.name)
                    && (t.set || !f.output);
            if (fits && (dimText(t.dims).equals(dimText(f.table.dims)) && t.dims.get(0).star == null
                    || f.table.dims.get(0).star != null && t.dims.size() == f.table.dims.size()
                    && t.dims.stream().allMatch(d -> d.status == null))) {
                r.add(t.name);
            }
        }
        if (r.isEmpty()) {
            return null;
        }
        String t = pick(r);
        used.add(t);
        return t;
    }

    /** A formula that is not a variable, so that it is never bound by reference to one. */
    private String computed(Ctx c, T t, int depth) {
        String v = value(c, t, depth);
        return switch (t.k) {
            case 'S', 'U' -> "(" + v + " + 0)";
            case 'F' -> "(* " + t.text.replace("TFLT", "F 20") + " *)(" + v + " * 1.0)";
            case 'A' -> "(* " + t.text + " *)((* A 7,6 *)(" + v + ") / 1)";
            case 'B' -> "(" + v + " OR " + literal(t) + ")";
            case 'C' -> t.text.startsWith("T") ? t.text + "(" + v + ")" : "(* " + t.text + " *)(" + v + ")";
            case 'V' -> literal(t);
            default -> chance(0.3) ? "NULL" : "LOC(RTAB(" + index(c, Dim.of(1, 4)) + "))";
        };
    }

    private List<String> call(Ctx c, Sub s) {
        String a = arguments(c, s, 1);
        List<String> r = new ArrayList<>();
        if (a == null) {
            return r;
        }
        String text = s.name + a;
        if (s.result != null) {
            List<Var> vs = new ArrayList<>();
            for (Var v : c.own) {
                if (v.set && v.type.text.equals(s.result.text) && !a.contains(v.base)) {
                    vs.add(v);
                }
            }
            if (vs.isEmpty()) {
                return r;
            }
            text = use(c, pick(vs)) + " = " + text;
        } else if (s.aborts && chance(0.93)) {
            String l = fresh("LA");
            r.add(text + " ABORT " + l + ";");
            r.addAll(statements(c.inner(false), 1));
            r.add(l + ": ;");
            return r;
        }
        r.add(text + ";");
        return r;
    }

    // ---------------------------------------------------------------- formulas

    private List<Var> visible(Ctx c) {
        List<Var> r = new ArrayList<>(c.own);
        r.addAll(c.shared);
        return r;
    }

    private String use(Ctx c, Var v) {
        if (v.dims.isEmpty()) {
            return v.text;
        }
        List<String> ix = new ArrayList<>();
        // an index of a constant table must have exactly the type of the dimension
        v.dims.forEach(d -> ix.add(v.base.startsWith("KT") && d.status == null
                ? Integer.toString(between(d.lo, d.hi)) : index(c, d)));
        return v.text.replace("#", String.join(", ", ix));
    }

    private String index(Ctx c, Dim d) {
        if (d.status != null) {
            return d.status.values.get(between(d.lo, d.hi));
        }
        if (d.star != null) {
            return indexes >= 3 || chance(0.4) ? "0" : "ABS(" + integer(c, 1).t + ") MOD " + d.star;
        }
        for (Letter l : c.letters) {
            if (l.lo >= d.lo && l.hi <= d.hi && chance(0.6)) {
                return String.valueOf(l.c);
            }
        }
        if (indexes >= 3 || chance(0.6)) {
            return Integer.toString(between(d.lo, d.hi));
        }
        indexes++;
        String x = "ABS(" + integer(c, 1).t + ") MOD " + (d.hi - d.lo + 1) + " + " + num(d.lo);
        indexes--;
        return x;
    }

    /** A variable or constant of a class of types, or null. */
    private Var some(Ctx c, String kinds, String exact) {
        List<Var> r = new ArrayList<>();
        List<Var> all = visible(c);
        all.addAll(constants);
        for (Var v : all) {
            if (kinds.indexOf(v.type.k) >= 0 && (exact == null || v.type.text.equals(exact))) {
                r.add(v);
            }
        }
        return r.isEmpty() ? null : pick(r);
    }

    /** A call of a function without effects whose result has this type, or null. */
    private String function(Ctx c, String kinds, String exact, int depth) {
        List<Sub> r = new ArrayList<>();
        if (c.loops > 1 || depth < 0 || indexes >= 3) {
            return null;
        }
        for (Sub s : callable(c, true)) {
            if (kinds.indexOf(s.result.k) >= 0 && (exact == null || s.result.text.equals(exact))) {
                r.add(s);
            }
        }
        if (r.isEmpty()) {
            return null;
        }
        Sub s = pick(r);
        String a = arguments(c, s, depth - 1);
        return a == null ? null : s.name + a;
    }

    private E atom(Ctx c, int depth) {
        double p = rnd.nextDouble();
        if (p < 0.15) {
            String f = function(c, "SU", null, depth);
            if (f != null) {
                return new E(f, -99, 99);
            }
        }
        if (p < 0.25 && !c.letters.isEmpty()) {
            Letter l = pick(c.letters);
            return new E(String.valueOf(l.c), l.lo, l.hi);
        }
        if (p < 0.35) {
            Var v = some(c, "SUFABCV", null);
            if (v != null && v.dims.isEmpty()) {
                String f = pick(List.of("BITSIZE", "BYTESIZE", "WORDSIZE"));
                return new E("(" + f + "(" + v.text + ") MOD 100)", 0, 99);
            }
        }
        if (p < 0.42 && !c.ownTables.isEmpty()) {
            Tab t = pick(c.ownTables);
            if (chance(0.2) && t.dims.get(0).star == null) {
                return new E("(" + pick(List.of("BITSIZE", "BYTESIZE", "WORDSIZE")) + "(" + t.name + ") MOD 100)", 0, 99);
            }
            int d = between(0, t.dims.size() - 1);
            if (t.dims.get(d).status == null) {
                return new E("(" + pick(List.of("LBOUND", "UBOUND")) + "(" + t.name + ", " + d + "))", -1, 6);
            }
            return new E("(NWDSEN(" + t.name + ") MOD 100)", 0, 99);
        }
        if (p < 0.50) {
            Var v = some(c, "FAB", null);
            if (v != null) {
                String x = use(c, v);
                return v.type.k == 'B' ? new E("(* U 15 *)((* B 6 *)(" + x + "))", 0, 63)
                        : new E("((* S 15 *)(" + x + ") MOD 100)", -99, 99);
            }
        }
        if (p < 0.54 && hasDefines()) {
            return new E(pick(List.of("DWRAP(" + between(-99, 99) + ")", "DTEN", "DSUM(DTEN, " + between(0, 9) + ")")),
                    -9, 19);
        }
        if (p < 0.85) {
            Var v = some(c, "SU", null);
            if (v != null) {
                boolean wide = v.base.startsWith("OV") || v.base.startsWith("BL") && v.base.endsWith("X");
                String x = "(" + use(c, v) + ")";
                return wide ? new E("(" + x + " MOD 100)", -99, 99) : new E(x, v.type.k == 'U' ? 0 : -99, 99);
            }
        }
        int k = between(-99, 99);
        return new E(num(k), k, k);
    }

    private E integer(Ctx c, int depth) {
        if (depth <= 0 || chance(0.3)) {
            return atom(c, depth);
        }
        E a = integer(c, depth - 1);
        E b = integer(c, depth - 1);
        int k = rnd.nextInt(6);
        long m = (long) Math.max(Math.abs(a.lo), Math.abs(a.hi)) * Math.max(Math.abs(b.lo), Math.abs(b.hi));
        if (k == 0 && m <= LIMIT) {
            return new E("(" + a.t + " * " + b.t + ")", (int) -m, (int) m);
        }
        if (k == 1) {
            int d = between(2, 9);
            return new E("(" + a.t + " / " + d + ")", a.lo < 0 ? a.lo / d : 0, a.hi > 0 ? a.hi / d : 0);
        }
        if (k == 2) {
            return new E("SGN(" + a.t + ")", -1, 1);
        }
        if (a.hi + b.hi > LIMIT || a.lo + b.lo < -LIMIT || a.hi - b.lo > LIMIT || a.lo - b.hi < -LIMIT) {
            return a;
        }
        return k == 3 ? new E("(" + a.t + " - " + b.t + ")", a.lo - b.hi, a.hi - b.lo)
                : new E("(" + a.t + " + " + b.t + ")", a.lo + b.lo, a.hi + b.hi);
    }

    private String fit(E e, int lo) {
        if (e.lo >= lo && e.hi <= 99) {
            return e.t;
        }
        return lo < 0 || e.lo >= 0 ? "(" + e.t + " MOD 100)" : "(ABS(" + e.t + ") MOD 100)";
    }

    /** A formula that may be assigned to a variable of this type. */
    private String value(Ctx c, T t, int depth) {
        if (chance(0.15)) {
            return t.k == 'P' ? "NULL" : literal(t);
        }
        if (chance(0.25)) {
            String f = function(c, String.valueOf(t.k), t.text, depth);
            if (f != null) {
                return f;
            }
        }
        Var v = some(c, String.valueOf(t.k), t.k == 'B' || t.k == 'C' ? null : t.text);
        String x = v == null || v.base.startsWith("OV") ? null : "(" + use(c, v) + ")";
        if (t.integer()) {
            return fit(integer(c, depth), t.k == 'U' ? 0 : -99);
        }
        switch (t.k) {
            case 'F': {
                String p = "(* " + (t.n == 0 ? "F" : "F 20") + " *)(";
                String i = fit(integer(c, depth - 1), -99);
                String g = "(* F *)(" + i + ")";
                Var w = some(c, "FA", null);
                String y = w == null ? g : "(* F *)(" + use(c, w) + ")";
                return switch (rnd.nextInt(6)) {
                    case 0 -> p + g + " / " + between(2, 9) + ".0)";
                    case 1 -> p + y + " * 0.5 - " + g + " * 0.25)";
                    case 2 -> p + "(ABS(" + y + ") + 1.0) ** 0.5)";
                    case 3 -> p + "(" + y + " / 100.0) ** 2)";
                    case 4 -> p + "-" + y + ")";
                    default -> x == null ? p + y + ")" : x;
                };
            }
            case 'A': {
                String p = "(* " + t.text + " *)(";
                String i = "(* A 7,6 *)(" + fit(integer(c, depth - 1), -99) + " MOD 30)";
                Var w = some(c, "A", null);
                String y = w == null ? i : "(" + use(c, w) + ")";
                return switch (rnd.nextInt(7)) {
                    case 6 -> p + "(* A,Z 5,3 *)(" + y + " / 4))";
                    case 0 -> p + y + " / 4 + " + i + ")";
                    case 1 -> p + y + " / " + between(2, 7) + ")";
                    case 2 -> p + "ABS(" + y + ") / 2)";
                    case 3 -> p + "(" + y + " / 64) * " + between(2, 9) + ")";
                    case 4 -> p + between(2, 9) + " * (" + y + " / 64))";
                    default -> x == null ? i : x;
                };
            }
            case 'B': {
                if (t.n == 1 && chance(0.6)) {
                    return "(" + condition(c, depth - 1) + ")";
                }
                Var w = some(c, "FACVSU", null);
                String y = x == null ? literal(t) : x;
                return switch (rnd.nextInt(6)) {
                    case 0 -> "(" + y + " " + pick(List.of("AND", "OR", "XOR", "EQV")) + " " + literal(t) + ")";
                    case 1 -> "(NOT " + y + ")";
                    case 2 -> w == null || w.type.k == 'F' ? y : "(* B " + t.n + " *)(" + use(c, w) + ")";
                    case 3 -> w == null || w.type.k == 'F' || w.text.contains("(") || w.base.startsWith("K") ? y
                            : "(* B " + t.n + " *)(REP(" + use(c, w) + "))";
                    case 4 -> pick(List.of("SHIFTL", "SHIFTR")) + "(" + y + ", 1)";
                    default -> y;
                };
            }
            case 'C': {
                if (x == null) {
                    return literal(t);
                }
                int at = between(0, v.type.n - 1);
                int n = between(1, v.type.n - at);
                return switch (rnd.nextInt(4)) {
                    case 0 -> "BYTE(" + use(c, v) + ", " + at + ", " + n + ")";
                    case 1 -> "(* C " + between(1, 9) + " *)(" + x + ")";
                    case 2 -> v.type.n > 8 ? x : "(* C " + v.type.n + " *)((* B " + 8 * v.type.n + " *)(" + x + "))";
                    default -> x;
                };
            }
            case 'V': {
                StatusType s = statuses.get(t.n);
                if (s.plain && chance(0.4)) {
                    return pick(List.of("FIRST(" + s.name + ")", "LAST(" + s.name + ")",
                            "NEXT(" + s.name + "(" + s.values.get(0) + "), 1)", "NEXT(LAST(" + s.name + "), -1)"))
                            .replace(s.name + "(" + s.values.get(0) + ")", "FIRST(" + s.name + ")");
                }
                return x == null ? literal(t) : x;
            }
            default:
                return switch (rnd.nextInt(4)) {
                    case 0 -> "LOC(RTAB(" + index(c, Dim.of(1, 4)) + "))";
                    case 1 -> "NEXT(LOC(RTAB(1)), " + between(0, 3) + " * NWDSEN(RTAB))";
                    case 2 -> "RNEXT @ (LOC(RTAB(" + index(c, Dim.of(1, 4)) + ")))";
                    default -> x == null ? "NULL" : x;
                };
        }
    }

    private String condition(Ctx c, int depth) {
        String eq = pick(List.of("=", "<>"));
        String any = pick(List.of("=", "<>", "<", ">", "<=", ">="));
        if (depth > 0 && chance(0.2)) {
            return "(" + condition(c, depth - 1) + ") " + pick(List.of("AND", "OR", "XOR", "EQV")) + " ("
                    + condition(c, depth - 1) + ")";
        }
        Var v = some(c, pick(List.of("A", "B", "C", "V", "P", "F", "S")), null);
        if (v == null || v.type.k == 'S') {
            return integer(c, depth).t + " " + any + " " + integer(c, depth).t;
        }
        String x = use(c, v);
        return switch (v.type.k) {
            case 'B' -> v.type.n == 1 && chance(0.5) ? x : "(" + x + ") " + eq + " " + literal(v.type);
            case 'P' -> x + " " + eq + " " + (chance(0.4) ? "NULL" : value(c, pointer, depth));
            case 'V' -> x + " " + any + " " + pick(statuses.get(v.type.n).values);
            case 'F' -> "(* F *)(" + x + ") " + any + " (* F *)(" + value(c, v.type, 1) + ")";
            case 'A' -> "(* A 7,6 *)(" + x + ") " + any + " (* A 7,6 *)(" + value(c, v.type, 1) + ")";
            default -> x + " " + any + " " + value(c, v.type, 1);
        };
    }

    // ---------------------------------------------------------------- statements

    private List<String> statements(Ctx c, int n) {
        List<String> r = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            List<String> s = statement(c);
            if (chance(0.04) && !s.isEmpty() && !s.get(0).startsWith("L")) {
                s.set(0, fresh("LS") + ": " + s.get(0));
            }
            r.addAll(s);
        }
        return r;
    }

    private List<String> body(Ctx c, boolean loop) {
        Ctx d = c.inner(loop);
        List<String> r = new ArrayList<>();
        if (chance(0.3)) {
            String a = assignment(d);
            r.add(a);
            return r;
        }
        r.add("BEGIN");
        r.addAll(statements(d, between(1, 3)));
        r.add(chance(0.1) ? fresh("LE") + ": END" : "END");
        return r;
    }

    private List<String> statement(Ctx c) {
        budget--;
        boolean nest = c.depth < 3 && (budget > 0 || c.sub != null);
        List<String> r = new ArrayList<>();
        int k = rnd.nextInt(100);
        if (k >= 40 && k < 52 && nest) {
            r.add((chance(0.1) ? fresh("LB") + ": " : "") + "IF " + condition(c, 1) + ";");
            r.addAll(body(c, false));
            if (chance(0.5)) {
                r.add("ELSE");
                r.addAll(body(c, false));
            }
        } else if (k >= 52 && k < 66 && nest && c.letters.size() < 3) {
            return loop(c);
        } else if (k >= 66 && k < 72 && nest) {
            return cases(c);
        } else if (k >= 72 && k < 84 && (c.sub == null || !c.sub.pure) && c.loops < 2) {
            List<Sub> s = callable(c, false);
            if (!s.isEmpty()) {
                return call(c, pick(s));
            }
        } else if (k >= 84 && k < 88 && c.ownTables.size() > 1) {
            Tab a = pick(c.ownTables);
            for (Tab b : c.ownTables) {
                if (a.set && a != b && a.entry.text.equals(b.entry.text) && a.shape.equals(b.shape)
                        && dimText(a.dims).equals(dimText(b.dims)) && a.dims.get(0).star == null) {
                    r.add(a.name + " = " + b.name + ";");
                    return r;
                }
            }
        } else if (k >= 88 && k < 91 && c.sub == null && blocks) {
            r.add(pick(List.of("BTWO = BONE;", "BONE = BTWO;", "PBL = (* P SHAPE *)(LOC(BONE));\nBNUM @ PBL = "
                    + fit(integer(c, 1), -99) + ";", "PBL = (* P SHAPE *)(LOC(BTWO));")));
            if (r.get(0).startsWith("PBL")) {
                // the variables reached with PBL belong to BTRE
                r.set(0, r.get(0) + "\nPBL = (* P SHAPE *)(LOC(BTRE));");
            }
            return new ArrayList<>(List.of(r.get(0).split("\n")));
        } else if (k >= 91 && k < 94 && c.sub != null && nest) {
            r.add("IF " + condition(c, 1) + ";");
            r.add("RETURN;");
            return r;
        } else if (k >= 91 && c.sub == null && !special.isEmpty()) {
            return new ArrayList<>(List.of(pick(special).get().split("\n")));
        } else if (k >= 94 && c.sub != null && !c.sub.pure) {
            for (Formal f : c.sub.formals) {
                if (f.what == 'P') {
                    r.add(f.name + "(" + fit(integer(c, 1), -99) + ");");
                    return r;
                }
            }
        }
        if (r.isEmpty()) {
            r.add((chance(0.05) ? fresh("LB") + ": " : "") + assignment(c));
        }
        return r;
    }

    private String assignment(Ctx c) {
        List<Var> r = new ArrayList<>();
        for (Var v : visible(c)) {
            // a pure function sets its own data only
            if (v.set && (c.sub == null || !c.sub.pure || local(c, v))) {
                r.add(v);
            }
        }
        if (r.isEmpty()) {
            return ";";
        }
        Var v = pick(r);
        T t = v.type;
        String x = use(c, v);
        if (t.k == 'C' && chance(0.4)) {
            int at = between(0, t.n - 1);
            return "BYTE(" + x + ", " + at + ", " + between(1, t.n - at) + ") = " + value(c, t, 1) + ";";
        }
        if (t.k == 'B' && t.n > 1 && chance(0.4)) {
            int at = between(0, t.n - 1);
            return "BIT(" + x + ", " + at + ", " + between(1, t.n - at) + ") = " + value(c, t, 1) + ";";
        }
        if (chance(0.15)) {
            for (Var w : r) {
                if (w != v && w.type.text.equals(t.text) && !w.base.equals(v.base)) {
                    return x + ", " + use(c, w) + " = " + value(c, t, 2) + ";";
                }
            }
        }
        return x + " = " + value(c, t, 2) + ";";
    }

    private static boolean local(Ctx c, Var v) {
        for (Ctx u = c.up; u != null; u = u.up) {
            if (u.shared.contains(v) || u.own.contains(v)) {
                return false;
            }
        }
        return true;
    }

    private List<String> loop(Ctx c) {
        List<String> r = new ArrayList<>();
        char l = "IJK".charAt(c.letters.size());
        int lo = between(-1, 2);
        int hi = lo + between(0, 3);
        Ctx d = c.inner(true);
        switch (rnd.nextInt(5)) {
            case 0 -> {
                // no while-phrase: an EXIT leaves the loop
                d.letters.add(new Letter(l, lo, hi + 1));
                r.add("FOR " + l + " : " + num(lo) + (chance(0.5) ? " BY 1;" : " THEN " + l + " + 1;"));
                r.add("BEGIN");
                r.addAll(statements(d, between(1, 2)));
                r.add("IF " + l + " > " + num(hi) + ";");
                r.add("EXIT;");
                r.add("END");
            }
            case 1 -> {
                StatusType s = statuses.get(0);
                r.add("FOR " + l + " : FIRST(" + s.name + ") THEN NEXT(" + l + ", 1) WHILE " + l + " < LAST(" + s.name
                        + ");");
                r.add("BEGIN");
                // the letter is a status value, not an index, and is not used by inner statements
                r.addAll(show(new T('V', 0, s.name), String.valueOf(l)).subList(0, c.sub != null && c.sub.pure ? 0 : 2));
                r.add(assignment(d));
                r.add("END");
            }
            case 2 -> {
                String w = null;
                for (Var v : c.own) {
                    if (v.set && v.type.text.equals("S 15") && v.dims.isEmpty() && !v.text.contains("@")
                            && (c.sub == null || !c.sub.pure || local(c, v))) {
                        w = v.text;
                    }
                }
                if (w == null || c.loops > 0) {
                    r.add(assignment(c));
                    return r;
                }
                // the statements of the loop must leave its control item alone
                r.add("FOR " + w + " : " + num(lo) + " BY 1 WHILE " + w + " <= " + num(hi) + ";");
                String a = assignment(d);
                r.add(a.contains(w) ? ";" : a);
            }
            default -> {
                d.letters.add(new Letter(l, lo, hi));
                r.add("FOR " + l + " : " + num(lo) + " BY 1 WHILE " + l + " <= " + num(hi) + ";");
                r.add("BEGIN");
                r.addAll(statements(d, between(1, 3)));
                r.add("END");
            }
        }
        return r;
    }

    private List<String> cases(Ctx c) {
        List<String> r = new ArrayList<>();
        Var v = some(c, pick(List.of("V", "B", "C")), null);
        if (v == null) {
            r.add(assignment(c));
            return r;
        }
        r.add("CASE " + use(c, v) + ";");
        r.add("BEGIN");
        List<String> values = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            String x = v.type.k == 'V' ? pick(statuses.get(v.type.n).values) : literal(v.type);
            String key = v.type.k == 'C' ? x.replace("'", "").stripTrailing() : x;
            if (v.type.k == 'B') {
                key = Integer.toString(x.equals("TRUE") ? 1 : x.equals("FALSE") ? 0
                        : Integer.parseInt(x.substring(3, x.length() - 1), 16));
            }
            if (!values.contains(key)) {
                values.add(key);
                r.add("(" + x + "):");
                r.addAll(body(c, false));
                if (chance(0.2)) {
                    r.add("FALLTHRU");
                }
            }
        }
        r.add("(DEFAULT):");
        r.addAll(body(c, false));
        r.add("END");
        return r;
    }
}
