package org.j73.fuzz;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Random J73 programs that print a trace of what they do: a test of the bytecode compiler against
 * the interpreter. A program is generated from a seed and covers, as its features are drawn:
 *
 * <ul>
 *   <li>control flow: IF and ELSE, FOR with steps of 1, -1 and 2 and with THEN, WHILE, CASE with
 *       ranges, DEFAULT and FALLTHRU, EXIT, RETURN and GOTO forward, also out of loops;
 *   <li>procedures and functions with inputs and outputs of every binding (value, value-result,
 *       BYVAL, BYREF and BYRES), tables as parameters (also with a * dimension), statement names
 *       and functions as parameters, REC procedures, nested procedures that use the data of the
 *       procedure around them, STATIC data in procedures, and formal items with storage of their
 *       own that LOC or REP is applied to, which then live in storage;
 *   <li>data: signed and unsigned items, one- and two-dimensional tables, a table of several
 *       items, whole-table and entry assignment, characters with BYTE, bit strings with BIT, the
 *       logical operators and the shift functions, floating values of two precisions, fixed
 *       values, status values, overlays and pointers (a linked list and a pointer to items).
 * </ul>
 *
 * <p>Every program terminates and stays inside the ranges of its types: loops count to small
 * bounds, recursion has a depth that decreases, and every procedure spends one unit of a global
 * fuel. Integer values are kept within -99..99 (assignments are reduced MOD 100), every formula
 * is built with the bounds of its value known, so that no intermediate value leaves S 15, and
 * indexes are reduced into the bounds of their table. A function call is a statement of its own
 * (an assignment of its result), so that the order of evaluation does not matter.
 *
 * <p>The program is kept as a tree of {@link Node}s: the reducer removes nodes and renders the
 * text again.
 */
public final class ProgramGen {

    /** A part of the program text; a construct has parts, some of which may be removed. */
    public static final class Node {
        final String open;
        final List<Node> kids;
        final String close;
        /** What a construct renders when none of its parts is left, or null to render nothing. */
        final String empty;
        final int indent;
        final boolean removable;
        boolean removed;

        Node(String open, List<Node> kids, String close, String empty, int indent, boolean removable) {
            this.open = open;
            this.kids = kids;
            this.close = close;
            this.empty = empty;
            this.indent = indent;
            this.removable = removable;
        }

        boolean live() {
            if (removed) {
                return false;
            }
            if (kids == null || empty != null) {
                return true;
            }
            for (Node k : kids) {
                if (k.live()) {
                    return true;
                }
            }
            return false;
        }
    }

    /** A generated program: its tree, and the parts the reducer may remove, in pre-order. */
    public static final class Program {
        final Node root;
        final List<Node> removables = new ArrayList<>();

        Program(Node root) {
            this.root = root;
            collect(root);
        }

        private void collect(Node n) {
            if (n.removable) {
                removables.add(n);
            }
            if (n.kids != null) {
                n.kids.forEach(this::collect);
            }
        }

        public List<Node> removables() {
            return removables;
        }

        public String text() {
            StringBuilder sb = new StringBuilder();
            render(root, 0, sb);
            return sb.toString();
        }

        private static void render(Node n, int ind, StringBuilder sb) {
            if (!n.live()) {
                return;
            }
            if (n.kids == null) {
                emit(n.open, ind, sb);
                return;
            }
            boolean any = false;
            for (Node k : n.kids) {
                any |= k.live();
            }
            if (!any) {
                emit(n.empty, ind, sb);
                return;
            }
            if (n.open != null) {
                emit(n.open, ind, sb);
            }
            for (Node k : n.kids) {
                render(k, ind + n.indent, sb);
            }
            if (n.close != null) {
                emit(n.close, ind, sb);
            }
        }

        private static void emit(String text, int ind, StringBuilder sb) {
            for (String l : text.split("\n", -1)) {
                sb.append(" ".repeat(ind)).append(l).append('\n');
            }
        }
    }

    private static Node line(String text) {
        return new Node(text, null, null, null, 0, true);
    }

    private static Node fixed(String text) {
        return new Node(text, null, null, null, 0, false);
    }

    private static Node block(List<Node> kids) {
        return new Node("BEGIN", kids, "END", ";", 2, false);
    }

    private static Node seq(List<Node> kids, boolean removable) {
        return new Node(null, kids, null, null, 0, removable);
    }

    private static Node ctl(String head, Node body, boolean removable) {
        return new Node(head, List.of(body), null, null, 2, removable);
    }

    // ---------------------------------------------------------------- values with known bounds

    /** The bound every intermediate integer value stays within (S 15 holds -32767..32767). */
    private static final int LIMIT = 32000;

    /** An integer formula and the bounds of its value. */
    private record E(String t, int lo, int hi) {
        int mag() {
            return Math.max(Math.abs(lo), Math.abs(hi));
        }
    }

    /** An integer variable: a name (or a reference such as {@code @ ZPI}) and its bounds. */
    private record IVar(String name, int lo, int hi, boolean assign) {
        boolean signed() {
            return lo < 0;
        }
    }

    /** A one-dimensional table of S 15 with a single item: (lo:lo+n-1), or a * dimension. */
    private record TVar(String name, int lo, int n, boolean assign, boolean star) {}

    /** A control letter of a FOR loop and the bounds of its values. */
    private record Letter(char c, int lo, int hi) {}

    private enum FK { ITEM, TABLE, LABEL, PROC, DEPTH }

    private record Formal(String name, FK kind, String bind, boolean output, boolean star) {
        String decl() {
            return switch (kind) {
                case ITEM, DEPTH -> "ITEM " + name + " S 15;";
                case TABLE -> "TABLE " + name + (star ? " (*)" : " (0:4)") + " S 15;";
                case LABEL -> "LABEL " + name + ";";
                case PROC -> "PROC " + name + " (" + name + "A) S 15;\n  ITEM " + name + "A S 15;";
            };
        }

        String inList() {
            return bind.isEmpty() ? name : bind + " " + name;
        }
    }

    private static final class Proc {
        final String name;
        final int order;
        final Proc parent;
        final int sub;
        boolean func;
        boolean rec;
        /** A nested procedure that calls nothing, so that it may be passed as a parameter. */
        boolean leaf;
        final List<Formal> ins = new ArrayList<>();
        final List<Formal> outs = new ArrayList<>();
        final List<Proc> nested = new ArrayList<>();

        Proc(String name, int order, Proc parent, int sub) {
            this.name = name;
            this.order = order;
            this.parent = parent;
            this.sub = sub;
        }

        boolean unary() {
            // the heading of the formal parameter it may be passed to, with the same binding (3.0)
            return func && !rec && outs.isEmpty() && ins.size() == 1 && ins.get(0).kind == FK.ITEM
                    && ins.get(0).bind.isEmpty();
        }

        String heading() {
            StringBuilder sb = new StringBuilder("PROC ").append(name);
            if (rec) {
                sb.append(" REC");
            }
            if (!ins.isEmpty() || !outs.isEmpty()) {
                sb.append(" (");
                List<String> in = new ArrayList<>();
                ins.forEach(f -> in.add(f.inList()));
                List<String> out = new ArrayList<>();
                outs.forEach(f -> out.add(f.inList()));
                sb.append(String.join(", ", in));
                if (!out.isEmpty()) {
                    sb.append(in.isEmpty() ? ": " : " : ").append(String.join(", ", out));
                }
                sb.append(')');
            }
            if (func) {
                sb.append(" S 15");
            }
            return sb.append(';').toString();
        }
    }

    /** The data of one body: the main program's (the globals) or a procedure's. */
    private static final class Scope {
        final Scope up;
        final Proc proc;
        /** Items that procedures inside the body may use directly; never actual parameters. */
        final List<IVar> ints = new ArrayList<>();
        /** Items of this body alone, which it may pass as actual parameters. */
        final List<IVar> own = new ArrayList<>();
        /** Tables of this body alone. */
        final List<TVar> tables = new ArrayList<>();
        final List<Node> decls = new ArrayList<>();
        final String prefix;
        int counters;

        Scope(Scope up, Proc proc, String prefix) {
            this.up = up;
            this.proc = proc;
            this.prefix = prefix;
        }

        String counter() {
            String name = prefix + "W" + (++counters);
            decls.add(fixed("ITEM " + name + " S 15;"));
            return name;
        }
    }

    /** Where a statement is generated. */
    private record Ctx(Scope scope, int depth, List<Letter> letters, boolean inLoop, List<String> labels) {
        Ctx deeper(boolean loop) {
            return new Ctx(scope, depth + 1, letters, inLoop || loop, labels);
        }

        Ctx with(Letter l) {
            List<Letter> ls = new ArrayList<>(letters);
            ls.add(l);
            return new Ctx(scope, depth + 1, ls, true, labels);
        }

        Ctx withLabels(List<String> ls) {
            return new Ctx(scope, depth, letters, inLoop, ls);
        }
    }

    // ---------------------------------------------------------------- generator state

    private final Random rnd;
    /**
     * The choices of formal parameters in storage, drawn from a generator of their own so that
     * the other choices, and so the programs without this feature, stay as they were.
     */
    private final Random storeRnd;
    private final boolean fTables;
    private final boolean fTable2;
    private final boolean fMulti;
    private final boolean fProcs;
    private final boolean fNested;
    private final boolean fRec;
    private final boolean fLabels;
    private final boolean fProcParams;
    private final boolean fOverlay;
    private final boolean fPointers;
    private final boolean fChars;
    private final boolean fBits;
    private final boolean fFloats;
    private final boolean fFixed;
    private final boolean fStatus;
    private final boolean fStorage;
    private final List<Proc> procs = new ArrayList<>();
    private int labels;
    private int budget;
    private Scope globals;

    private static final String LETTERS = "IJKLMN";
    private static final String CHARS = "ABCDEFGH";
    private static final String[] COLORS = {"RED", "GRN", "BLU", "YEL"};

    private ProgramGen(long seed) {
        rnd = new Random(seed);
        fTables = chance(0.85);
        fTable2 = chance(0.5);
        fMulti = chance(0.5);
        fProcs = chance(0.9);
        fNested = fProcs && chance(0.5);
        fRec = fProcs && chance(0.5);
        fLabels = fProcs && chance(0.4);
        fProcParams = fProcs && chance(0.4);
        fOverlay = chance(0.3);
        fPointers = chance(0.4);
        fChars = chance(0.5);
        fBits = chance(0.5);
        fFloats = chance(0.4);
        fFixed = chance(0.4);
        fStatus = chance(0.4);
        storeRnd = new Random(seed * 0x9E3779B97F4A7C15L + 0x632BE59BD9B4E019L);
        fStorage = storeRnd.nextDouble() < 0.5;
    }

    /** The program of a seed. */
    public static Program generate(long seed) {
        return new ProgramGen(seed).program();
    }

    private boolean chance(double p) {
        return rnd.nextDouble() < p;
    }

    private int between(int lo, int hi) {
        return lo + rnd.nextInt(hi - lo + 1);
    }

    private <T> T pick(List<T> xs) {
        return xs.get(rnd.nextInt(xs.size()));
    }

    private static String num(int v) {
        return v < 0 ? "(" + v + ")" : Integer.toString(v);
    }

    // ---------------------------------------------------------------- the program

    private Program program() {
        globals = new Scope(null, null, "ZM");
        List<Node> init = new ArrayList<>();
        List<Node> dump = new ArrayList<>();
        declareGlobals(init, dump);
        budget = between(90, 220);
        if (fProcs) {
            int n = between(2, 5);
            for (int i = 1; i <= n; i++) {
                procs.add(signature(new Proc("ZP" + i, i, null, 0), i == n));
            }
        }
        List<Node> body = new ArrayList<>();
        Ctx main = new Ctx(globals, 0, List.of(), false, List.of());
        int phases = between(2, 4);
        for (int p = 0; p < phases; p++) {
            body.addAll(stmts(main, between(3, 7)));
            for (Proc q : procs) {
                if (chance(0.7)) {
                    Node call = callOf(main, q);
                    if (call != null) {
                        body.add(call);
                    }
                }
            }
            body.add(line("ZDUMP;"));
        }
        List<Node> defs = new ArrayList<>();
        for (Proc p : procs) {
            defs.add(definition(p, globals));
        }
        List<Node> top = new ArrayList<>();
        top.add(fixed("START !COMPOOL ('J73IO');"));
        top.add(fixed("PROGRAM ZFUZZ;"));
        List<Node> main2 = new ArrayList<>(globals.decls);
        main2.addAll(init);
        main2.addAll(body);
        if (chance(0.25)) {
            main2.add(finale());
        }
        main2.add(fixed("ZDUMP;"));
        main2.addAll(defs);
        main2.add(dumpProc(dump));
        top.add(new Node("BEGIN", main2, "END", null, 2, false));
        top.add(fixed("TERM"));
        return new Program(new Node(null, top, null, null, 0, false));
    }

    private void declareGlobals(List<Node> init, List<Node> dump) {
        List<Node> d = globals.decls;
        d.add(fixed("ITEM ZFUEL S 15 = " + between(120, 260) + ";"));
        d.add(fixed("ITEM ZDN S 15 = 0;"));
        int ng = between(2, 5);
        StringBuilder ints = new StringBuilder("PUTI(SYSOUT, ZDN, 3); PUTI(SYSOUT, ZFUEL, 5);");
        for (int i = 1; i <= ng; i++) {
            String n = "ZG" + i;
            d.add(fixed("ITEM " + n + " S 15 = " + between(-99, 99) + ";"));
            globals.ints.add(new IVar(n, -99, 99, true));
            ints.append(" PUTI(SYSOUT, ").append(n).append(", 4);");
        }
        int nh = between(1, 3);
        for (int i = 1; i <= nh; i++) {
            String n = "ZH" + i;
            d.add(fixed("ITEM " + n + " S 15 = " + between(-99, 99) + ";"));
            globals.own.add(new IVar(n, -99, 99, true));
            ints.append(" PUTI(SYSOUT, ").append(n).append(", 4);");
        }
        int nu = between(0, 2);
        for (int i = 1; i <= nu; i++) {
            String n = "ZU" + i;
            d.add(fixed("ITEM " + n + " U 8 = " + between(0, 99) + ";"));
            globals.ints.add(new IVar(n, 0, 99, true));
            ints.append(" PUTI(SYSOUT, ").append(n).append(", 4);");
        }
        dump.add(fixed(ints + " ENDREC(SYSOUT);"));
        if (fTables) {
            d.add(fixed("TABLE ZT1 (0:4) S 15 = " + presets(5) + ";"));
            globals.tables.add(new TVar("ZT1", 0, 5, true, false));
            dump.add(fixed(tableDump("ZT1", 0, 4)));
            if (chance(0.6)) {
                d.add(fixed("TABLE ZT5 (0:4) S 15 = " + presets(5) + ";"));
                globals.tables.add(new TVar("ZT5", 0, 5, true, false));
                dump.add(fixed(tableDump("ZT5", 0, 4)));
            }
            d.add(fixed("TABLE ZT4 (1:7) S 15 = " + presets(7) + ";"));
            globals.tables.add(new TVar("ZT4", 1, 7, true, false));
            dump.add(fixed(tableDump("ZT4", 1, 7)));
        }
        if (fTable2) {
            d.add(fixed("TABLE ZT2 (1:3, 0:2) S 15 = " + presets(9) + ";"));
            dump.add(fixed("FOR I : 1 BY 1 WHILE I <= 3;\n  FOR J : 0 BY 1 WHILE J <= 2;\n"
                    + "    PUTI(SYSOUT, ZT2(I, J), 4);\nENDREC(SYSOUT);"));
        }
        if (fMulti) {
            d.add(fixed("TABLE ZT3 (0:3);\n  BEGIN\n  ITEM ZTA S 15 = " + presets(4)
                    + ";\n  ITEM ZTB U 8 = " + between(0, 99) + ", " + between(0, 99) + ", " + between(0, 99)
                    + ", " + between(0, 99) + ";\n  END"));
            dump.add(fixed("FOR I : 0 BY 1 WHILE I <= 3;\n  BEGIN\n  PUTI(SYSOUT, ZTA(I), 4);"
                    + " PUTI(SYSOUT, ZTB(I), 3);\n  END\nENDREC(SYSOUT);"));
        }
        if (fChars) {
            d.add(fixed("ITEM ZC1 C 6 = '" + word(6) + "';"));
            d.add(fixed("ITEM ZC2 C 6 = '" + word(6) + "';"));
            dump.add(fixed("PUTA(SYSOUT, ZC1, 0); PUTX(SYSOUT, 1); PUTA(SYSOUT, ZC2, 0); ENDREC(SYSOUT);"));
        }
        if (fBits) {
            d.add(fixed("ITEM ZB1 B 8 = 4B'" + hex() + "';"));
            d.add(fixed("ITEM ZB2 B 8 = 4B'" + hex() + "';"));
            dump.add(fixed("PUTB(SYSOUT, ZB1, 4, 2); PUTX(SYSOUT, 1); PUTB(SYSOUT, ZB2, 1, 8); ENDREC(SYSOUT);"));
        }
        if (fFloats) {
            d.add(fixed("ITEM ZR1 F = " + between(-50, 50) + ".25;"));
            d.add(fixed("ITEM ZR2 F 30 = " + between(-50, 50) + ".5;"));
            dump.add(fixed("PUTF(SYSOUT, ZR1, 14, 4); PUTE(SYSOUT, ZR2, 18, 8); ENDREC(SYSOUT);"));
        }
        if (fFixed) {
            d.add(fixed("ITEM ZX1 A 7,6 = " + between(-60, 60) + ".5;"));
            d.add(fixed("ITEM ZX2 A,R 7,6 = " + between(-60, 60) + ".25;"));
            dump.add(fixed("PUTF(SYSOUT, (* F 30 *)(ZX1), 14, 5); PUTF(SYSOUT, (* F 30 *)(ZX2), 14, 5);"
                    + " ENDREC(SYSOUT);"));
            // items of a dense table hold fewer fraction bits than values of their type have
            d.add(fixed("TABLE ZXT (0:3) D;\n  BEGIN\n  ITEM ZXA A,R 7,6;\n  ITEM ZXB A 7,6;\n  END"));
            for (int i = 0; i < 4; i++) {
                dump.add(fixed("PUTF(SYSOUT, (* F 30 *)(ZXA(" + i + ")), 14, 5); PUTF(SYSOUT, (* F 30 *)(ZXB(" + i
                        + ")), 14, 5); ENDREC(SYSOUT);"));
            }
        }
        if (fStatus) {
            d.add(fixed("TYPE ZCOL STATUS (V(RED), V(GRN), V(BLU), V(YEL));"));
            d.add(fixed("ITEM ZS1 ZCOL = V(" + COLORS[rnd.nextInt(4)] + ");"));
            d.add(fixed("ITEM ZS2 ZCOL = V(" + COLORS[rnd.nextInt(4)] + ");"));
            dump.add(fixed(statusDump("ZS1") + "\n" + statusDump("ZS2") + "\nENDREC(SYSOUT);"));
        }
        if (fOverlay) {
            d.add(fixed("TABLE ZOA (0:3) S 15;"));
            d.add(fixed("TABLE ZOB (0:3) U 15;"));
            d.add(fixed("OVERLAY ZOA : ZOB;"));
            d.add(fixed("ITEM ZOI S 15;"));
            d.add(fixed("ITEM ZOJ B 16;"));
            d.add(fixed("OVERLAY ZOI : ZOJ;"));
            init.add(fixed("FOR I : 0 BY 1 WHILE I <= 3;\n  ZOA(I) = " + between(-30, 30) + " * I;"));
            init.add(fixed("ZOI = " + between(-99, 99) + ";"));
            dump.add(fixed("FOR I : 0 BY 1 WHILE I <= 3;\n  BEGIN\n  PUTI(SYSOUT, ZOA(I), 7);"
                    + " PUTI(SYSOUT, ZOB(I), 6);\n  END\nPUTI(SYSOUT, ZOI, 7); PUTB(SYSOUT, ZOJ, 4, 4);"
                    + " ENDREC(SYSOUT);"));
        }
        if (fPointers) {
            d.add(fixed("TYPE ZND TABLE;\n  BEGIN\n  ITEM ZNV S 15;\n  ITEM ZNX P ZND;\n  END"));
            d.add(fixed("TABLE ZNODES (1:5) ZND;"));
            d.add(fixed("ITEM ZPH P ZND;"));
            d.add(fixed("ITEM ZPC P ZND;"));
            d.add(fixed("ITEM ZPA P ZND;"));
            d.add(fixed("ITEM ZPB P ZND;"));
            d.add(fixed("TYPE ZCELL S 15;"));
            d.add(fixed("TABLE ZCT (0:3);\n  ITEM ZCV ZCELL = " + presets(4) + ";"));
            d.add(fixed("ITEM ZPI P ZCELL;"));
            init.add(fixed("FOR I : 1 BY 1 WHILE I <= 5;\n  BEGIN\n  ZPC = LOC(ZNODES(I));\n"
                    + "  ZNV @ ZPC = I * " + between(3, 19) + ";\n  IF I < 5;\n    ZNX @ ZPC = LOC(ZNODES(I + 1));\n"
                    + "  ELSE\n    ZNX @ ZPC = NULL;\n  END"));
            init.add(fixed("ZPH = LOC(ZNODES(1));"));
            init.add(fixed("ZPI = LOC(ZCV(" + between(0, 3) + "));"));
            globals.ints.add(new IVar("@ ZPI", -99, 99, true));
            dump.add(fixed("ZPC = ZPH;\nWHILE ZPC <> NULL;\n  BEGIN\n  PUTI(SYSOUT, ZNV @ ZPC, 4);\n"
                    + "  ZPC = ZNX @ ZPC;\n  END\nPUTA(SYSOUT, ' /', 2);\nFOR I : 0 BY 1 WHILE I <= 3;\n"
                    + "  PUTI(SYSOUT, ZCV(I), 4);\nENDREC(SYSOUT);"));
        }
    }

    /** A statement that ends the program early: a run-time error or STOP. */
    private Node finale() {
        List<String> xs = new ArrayList<>();
        xs.add("ZG1 = 99;\nZG1 = ZG1 * " + between(331, 999) + ";");
        xs.add("STOP " + between(0, 9) + ";");
        xs.add("STOP;");
        if (fTables) {
            xs.add("ZT1(ZG1 MOD 5 + 5) = 1;");
            xs.add("ZH1 = ZT4(" + pick(List.of(0, 8, -1)) + " + ZG1 * 0);");
        }
        if (fPointers) {
            xs.add("ZPC = NULL;\nZG1 = ZNV @ ZPC;");
        }
        if (fChars) {
            xs.add("ZC1 = BYTE(ZC2, ZG1 MOD 5 + 3, 4);");
        }
        if (fFloats) {
            xs.add("ZR1 = 1.0E30;\nZR1 = ZR1 * ZR1 * ZR1;");
        }
        if (fFixed) {
            xs.add("ZX1 = 100.0;\nZX1 = ZX1 + ZX1;");
        }
        if (fStatus) {
            xs.add("ZS1 = LAST(ZCOL);\nZS1 = NEXT(ZS1, 1);");
        }
        return line(pick(xs));
    }

    private String presets(int n) {
        List<String> v = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            v.add(Integer.toString(between(-99, 99)));
        }
        return String.join(", ", v);
    }

    private String word(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append(CHARS.charAt(rnd.nextInt(CHARS.length())));
        }
        return sb.toString();
    }

    private String hex() {
        return String.format("%02X", rnd.nextInt(256));
    }

    private static String tableDump(String t, int lo, int hi) {
        return "FOR I : " + lo + " BY 1 WHILE I <= " + hi + ";\n  PUTI(SYSOUT, " + t + "(I), 4);\nENDREC(SYSOUT);";
    }

    private static String statusDump(String s) {
        StringBuilder sb = new StringBuilder("CASE " + s + ";\n  BEGIN\n");
        for (String c : COLORS) {
            sb.append("  (V(").append(c).append(")): PUTA(SYSOUT, ' ").append(c).append("', 4);\n");
        }
        return sb.append("  END").toString();
    }

    private Node dumpProc(List<Node> dump) {
        List<Node> kids = new ArrayList<>();
        kids.add(fixed("ZDN = ZDN + 1;"));
        kids.addAll(dump);
        return ctl("PROC ZDUMP;", new Node("BEGIN", kids, "END", null, 0, false), false);
    }

    // ---------------------------------------------------------------- procedures

    private Proc signature(Proc p, boolean last) {
        boolean unaryLast = last && fProcParams;
        p.func = unaryLast || chance(0.45);
        p.rec = !unaryLast && p.parent == null && fRec && chance(0.4);
        String id = p.name.substring(2);
        if (p.rec) {
            p.ins.add(new Formal("ZD" + id, FK.DEPTH, "", false, false));
        }
        if (unaryLast) {
            p.ins.add(new Formal("ZI" + id + "X1", FK.ITEM, "", false, false));
            return p;
        }
        int nin = between(0, 3);
        for (int k = 1; k <= nin; k++) {
            String bind = fProcs && chance(0.4) ? pick(List.of("BYREF", "BYVAL")) : "";
            p.ins.add(new Formal("ZI" + id + "X" + k, FK.ITEM, bind, false, false));
        }
        if (fTables && p.parent == null && chance(0.4)) {
            boolean star = chance(0.5);
            String bind = chance(0.5) ? pick(List.of("BYREF", "BYVAL")) : "";
            p.ins.add(new Formal("ZT" + id + "I", FK.TABLE, bind, false, star));
        }
        if (fLabels && p.parent == null && chance(0.5)) {
            p.ins.add(new Formal("ZK" + id, FK.LABEL, "", false, false));
        }
        if (fProcParams && p.parent == null && !last && chance(0.6)) {
            p.ins.add(new Formal("ZF" + id + "F", FK.PROC, "", false, false));
        }
        int nout = between(0, 2);
        for (int k = 1; k <= nout; k++) {
            String bind = chance(0.5) ? pick(List.of("BYREF", "BYVAL", "BYRES")) : "";
            p.outs.add(new Formal("ZO" + id + "X" + k, FK.ITEM, bind, true, false));
        }
        if (fTables && p.parent == null && chance(0.35)) {
            boolean star = chance(0.4);
            String bind = chance(0.5) ? pick(List.of("BYREF", "BYVAL")) : "";
            p.outs.add(new Formal("ZT" + id + "O", FK.TABLE, bind, true, star));
        }
        return p;
    }

    private Node definition(Proc p, Scope outer) {
        String id = p.name.substring(2);
        Scope s = new Scope(outer, p, "ZL" + id);
        List<Node> prologue = new ArrayList<>();
        for (Formal f : p.ins) {
            s.decls.add(fixed(f.decl()));
            if (f.kind == FK.ITEM) {
                s.own.add(new IVar(f.name, -99, 99, false));
            } else if (f.kind == FK.DEPTH) {
                s.own.add(new IVar(f.name, 0, 3, false));
            } else if (f.kind == FK.TABLE) {
                s.tables.add(new TVar(f.name, 0, 5, false, f.star));
            }
        }
        if (p.func) {
            prologue.add(fixed(p.name + " = 0;"));
        }
        for (Formal f : p.outs) {
            s.decls.add(fixed(f.decl()));
            if (f.kind == FK.ITEM) {
                s.own.add(new IVar(f.name, -99, 99, true));
                if (f.bind.equals("BYRES")) {
                    prologue.add(fixed(f.name + " = " + between(-99, 99) + ";"));
                }
            } else {
                s.tables.add(new TVar(f.name, 0, 5, true, f.star));
            }
        }
        int nl = between(0, 3);
        for (int k = 1; k <= nl; k++) {
            String n = s.prefix + "V" + k;
            s.decls.add(fixed("ITEM " + n + " S 15;"));
            prologue.add(fixed(n + " = " + between(-99, 99) + ";"));
            s.ints.add(new IVar(n, -99, 99, true));
        }
        int np = between(0, 2);
        for (int k = 1; k <= np; k++) {
            String n = s.prefix + "P" + k;
            s.decls.add(fixed("ITEM " + n + " S 15;"));
            prologue.add(fixed(n + " = " + between(-99, 99) + ";"));
            s.own.add(new IVar(n, -99, 99, true));
        }
        if (chance(0.3)) {
            String n = s.prefix + "S";
            s.decls.add(fixed("ITEM " + n + " STATIC S 15 = " + between(-99, 99) + ";"));
            s.ints.add(new IVar(n, -99, 99, true));
        }
        if (fTables && chance(0.35)) {
            String n = s.prefix + "T";
            s.decls.add(fixed("TABLE " + n + " (0:4) S 15;"));
            prologue.add(fixed("FOR I : 0 BY 1 WHILE I <= 4;\n  " + n + "(I) = I * " + num(between(-19, 19)) + ";"));
            s.tables.add(new TVar(n, 0, 5, true, false));
        }
        if (fStorage) {
            storedFormals(p, s, prologue);
        }
        prologue.add(fixed("IF ZFUEL <= 0;\n  RETURN;\nZFUEL = ZFUEL - 1;"));
        if (fNested && p.parent == null && chance(0.6)) {
            int nn = between(1, 2);
            for (int k = 1; k <= nn; k++) {
                Proc q = signature(new Proc(p.name + "N" + k, p.order, p, k), false);
                q.leaf = chance(0.5);
                p.nested.add(q);
            }
        }
        Ctx c = new Ctx(s, 0, List.of(), false, List.of());
        List<Node> stmts = stmts(c, between(2, 6));
        List<Node> kids = new ArrayList<>(s.decls);
        kids.addAll(prologue);
        kids.addAll(stmts);
        for (Proc q : p.nested) {
            kids.add(definition(q, s));
        }
        return new Node(p.heading(), List.of(new Node("BEGIN", kids, "END", null, 0, false)), null, null, 2, true);
    }

    /**
     * Applies LOC or REP to some formal items with storage of their own (bound by value,
     * value-result or result), which makes them live in storage (3.3, 6.3.1). Formal parameters
     * bound by reference are left alone: their actual parameters are never in storage here. A
     * formal item in storage is no longer passed on as an actual parameter, since a formal item
     * bound by reference that also receives items outside storage cannot denote it; the body and
     * the procedures nested in it still use it directly.
     */
    private void storedFormals(Proc p, Scope s, List<Node> prologue) {
        List<Formal> all = new ArrayList<>(p.ins);
        all.addAll(p.outs);
        int k = 0;
        for (Formal f : all) {
            if (f.kind != FK.ITEM || f.bind.equals("BYREF") || storeRnd.nextDouble() >= 0.5) {
                continue;
            }
            String q = s.prefix + "Q" + (++k);
            for (int i = 0; i < s.own.size(); i++) {
                if (s.own.get(i).name().equals(f.name)) {
                    s.ints.add(s.own.remove(i));
                    break;
                }
            }
            s.decls.add(fixed("ITEM " + q + " P;"));
            if (storeRnd.nextBoolean()) {
                prologue.add(fixed(q + " = LOC(" + f.name + ");"));
            } else {
                prologue.add(fixed("IF REP(" + f.name + ") = REP(" + f.name + ");\n  " + q + " = NULL;"));
            }
        }
    }

    /** The procedures a body may call, and whether a procedure is the body's own (recursion). */
    private List<Proc> callable(Scope s) {
        List<Proc> r = new ArrayList<>();
        Proc cur = s.proc;
        if (cur == null) {
            r.addAll(procs);
            return r;
        }
        if (cur.leaf) {
            return r;
        }
        int order = cur.order;
        for (Proc p : procs) {
            if (p.order > order) {
                r.add(p);
            }
        }
        if (cur.parent == null) {
            r.addAll(cur.nested);
        } else {
            for (Proc q : cur.parent.nested) {
                if (q.sub > cur.sub) {
                    r.add(q);
                }
            }
        }
        return r;
    }

    // ---------------------------------------------------------------- visible data

    private List<IVar> ints(Scope s) {
        List<IVar> r = new ArrayList<>(s.own);
        for (Scope t = s; t != null; t = t.up) {
            r.addAll(t.ints);
        }
        return r;
    }

    private List<TVar> tables(Scope s) {
        return s.tables;
    }

    // ---------------------------------------------------------------- formulas

    private E atom(Ctx c) {
        List<E> xs = new ArrayList<>();
        xs.add(new E(Integer.toString(between(0, 99)), 0, 99));
        for (IVar v : ints(c.scope)) {
            xs.add(new E(v.name.startsWith("@") ? "(" + v.name + ")" : v.name, v.lo, v.hi));
        }
        for (Letter l : c.letters) {
            xs.add(new E(String.valueOf(l.c), l.lo, l.hi));
            xs.add(new E(String.valueOf(l.c), l.lo, l.hi));
        }
        double r = rnd.nextDouble();
        if (r < 0.25) {
            List<TVar> ts = tables(c.scope);
            if (!ts.isEmpty()) {
                TVar t = pick(ts);
                return new E(t.name + "(" + index(c, t) + ")", -99, 99);
            }
        } else if (r < 0.32 && fTable2) {
            return new E("ZT2(" + index(c, 1, 3) + ", " + index(c, 0, 3) + ")", -99, 99);
        } else if (r < 0.38 && fMulti) {
            return chance(0.5) ? new E("ZTA(" + index(c, 0, 4) + ")", -99, 99)
                    : new E("ZTB(" + index(c, 0, 4) + ")", 0, 99);
        } else if (r < 0.42 && fBits) {
            return new E("(* U 8 *)(" + bits(c) + ")", 0, 255);
        } else if (r < 0.45 && fFloats) {
            return new E("(* S 15 *)(" + (chance(0.5) ? "ZR1" : "ZR2") + ")", -21334, 21334);
        } else if (r < 0.48 && fFixed) {
            return new E("(* S 15 *)(" + (chance(0.5) ? "ZX1" : "ZX2") + ")", -128, 128);
        } else if (r < 0.51 && fOverlay) {
            return chance(0.5) ? new E("(ZOA(" + index(c, 0, 4) + ") MOD 100)", -99, 99)
                    : new E("(ZOB(" + index(c, 0, 4) + ") MOD 100)", 0, 99);
        } else if (r < 0.53 && fOverlay) {
            return new E("(ZOI MOD 100)", -99, 99);
        } else if (r < 0.55 && fTables) {
            List<TVar> ts = tables(c.scope);
            if (!ts.isEmpty()) {
                TVar t = pick(ts);
                return chance(0.5) ? new E("NENT(" + t.name + ")", t.star ? 1 : t.n, t.star ? 7 : t.n)
                        : new E("UBOUND(" + t.name + ", 0)", t.star ? 0 : t.lo + t.n - 1, t.star ? 6 : t.lo + t.n - 1);
            }
        }
        return pick(xs);
    }

    private E iexpr(Ctx c, int depth) {
        if (depth <= 0 || chance(0.3)) {
            return atom(c);
        }
        E a = iexpr(c, depth - 1);
        switch (rnd.nextInt(8)) {
            case 0, 1: {
                E b = iexpr(c, depth - 1);
                if (a.mag() + b.mag() <= LIMIT) {
                    return new E("(" + a.t + " + " + b.t + ")", a.lo + b.lo, a.hi + b.hi);
                }
                break;
            }
            case 2: {
                E b = iexpr(c, depth - 1);
                if (a.mag() + b.mag() <= LIMIT) {
                    return new E("(" + a.t + " - " + b.t + ")", a.lo - b.hi, a.hi - b.lo);
                }
                break;
            }
            case 3: {
                E b = iexpr(c, depth - 1);
                if ((long) a.mag() * b.mag() <= LIMIT) {
                    long p1 = (long) a.lo * b.lo, p2 = (long) a.lo * b.hi, p3 = (long) a.hi * b.lo,
                            p4 = (long) a.hi * b.hi;
                    return new E("(" + a.t + " * " + b.t + ")", (int) Math.min(Math.min(p1, p2), Math.min(p3, p4)),
                            (int) Math.max(Math.max(p1, p2), Math.max(p3, p4)));
                }
                break;
            }
            case 4: {
                int k = between(1, 9);
                return new E("(" + a.t + " / " + k + ")", a.lo / k, a.hi / k);
            }
            case 5: {
                int k = between(2, 13);
                return a.lo >= 0 ? new E("(" + a.t + " MOD " + k + ")", 0, Math.min(a.hi, k - 1))
                        : new E("(" + a.t + " MOD " + k + ")", -(k - 1), k - 1);
            }
            case 6:
                return new E("ABS(" + a.t + ")", a.lo >= 0 ? a.lo : (a.hi <= 0 ? -a.hi : 0), a.mag());
            default:
                return new E("(-" + a.t + ")", -a.hi, -a.lo);
        }
        return a;
    }

    /** A formula whose value lies within lo..hi: -99..99 or 0..99, or within the bounds. */
    private static String fit(E e, int lo, int hi) {
        if (e.lo >= lo && e.hi <= hi) {
            return e.t;
        }
        if (lo >= 0) {
            return e.lo >= 0 ? "(" + e.t + " MOD " + (hi + 1) + ")" : "(ABS(" + e.t + ") MOD " + (hi + 1) + ")";
        }
        return "(" + e.t + " MOD " + (hi + 1) + ")";
    }

    private String value(Ctx c, IVar target) {
        E e = iexpr(c, between(1, 3));
        return target.signed() ? fit(e, -99, 99) : fit(e, 0, 99);
    }

    private String index(Ctx c, TVar t) {
        if (t.star) {
            E e = iexpr(c, 1);
            return "(ABS(" + e.t + ") MOD NENT(" + t.name + "))";
        }
        return index(c, t.lo, t.n);
    }

    /** An index within lo..lo+n-1. */
    private String index(Ctx c, int lo, int n) {
        List<String> ok = new ArrayList<>();
        for (Letter l : c.letters) {
            if (l.lo >= lo && l.hi <= lo + n - 1) {
                ok.add(String.valueOf(l.c));
            }
        }
        if (!ok.isEmpty() && chance(0.6)) {
            return pick(ok);
        }
        if (chance(0.3)) {
            return Integer.toString(between(lo, lo + n - 1));
        }
        E e = iexpr(c, 1);
        String m = (e.lo >= 0 ? e.t : "ABS(" + e.t + ")") + " MOD " + n;
        if (e.lo >= 0 && e.hi < n) {
            m = e.t;
        }
        return lo == 0 ? "(" + m + ")" : lo > 0 ? "((" + m + ") + " + lo + ")" : "((" + m + ") - " + (-lo) + ")";
    }

    private String cond(Ctx c, int depth) {
        double r = rnd.nextDouble();
        if (depth > 0 && r < 0.15) {
            return "(" + cond(c, depth - 1) + ") " + (chance(0.5) ? "AND" : "OR") + " (" + cond(c, depth - 1) + ")";
        }
        if (depth > 0 && r < 0.22) {
            return "NOT (" + cond(c, depth - 1) + ")";
        }
        if (r < 0.30 && fChars) {
            return chance(0.5) ? "ZC1 " + pick(List.of("=", "<>")) + " ZC2"
                    : "BYTE(ZC1, " + index(c, 0, 6) + ", 1) " + pick(List.of("=", "<>")) + " '"
                            + CHARS.charAt(rnd.nextInt(CHARS.length())) + "'";
        }
        if (r < 0.36 && fBits) {
            return chance(0.5) ? "BIT(ZB1, " + between(0, 7) + ", 1) = 1B'1'"
                    : "(ZB1 AND ZB2) " + pick(List.of("=", "<>")) + " 4B'00'";
        }
        if (r < 0.40 && fFloats) {
            return "ZR1 " + pick(List.of("<", ">", "<=", ">=")) + " ZR2";
        }
        if (r < 0.43 && fFixed) {
            return "ZX1 " + pick(List.of("<", ">")) + " ZX2";
        }
        if (r < 0.47 && fStatus) {
            return "ZS1 " + pick(List.of("=", "<>")) + " V(" + COLORS[rnd.nextInt(4)] + ")";
        }
        if (r < 0.50 && fPointers) {
            return "ZPH " + pick(List.of("=", "<>")) + " NULL";
        }
        E a = iexpr(c, 2);
        E b = iexpr(c, 1);
        return a.t + " " + pick(List.of("=", "<>", "<", ">", "<=", ">=")) + " " + b.t;
    }

    private String bits(Ctx c) {
        return switch (rnd.nextInt(6)) {
            case 0 -> "ZB1";
            case 1 -> "ZB2";
            case 2 -> "(ZB1 " + pick(List.of("AND", "OR", "XOR")) + " ZB2)";
            case 3 -> "(NOT ZB2)";
            case 4 -> pick(List.of("SHIFTL", "SHIFTR")) + "(ZB" + between(1, 2) + ", " + between(0, 7) + ")";
            default -> "(ZB1 XOR 4B'" + hex() + "')";
        };
    }

    // ---------------------------------------------------------------- statements

    private List<Node> stmts(Ctx c, int count) {
        List<Node> out = new ArrayList<>();
        String label = null;
        int at = -1;
        if (chance(0.3) && count > 1) {
            label = "ZLB" + (++labels);
            at = between(1, count);
            List<String> ls = new ArrayList<>(c.labels);
            ls.add(label);
            c = c.withLabels(ls);
        }
        for (int i = 0; i < count; i++) {
            if (i == at) {
                out.add(line(label + ": ;"));
                List<String> ls = new ArrayList<>(c.labels);
                ls.remove(label);
                c = c.withLabels(ls);
            }
            if (budget <= 0) {
                break;
            }
            out.add(stmt(c));
        }
        if (at >= count || (label != null && c.labels.contains(label))) {
            out.add(line(label + ": ;"));
        }
        return out;
    }

    private Node body(Ctx c, int count) {
        return block(stmts(c, count));
    }

    private Node stmt(Ctx c) {
        budget--;
        boolean nest = c.depth < 3 && budget > 10;
        for (int attempt = 0; attempt < 20; attempt++) {
            int k = rnd.nextInt(100);
            Node n = null;
            if (k < 22) {
                n = assignInt(c);
            } else if (k < 30) {
                n = assignTable(c);
            } else if (k < 38 && nest) {
                n = ifStmt(c);
            } else if (k < 45 && nest) {
                n = forStmt(c);
            } else if (k < 48 && nest) {
                n = whileStmt(c);
            } else if (k < 52 && nest) {
                n = caseStmt(c);
            } else if (k < 64) {
                n = call(c);
            } else if (k < 68) {
                n = jump(c);
            } else if (k < 71) {
                E e = iexpr(c, 2);
                n = line("PUTI(SYSOUT, " + e.t + ", 0); ENDREC(SYSOUT);");
            } else if (k < 76) {
                n = chars(c, nest);
            } else if (k < 81) {
                n = bitStmt(c);
            } else if (k < 84) {
                n = floats(c);
            } else if (k < 87) {
                n = fixedStmt(c);
            } else if (k < 90) {
                n = status(c, nest);
            } else if (k < 95) {
                n = pointers(c);
            } else {
                n = overlay(c);
            }
            if (n != null) {
                return n;
            }
        }
        IVar v = assignable(c, true);
        return v != null ? line(v.name + " = " + value(c, v) + ";") : line("ZDN = ZDN + 0;");
    }

    private IVar assignable(Ctx c, boolean any) {
        List<IVar> vs = new ArrayList<>();
        for (IVar v : ints(c.scope)) {
            if (v.assign && (any || v.signed())) {
                vs.add(v);
            }
        }
        return vs.isEmpty() ? null : pick(vs);
    }

    private Node assignInt(Ctx c) {
        IVar v = assignable(c, true);
        if (v == null) {
            return null;
        }
        if (c.scope.proc != null && c.scope.proc.func && chance(0.25)) {
            E e = iexpr(c, 2);
            return line(c.scope.proc.name + " = " + fit(e, -99, 99) + ";");
        }
        return line(v.name + " = " + value(c, v) + ";");
    }

    private Node assignTable(Ctx c) {
        double r = rnd.nextDouble();
        if (r < 0.15 && fTable2) {
            return line("ZT2(" + index(c, 1, 3) + ", " + index(c, 0, 3) + ") = " + fit(iexpr(c, 2), -99, 99) + ";");
        }
        if (r < 0.30 && fMulti) {
            if (chance(0.3)) {
                return line("ZT3(" + index(c, 0, 4) + ") = ZT3(" + index(c, 0, 4) + ");");
            }
            return chance(0.5) ? line("ZTA(" + index(c, 0, 4) + ") = " + fit(iexpr(c, 2), -99, 99) + ";")
                    : line("ZTB(" + index(c, 0, 4) + ") = " + fit(iexpr(c, 2), 0, 99) + ";");
        }
        List<TVar> ts = new ArrayList<>();
        for (TVar t : tables(c.scope)) {
            if (t.assign) {
                ts.add(t);
            }
        }
        if (ts.isEmpty()) {
            return null;
        }
        TVar t = pick(ts);
        if (r < 0.40 && !t.star && t.n == 5) {
            List<TVar> src = new ArrayList<>();
            for (TVar u : tables(c.scope)) {
                if (!u.star && u.n == 5 && u.lo == 0 && !u.name.equals(t.name)) {
                    src.add(u);
                }
            }
            if (!src.isEmpty()) {
                return line(t.name + " = " + pick(src).name + ";");
            }
        }
        return line(t.name + "(" + index(c, t) + ") = " + fit(iexpr(c, 2), -99, 99) + ";");
    }

    private Node ifStmt(Ctx c) {
        String cond = cond(c, 2);
        Node then = ctl("IF " + cond + ";", body(c.deeper(false), between(1, 3)), false);
        if (chance(0.4)) {
            Node els = ctl("ELSE", body(c.deeper(false), between(1, 3)), true);
            return seq(List.of(then, els), true);
        }
        return seq(List.of(then), true);
    }

    private Letter letter(Ctx c, int lo, int hi) {
        return new Letter(LETTERS.charAt(c.letters.size()), lo, hi);
    }

    private Node forStmt(Ctx c) {
        if (c.letters.size() >= LETTERS.length()) {
            return null;
        }
        int lo = between(-2, 3);
        int hi = lo + between(0, 5);
        String head;
        Letter l;
        switch (rnd.nextInt(6)) {
            case 0 -> {
                l = letter(c, lo, hi);
                head = "FOR " + l.c + " : " + num(hi) + " BY -1 WHILE " + l.c + " >= " + num(lo) + ";";
            }
            case 1 -> {
                l = letter(c, lo, hi);
                head = "FOR " + l.c + " : " + num(lo) + " BY 2 WHILE " + l.c + " <= " + num(hi) + ";";
            }
            case 2 -> {
                l = letter(c, lo, hi);
                head = "FOR " + l.c + " : " + num(lo) + " THEN " + l.c + " + " + between(1, 3) + " WHILE " + l.c
                        + " <= " + num(hi) + ";";
            }
            case 3 -> {
                IVar v = pickInt(c);
                if (v == null) {
                    return null;
                }
                l = letter(c, 0, 5);
                head = "FOR " + l.c + " : 0 BY 1 WHILE " + l.c + " < " + (v.signed() ? "ABS(" + v.name + ")" : v.name)
                        + " MOD 6;";
            }
            default -> {
                l = letter(c, lo, hi);
                head = "FOR " + l.c + " : " + num(lo) + " BY 1 WHILE " + l.c + (chance(0.5) ? " <= " + num(hi)
                        : " < " + num(hi + 1)) + ";";
            }
        }
        return ctl(head, body(c.with(l), between(1, 4)), true);
    }

    private IVar pickInt(Ctx c) {
        List<IVar> vs = new ArrayList<>();
        for (IVar v : ints(c.scope)) {
            if (v.lo >= -99 && v.hi <= 99) {
                vs.add(v);
            }
        }
        return vs.isEmpty() ? null : pick(vs);
    }

    private Node whileStmt(Ctx c) {
        String w = c.scope.counter();
        int n = between(1, 5);
        List<Node> kids = new ArrayList<>();
        kids.add(fixed(w + " = " + w + " + 1;"));
        kids.addAll(stmts(c.deeper(true), between(1, 3)));
        String cond = chance(0.5) ? w + " < " + n : w + " < " + n + " AND (" + cond(c, 1) + ")";
        Node loop = ctl("WHILE " + cond + ";", block(kids), false);
        return seq(List.of(fixed(w + " = 0;"), loop), true);
    }

    private Node caseStmt(Ctx c) {
        E e = iexpr(c, 2);
        int m = between(3, 8);
        String sel = "(" + e.t + " MOD " + m + ")";
        // values -(m-1)..m-1 split into disjoint groups
        List<Node> alts = new ArrayList<>();
        int v = -(m - 1);
        while (v <= m - 1 && alts.size() < 4) {
            int start = v + between(0, 2);
            if (start > m - 1) {
                break;
            }
            int end = Math.min(m - 1, start + between(0, 2));
            String idx;
            if (start == end) {
                idx = Integer.toString(start);
            } else if (chance(0.5)) {
                idx = start + ":" + end;
            } else {
                List<String> vals = new ArrayList<>();
                for (int x = start; x <= end; x++) {
                    vals.add(Integer.toString(x));
                }
                idx = String.join(", ", vals);
            }
            alts.add(alternative("(" + idx + "):", c, true));
            v = end + 1;
        }
        alts.add(alternative("(DEFAULT):", c, false));
        return ctl("CASE " + sel + ";", new Node("BEGIN", alts, "END", null, 2, false), true);
    }

    private Node alternative(String head, Ctx c, boolean removable) {
        List<Node> kids = new ArrayList<>();
        kids.add(body(c.deeper(false), between(1, 2)));
        if (chance(0.3)) {
            kids.add(line("FALLTHRU"));
        }
        return new Node(head, kids, null, null, 2, removable);
    }

    private Node jump(Ctx c) {
        List<String> opts = new ArrayList<>();
        if (c.inLoop) {
            opts.add("EXIT;");
        }
        if (c.scope.proc != null) {
            opts.add("RETURN;");
            for (Formal f : c.scope.proc.ins) {
                if (f.kind == FK.LABEL) {
                    opts.add("GOTO " + f.name + ";");
                }
            }
        }
        for (String l : c.labels) {
            opts.add("GOTO " + l + ";");
        }
        if (opts.isEmpty()) {
            return null;
        }
        String j = pick(opts);
        return ctl("IF " + cond(c, 1) + ";", block(new ArrayList<>(List.of(line(j)))), true);
    }

    // ---------------------------------------------------------------- calls

    private Node call(Ctx c) {
        if (!fProcs) {
            return null;
        }
        Proc cur = c.scope.proc;
        if (cur != null && cur.rec && chance(0.35)) {
            String args = arguments(c, cur, true);
            if (args == null) {
                return null;
            }
            String text = callText(c, cur, args);
            if (text == null) {
                return null;
            }
            return ctl("IF " + cur.ins.get(0).name + " > 0;", block(new ArrayList<>(List.of(line(text)))), true);
        }
        if (cur != null && chance(0.3)) {
            for (Formal f : cur.ins) {
                if (f.kind == FK.PROC) {
                    IVar v = assignable(c, false);
                    if (v != null) {
                        return line(v.name + " = " + f.name + "(" + fit(iexpr(c, 2), -99, 99) + ");");
                    }
                }
            }
        }
        List<Proc> ps = callable(c.scope);
        if (ps.isEmpty()) {
            return null;
        }
        return callOf(c, pick(ps));
    }

    private Node callOf(Ctx c, Proc p) {
        String args = arguments(c, p, false);
        if (args == null) {
            return null;
        }
        String text = callText(c, p, args);
        return text == null ? null : line(text);
    }

    private String callText(Ctx c, Proc p, String args) {
        String call = p.name + args;
        if (!p.func) {
            return call + ";";
        }
        List<IVar> targets = new ArrayList<>();
        for (IVar v : ints(c.scope)) {
            if (v.assign && v.signed() && !v.name.startsWith("@") && !args.contains(v.name)) {
                targets.add(v);
            }
        }
        if (targets.isEmpty()) {
            return null;
        }
        return pick(targets).name + " = " + call + ";";
    }

    /** The argument list of a call, or null if the body has nothing to pass to a parameter. */
    private String arguments(Ctx c, Proc p, boolean self) {
        if (p.ins.isEmpty() && p.outs.isEmpty()) {
            return "";
        }
        List<String> in = new ArrayList<>();
        List<String> usedTables = new ArrayList<>();
        List<String> used = new ArrayList<>();
        for (Formal f : p.ins) {
            String a = switch (f.kind) {
                case DEPTH -> self ? f.name + " - 1" : chance(0.5) ? Integer.toString(between(0, 3))
                        : "(ABS(" + iexpr(c, 1).t + ") MOD 4)";
                case ITEM -> {
                    if (chance(f.bind.equals("BYREF") ? 0.7 : 0.3)) {
                        String v = actual(c, false, used, usedTables);
                        if (v != null) {
                            yield v;
                        }
                    }
                    yield value(fit(iexpr(c, 2), -99, 99));
                }
                case TABLE -> table(c, f, usedTables);
                case LABEL -> {
                    List<String> ls = new ArrayList<>(c.labels);
                    if (c.scope.proc != null) {
                        for (Formal g : c.scope.proc.ins) {
                            if (g.kind == FK.LABEL) {
                                ls.add(g.name);
                            }
                        }
                    }
                    yield ls.isEmpty() ? null : pick(ls);
                }
                case PROC -> procArgument(c, p);
            };
            if (a == null) {
                return null;
            }
            in.add(a);
        }
        List<String> out = new ArrayList<>();
        for (Formal f : p.outs) {
            String a = f.kind == FK.TABLE ? table(c, f, usedTables) : actual(c, true, used, usedTables);
            if (a == null) {
                return null;
            }
            out.add(a);
        }
        StringBuilder sb = new StringBuilder("(").append(String.join(", ", in));
        if (!out.isEmpty()) {
            sb.append(in.isEmpty() ? ": " : " : ").append(String.join(", ", out));
        }
        return sb.append(')').toString();
    }

    /**
     * A variable of the body's own as an actual item parameter: an item, or an entry of a table,
     * different from the other actual parameters of the call.
     */
    private String actual(Ctx c, boolean output, List<String> used, List<String> usedTables) {
        List<IVar> vs = new ArrayList<>();
        for (IVar v : c.scope.own) {
            if ((!output || v.assign) && v.signed() && !used.contains(v.name)) {
                vs.add(v);
            }
        }
        List<TVar> ts = new ArrayList<>();
        for (TVar t : c.scope.tables) {
            if ((!output || t.assign) && !usedTables.contains(t.name)) {
                ts.add(t);
            }
        }
        if (!ts.isEmpty() && (vs.isEmpty() || chance(0.3))) {
            TVar t = pick(ts);
            usedTables.add(t.name);
            return t.name + "(" + index(c, t) + ")";
        }
        if (vs.isEmpty()) {
            return null;
        }
        IVar v = pick(vs);
        used.add(v.name);
        return v.name;
    }

    /**
     * An actual input parameter that is a formula, not a variable: a variable the subroutine may
     * also use directly could otherwise be bound by reference (3.3).
     */
    private static String value(String e) {
        boolean variable = e.matches("\\(@ [A-Z0-9]+\\)|[A-Z][A-Z0-9]+(\\(.*\\))?")
                && !e.startsWith("ABS(") && !e.startsWith("NENT(") && !e.startsWith("UBOUND(");
        return variable ? "(" + e + " + 0)" : e;
    }

    private String table(Ctx c, Formal f, List<String> used) {
        List<String> ts = new ArrayList<>();
        for (TVar t : tables(c.scope)) {
            if (used.contains(t.name) || (f.output && !t.assign)) {
                continue;
            }
            if (f.star ? true : (!t.star && t.lo == 0 && t.n == 5)) {
                ts.add(t.name);
            }
        }
        if (ts.isEmpty()) {
            return null;
        }
        String t = pick(ts);
        used.add(t);
        return t;
    }

    private String procArgument(Ctx c, Proc callee) {
        List<String> fs = new ArrayList<>();
        for (Proc p : procs) {
            if (p.order > callee.order && p.unary()) {
                fs.add(p.name);
            }
        }
        Proc cur = c.scope.proc;
        if (cur != null && cur.parent == null) {
            for (Proc q : cur.nested) {
                if (q.leaf && q.unary()) {
                    fs.add(q.name);
                }
            }
        }
        return fs.isEmpty() ? null : pick(fs);
    }

    // ---------------------------------------------------------------- other data

    private Node chars(Ctx c, boolean nest) {
        if (!fChars) {
            return null;
        }
        String a = chance(0.5) ? "ZC1" : "ZC2";
        String b = a.equals("ZC1") ? "ZC2" : "ZC1";
        switch (rnd.nextInt(6)) {
            case 0:
                return line(a + " = '" + word(between(1, 6)) + "';");
            case 1:
                return line("BYTE(" + a + ", " + index(c, 0, 6) + ", 1) = BYTE(" + b + ", " + index(c, 0, 6) + ", 1);");
            case 2: {
                int first = between(0, 5);
                int n = between(1, 6 - first);
                return line("BYTE(" + a + ", " + first + ", " + n + ") = '" + word(between(1, n)) + "';");
            }
            case 3:
                return line(a + " = " + b + ";");
            case 4:
                return line("PUTA(SYSOUT, BYTE(" + a + ", " + index(c, 0, 6) + ", 1), 0); ENDREC(SYSOUT);");
            default: {
                if (!nest) {
                    return null;
                }
                List<Node> alts = new ArrayList<>();
                int at = 0;
                while (at < CHARS.length() && alts.size() < 3) {
                    int n = between(1, 2);
                    List<String> cs = new ArrayList<>();
                    for (int i = at; i < Math.min(CHARS.length(), at + n); i++) {
                        cs.add("'" + CHARS.charAt(i) + "'");
                    }
                    at += n + between(0, 1);
                    alts.add(alternative("(" + String.join(", ", cs) + "):", c, true));
                }
                alts.add(alternative("(DEFAULT):", c, false));
                return ctl("CASE BYTE(" + a + ", " + index(c, 0, 6) + ", 1);", new Node("BEGIN", alts, "END", null, 2, false),
                        true);
            }
        }
    }

    private Node bitStmt(Ctx c) {
        if (!fBits) {
            return null;
        }
        String a = chance(0.5) ? "ZB1" : "ZB2";
        switch (rnd.nextInt(4)) {
            case 0:
                return line(a + " = " + bits(c) + ";");
            case 1: {
                int n = between(1, 4);
                return line("BIT(" + a + ", " + between(0, 8 - n) + ", " + n + ") = BIT(" + (a.equals("ZB1") ? "ZB2" : "ZB1")
                        + ", " + between(0, 8 - n) + ", " + n + ");");
            }
            case 2:
                return line("BIT(" + a + ", " + index(c, 0, 8) + ", 1) = 1B'" + between(0, 1) + "';");
            default: {
                List<IVar> us = new ArrayList<>();
                for (IVar v : ints(c.scope)) {
                    if (!v.signed() && v.hi <= 99 && v.name.startsWith("ZU")) {
                        us.add(v);
                    }
                }
                return us.isEmpty() ? null : line(a + " = (* B 8 *)(" + pick(us).name + ");");
            }
        }
    }

    private Node floats(Ctx c) {
        if (!fFloats) {
            return null;
        }
        String a = chance(0.5) ? "ZR1" : "ZR2";
        String b = a.equals("ZR1") ? "ZR2" : "ZR1";
        // converted explicitly: F has more than 30 bits on some profiles, and fewer on others
        String open = a.equals("ZR1") ? "(* F *)(" : "(* F 30 *)(";
        String close = ")";
        return switch (rnd.nextInt(4)) {
            case 0 -> line(a + " = " + open + b + " * 0.5 + (* F *)(" + iexpr(c, 2).t + ") / " + between(3, 9) + ".0"
                    + close + ";");
            case 1 -> line(a + " = " + open + a + " * 0.5 - " + b + " * 0.25" + close + ";");
            case 2 -> line(a + " = " + open + "(* F *)(" + iexpr(c, 2).t + ") / 7.0" + close + ";");
            default -> line("PUTF(SYSOUT, " + a + ", 16, 6); ENDREC(SYSOUT);");
        };
    }

    private Node fixedStmt(Ctx c) {
        if (!fFixed) {
            return null;
        }
        String a = chance(0.5) ? "ZX1" : "ZX2";
        String b = a.equals("ZX1") ? "ZX2" : "ZX1";
        E e = iexpr(c, 2);
        String small = e.lo >= -59 && e.hi <= 59 ? e.t : "(" + e.t + " MOD 60)";
        return switch (rnd.nextInt(5)) {
            case 4 -> line("ZXA(" + rnd.nextInt(4) + ") = " + a + " / 4;\nZXB(" + rnd.nextInt(4) + ") = " + b
                    + " / 8 - " + a + " / 4;");
            case 0 -> line(a + " = " + b + " / 2 + (* A 7,6 *)(" + small + ");");
            case 1 -> line(a + " = " + a + " / 4 - " + b + " / 4;");
            case 2 -> fFloats ? line(a + " = (* A 7,6 *)(ZR1 / 200.0);") : null;
            default -> line(a + " = (* A 7,6 *)(" + b + " / 3);");
        };
    }

    private Node status(Ctx c, boolean nest) {
        if (!fStatus) {
            return null;
        }
        String a = chance(0.5) ? "ZS1" : "ZS2";
        switch (rnd.nextInt(4)) {
            case 0:
                return line(a + " = V(" + COLORS[rnd.nextInt(4)] + ");");
            case 1:
                return line(a + " = " + (a.equals("ZS1") ? "ZS2" : "ZS1") + ";");
            case 2:
                return line(a + " = " + pick(List.of("FIRST", "LAST")) + "(ZCOL);");
            default: {
                if (!nest) {
                    return null;
                }
                List<Node> alts = new ArrayList<>();
                alts.add(alternative("(V(RED)):", c, true));
                alts.add(alternative(chance(0.5) ? "(V(GRN):V(BLU)):" : "(V(GRN), V(BLU)):", c, true));
                alts.add(alternative("(DEFAULT):", c, false));
                return ctl("CASE " + a + ";", new Node("BEGIN", alts, "END", null, 2, false), true);
            }
        }
    }

    private Node pointers(Ctx c) {
        if (!fPointers) {
            return null;
        }
        switch (rnd.nextInt(6)) {
            case 0: {
                IVar v = assignable(c, false);
                if (v == null || v.name.startsWith("@")) {
                    return null;
                }
                return line(v.name + " = 0;\nZPC = ZPH;\nWHILE ZPC <> NULL;\n  BEGIN\n  " + v.name + " = (" + v.name
                        + " + ZNV @ ZPC) MOD 100;\n  ZPC = ZNX @ ZPC;\n  END");
            }
            case 1:
                return line("IF ZPH <> NULL;\n  ZNV @ ZPH = " + fit(iexpr(c, 2), -99, 99) + ";");
            case 2:
                return line("ZPA = NULL;\nZPC = ZPH;\nWHILE ZPC <> NULL;\n  BEGIN\n  ZPB = ZNX @ ZPC;\n"
                        + "  ZNX @ ZPC = ZPA;\n  ZPA = ZPC;\n  ZPC = ZPB;\n  END\nZPH = ZPA;");
            case 3:
                return line("ZPH = LOC(ZNODES(" + index(c, 1, 5) + "));");
            case 4:
                return line("ZPI = LOC(ZCV(" + index(c, 0, 4) + "));");
            default:
                return line("@ ZPI = " + fit(iexpr(c, 2), -99, 99) + ";");
        }
    }

    private Node overlay(Ctx c) {
        if (!fOverlay) {
            return null;
        }
        return switch (rnd.nextInt(4)) {
            case 0 -> line("ZOA(" + index(c, 0, 4) + ") = " + fit(iexpr(c, 2), -99, 99) + ";");
            case 1 -> line("ZOB(" + index(c, 0, 4) + ") = " + fit(iexpr(c, 2), 0, 99) + " * " + between(1, 300) + ";");
            case 2 -> line("ZOI = " + fit(iexpr(c, 2), -99, 99) + ";");
            default -> line("ZOJ = ZOJ XOR 4B'" + hex() + hex() + "';");
        };
    }
}
