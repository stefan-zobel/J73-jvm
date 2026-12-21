package org.j73.rt;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.j73.sema.Machine;
import org.j73.sema.Type;

/**
 * The procedures of the supplied compool J73IO, as docs/runtime-io.md describes them, for one run
 * of a program: unit-based record input/output in the manner of JOVIAL J3, edit routines that
 * append converted values to the current output record, free-format input, the program
 * environment, random numbers and time.
 *
 * <p>Both back ends call these methods, so a program writes the same output under either. Values
 * are passed in typed form: integers as {@code long}, character strings as {@link String}, bit
 * strings as {@code long}, floating values as {@link BigDecimal} where their exact value matters.
 * Status values are the ordinals of the constants of IOSTAT ({@link #NORM} to {@link #ERROR}).
 */
public final class Io {

    public static final int MAXREC = 2048;
    public static final int MAXNAM = 80;
    public static final int MAXBIT = 64;
    public static final int SYSERR = 0;
    public static final int SYSIN = 5;
    public static final int SYSOUT = 6;

    /** The constants of the status type IOSTAT, in the order of their declaration. */
    public static final int NORM = 0;
    public static final int EOF = 1;
    public static final int BUF = 2;
    public static final int DATA = 3;
    public static final int NOFILE = 4;
    public static final int NOTOPEN = 5;
    public static final int ERROR = 6;
    /** The names of the constants of IOSTAT, by ordinal. */
    public static final List<String> STATUS_NAMES = List.of("NORM", "EOF", "BUF", "DATA", "NOFILE", "NOTOPEN", "ERROR");

    /** The generator of RANDOM and RANINT (Lewis, Goodman and Miller, 1969). */
    public static final long MULTIPLIER = 16807;
    public static final long MODULUS = 2147483647;
    public static final long INITIAL_STATE = 123457;
    private static final String BEADS = "0123456789ABCDEFGHIJKLMNOPQRSTUV";
    private static final Pattern INTEGER = Pattern.compile("[+-]?\\d+");
    private static final Pattern NUMBER = Pattern.compile("[+-]?(\\d+\\.?\\d*|\\.\\d+)([Ee][+-]?\\d+)?");

    /** A unit: an input file (its records), or an output file (its text and current record). */
    private static final class Unit {
        boolean input;
        boolean output;
        boolean standard;
        Path path;
        List<String> records = List.of();
        /** Whether the text of an input file ends without a line feed after its last record. */
        boolean openEnd;
        /** Whether the record that the last INPUT delivered ended with a line feed (RECTRM). */
        boolean terminated;
        /** The text of standard input, read when the program first reads it. */
        Supplier<String> source;
        /** The next record that has not been started. */
        int next;
        /** The record free-format input is scanning, and the position in it. */
        String scanning;
        int pos;
        StringBuilder text;
        final StringBuilder record = new StringBuilder();
        int status = NOTOPEN;
        /** For a standard output unit: the stream that receives each record as it ends, or null. */
        java.io.PrintStream live;
        /** The unit whose stream is flushed before this unit writes (standard output, for errors). */
        Unit before;
    }

    /** A failure that ends the program as a violated run-time rule does (RANINT with a bad range). */
    public static final class Failure extends RuntimeException {
        public Failure(String message) {
            super(message, null, false, false);
        }
    }

    private final Machine m;
    private final Unit[] units = new Unit[64];
    private final List<String> args;
    /** The directory against which relative file names are resolved; null for the process directory. */
    private final Path workDir;
    /** The state of the random number generator (RANDOM, RANINT, RANSET): from 1 to 2**31-2. */
    private long state = INITIAL_STATE;
    /** The time the program started (ELAPSE), from System.nanoTime. */
    private final long started = System.nanoTime();
    /** The procedures of the supplied compool J73BUS for this run (docs/runtime-bus.md). */
    private final Bus bus = new Bus();

    public Io(Machine machine, Supplier<String> stdin, List<String> args, Path workDir, StringBuilder stdout,
            StringBuilder stderr) {
        this.m = machine;
        this.workDir = workDir;
        this.args = List.copyOf(args);
        for (int i = 0; i < units.length; i++) {
            units[i] = new Unit();
        }
        Unit err = units[SYSERR];
        err.output = true;
        err.standard = true;
        err.text = stderr;
        err.status = NORM;
        Unit inp = units[SYSIN];
        inp.input = true;
        inp.standard = true;
        inp.source = stdin;
        inp.status = NORM;
        Unit out = units[SYSOUT];
        out.output = true;
        out.standard = true;
        out.text = stdout;
        out.status = NORM;
    }

    /**
     * Sends the records of standard output and standard error to streams as they end, rather than
     * collecting them in the builders given to the constructor. A record written to standard error
     * first flushes standard output, so the two keep their order on a terminal.
     */
    public void live(java.io.PrintStream stdout, java.io.PrintStream stderr) {
        units[SYSOUT].live = stdout;
        units[SYSERR].live = stderr;
        units[SYSERR].before = units[SYSOUT];
    }

    // ================================================================== helpers

    /** Reads the records of an input file into a unit and positions it before the first one. */
    private static void load(Unit u, String text) {
        u.records = records(text);
        u.openEnd = !text.isEmpty() && text.charAt(text.length() - 1) != '\n';
        u.next = 0;
        u.scanning = null;
        u.terminated = false;
    }

    private static List<String> records(String text) {
        List<String> out = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int nl = text.indexOf('\n', start);
            if (nl < 0) {
                out.add(text.substring(start));
                break;
            }
            int end = nl > start && text.charAt(nl - 1) == '\r' ? nl - 1 : nl;
            out.add(text.substring(start, end));
            start = nl + 1;
        }
        return out;
    }

    /** An integer argument as an {@code int}, saturated. */
    public static int clamp(long v) {
        return v > Integer.MAX_VALUE ? Integer.MAX_VALUE : v < Integer.MIN_VALUE ? Integer.MIN_VALUE : (int) v;
    }

    private static String stripTrailing(String s) {
        int e = s.length();
        while (e > 0 && s.charAt(e - 1) == ' ') {
            e--;
        }
        return s.substring(0, e);
    }

    private Unit unit(long v) {
        Unit u = units[clamp(v) & 63];
        if (u.source != null) {
            String text = u.source.get();
            load(u, text == null ? "" : text);
            u.source = null;
        }
        return u;
    }

    /** Appends text to the current output record of a unit (V(BUF) beyond MAXREC characters). */
    private static void append(Unit u, String s) {
        if (!u.output) {
            u.status = NOTOPEN;
            return;
        }
        int room = MAXREC - u.record.length();
        if (s.length() > room) {
            u.record.append(s, 0, Math.max(room, 0));
            u.status = BUF;
            return;
        }
        u.record.append(s);
        u.status = NORM;
    }

    /** A field of WIDTH characters (docs/runtime-io.md, edited output); null for a negative width. */
    private static String field(String text, int width) {
        if (width < 0) {
            return null;
        }
        if (width == 0) {
            return text;
        }
        if (text.length() > width) {
            return "*".repeat(width);
        }
        return " ".repeat(width - text.length()) + text;
    }

    private static void edit(Unit u, String text, int width) {
        if (!u.output) {
            u.status = NOTOPEN;
            return;
        }
        String f = field(text, width);
        if (f == null) {
            u.status = DATA;
            return;
        }
        append(u, f);
    }

    private static void endRecord(Unit u) {
        if (u.live != null) {
            if (u.before != null && u.before.live != null) {
                u.before.live.flush();
            }
            u.live.append(u.record).append('\n');
        } else {
            u.text.append(u.record).append('\n');
        }
        u.record.setLength(0);
    }

    private static void flush(Unit u) {
        if (u.live != null) {
            if (u.before != null && u.before.live != null) {
                u.before.live.flush();
            }
            u.live.append(u.record);
            u.record.setLength(0);
            u.live.flush();
            return;
        }
        if (u.record.length() > 0) {
            u.text.append(u.record);
            u.record.setLength(0);
        }
        if (u.path != null) {
            try {
                Files.writeString(u.path, u.text, StandardCharsets.ISO_8859_1);
            } catch (IOException e) {
                u.status = ERROR;
            }
        }
    }

    /** The procedures of J73BUS for this run. */
    public Bus bus() {
        return bus;
    }

    /**
     * Shuts every open unit at the end of the program (docs/runtime-io.md) and closes the device
     * of J73BUS (docs/runtime-bus.md).
     */
    public void finish() {
        for (Unit u : units) {
            if (u.output) {
                flush(u);
            }
        }
        bus.finish();
    }

    /** The number of binary digits to which a floating value of the given precision is rounded. */
    private int floatDigits(int precision) {
        return Math.max(m.implFloat(precision), precision);
    }

    // ================================================================== the routines

    public int fstat(long unit) {
        return unit(unit).status;
    }

    public void openin(long unit, String name) {
        open(unit(unit), name, true);
    }

    public void openout(long unit, String name) {
        open(unit(unit), name, false);
    }

    public void shutin(long unit) {
        Unit u = unit(unit);
        if (u.standard) {
            u.status = ERROR;
        } else if (!u.input) {
            u.status = NOTOPEN;
        } else {
            u.input = false;
            u.records = List.of();
            u.scanning = null;
            u.terminated = false;
            u.status = NORM;
        }
    }

    public void shutout(long unit) {
        Unit u = unit(unit);
        if (u.standard) {
            u.status = ERROR;
        } else if (!u.output) {
            u.status = NOTOPEN;
        } else {
            u.status = NORM;
            flush(u);
            u.output = false;
            u.path = null;
        }
    }

    public void rewind(long unit) {
        Unit u = unit(unit);
        if (u.standard) {
            u.status = ERROR;
        } else if (!u.input) {
            u.status = NOTOPEN;
        } else {
            u.next = 0;
            u.scanning = null;
            u.terminated = false;
            u.status = NORM;
        }
    }

    /** INPUT: the next record, at most MAXREC characters, or null if there is none (status set). */
    public String input(long unit) {
        Unit u = unit(unit);
        u.terminated = false;
        if (!u.input) {
            u.status = NOTOPEN;
            return null;
        }
        u.scanning = null;
        if (u.next >= u.records.size()) {
            u.status = EOF;
            return null;
        }
        String r = u.records.get(u.next++);
        u.terminated = !(u.openEnd && u.next == u.records.size());
        u.status = r.length() > MAXREC ? BUF : NORM;
        return r.length() > MAXREC ? r.substring(0, MAXREC) : r;
    }

    public boolean rectrm(long unit) {
        return unit(unit).terminated;
    }

    public void output(long unit, String record, long length) {
        Unit u = unit(unit);
        if (!u.output) {
            u.status = NOTOPEN;
            return;
        }
        if (length < 0 || length > MAXREC) {
            u.status = DATA;
            return;
        }
        append(u, record.substring(0, (int) length));
        int st = u.status;
        endRecord(u);
        u.status = st;
    }

    public void puta(long unit, String text, long width) {
        Unit u = unit(unit);
        int w = clamp(width);
        if (!u.output) {
            u.status = NOTOPEN;
        } else if (w < 0) {
            u.status = DATA;
        } else if (w == 0) {
            append(u, stripTrailing(text));
        } else {
            append(u, w <= text.length() ? text.substring(0, w) : text + " ".repeat(w - text.length()));
        }
    }

    public void puti(long unit, long value, long width) {
        edit(unit(unit), Long.toString(value), clamp(width));
    }

    public void putf(long unit, BigDecimal value, long width, long digits) {
        Unit u = unit(unit);
        if (digits < 0 || digits > 30) {
            u.status = u.output ? DATA : NOTOPEN;
            return;
        }
        edit(u, fixedNotation(value, (int) digits), clamp(width));
    }

    public void pute(long unit, BigDecimal value, long width, long digits) {
        Unit u = unit(unit);
        if (digits < 0 || digits > 30) {
            u.status = u.output ? DATA : NOTOPEN;
            return;
        }
        edit(u, scientific(value, (int) digits), clamp(width));
    }

    public void putb(long unit, long bits, long bead, long width) {
        Unit u = unit(unit);
        if (!u.output) {
            u.status = NOTOPEN;
            return;
        }
        if (bead < 1 || bead > 5 || width < 0) {
            u.status = DATA;
            return;
        }
        append(u, beads(bits, (int) bead, clamp(width)));
    }

    public void putx(long unit, long count) {
        Unit u = unit(unit);
        if (!u.output) {
            u.status = NOTOPEN;
        } else if (count < 0) {
            u.status = DATA;
        } else {
            append(u, " ".repeat((int) Math.min(count, MAXREC + 1)));
        }
    }

    public void putt(long unit, long column) {
        Unit u = unit(unit);
        if (!u.output) {
            u.status = NOTOPEN;
            return;
        }
        long n = column - 1 - u.record.length();
        append(u, n > 0 ? " ".repeat((int) Math.min(n, MAXREC + 1)) : "");
    }

    public void endrec(long unit) {
        Unit u = unit(unit);
        if (!u.output) {
            u.status = NOTOPEN;
            return;
        }
        endRecord(u);
        u.status = NORM;
    }

    /** GETI: the next integer of free-format input, or 0 (the status tells which). */
    public long geti(long unit) {
        Unit u = unit(unit);
        String tok = token(u);
        if (tok == null) {
            return 0;
        }
        if (!INTEGER.matcher(tok).matches()) {
            u.status = DATA;
            return 0;
        }
        BigInteger v = new BigInteger(tok.startsWith("+") ? tok.substring(1) : tok);
        if (!Machine.inRange(new Type.Int(true, m.maxIntSize), v)) {
            u.status = DATA;
            return 0;
        }
        u.status = NORM;
        return v.longValue();
    }

    /** GETF: the next number of free-format input, rounded to FLOATPRECISION, or 0. */
    public BigDecimal getf(long unit) {
        return getNumber(unit(unit), m.floatPrecision);
    }

    /** GETD: the next number of free-format input, rounded to MAXFLOATPRECISION, or 0. */
    public BigDecimal getd(long unit) {
        return getNumber(unit(unit), m.maxFloatPrecision);
    }

    public int argcnt() {
        return args.size();
    }

    /** GETARG: the argument with the given index (from 1), or null. */
    public String getarg(long index) {
        return index < 1 || index > args.size() ? null : args.get((int) index - 1);
    }

    /** RANDOM: the next number of the generator, rounded toward zero to FLOATPRECISION. */
    public BigDecimal random() {
        step();
        BigDecimal q = BigDecimal.valueOf(state).divide(BigDecimal.valueOf(MODULUS), new MathContext(60, RoundingMode.DOWN));
        return Machine.roundFloat(q, floatDigits(m.floatPrecision), 'Z');
    }

    /** RANINT: the next number of the generator in the range from LOW to HIGH. */
    public long ranint(long low, long high) {
        BigInteger n = BigInteger.valueOf(high).subtract(BigInteger.valueOf(low)).add(BigInteger.ONE);
        if (n.signum() <= 0) {
            throw new Failure("RANINT(" + low + ", " + high + "): the range is empty");
        }
        if (n.compareTo(BigInteger.valueOf(MODULUS - 1)) > 0) {
            throw new Failure("RANINT(" + low + ", " + high + "): the range has more than 2**31-2 values");
        }
        step();
        return low + (state - 1) * n.longValueExact() / (MODULUS - 1);
    }

    public void ranset(BigInteger value) {
        state = 1 + value.mod(BigInteger.valueOf(MODULUS - 1)).longValue();
    }

    /** ELAPSE: the seconds since the program started, rounded toward zero to FLOATPRECISION. */
    public BigDecimal elapse() {
        BigDecimal seconds = BigDecimal.valueOf(Math.max(0, System.nanoTime() - started), 9);
        return Machine.roundFloat(seconds, floatDigits(m.floatPrecision), 'Z');
    }

    public String getdat() {
        LocalDateTime now = LocalDateTime.now();
        return String.format("%04d%02d%02d", now.getYear(), now.getMonthValue(), now.getDayOfMonth());
    }

    public String gettim() {
        LocalDateTime now = LocalDateTime.now();
        return String.format("%02d%02d%02d", now.getHour(), now.getMinute(), now.getSecond());
    }

    /** One step of the generator of RANDOM and RANINT: 16807 times the state, modulo 2**31-1. */
    private void step() {
        state = state * MULTIPLIER % MODULUS;
    }

    private BigDecimal getNumber(Unit u, int precision) {
        String tok = token(u);
        if (tok == null) {
            return BigDecimal.ZERO;
        }
        if (!NUMBER.matcher(tok).matches()) {
            u.status = DATA;
            return BigDecimal.ZERO;
        }
        BigDecimal v = new BigDecimal(tok.startsWith("+") ? tok.substring(1) : tok);
        BigDecimal r = Machine.roundFloat(v, floatDigits(precision), 'N');
        if (!m.inFloatRange(r, precision)) {
            u.status = DATA;
            return BigDecimal.ZERO;
        }
        u.status = NORM;
        return r;
    }

    private void open(Unit u, String name, boolean input) {
        if (u.standard || u.input || u.output) {
            u.status = ERROR;
            return;
        }
        Path p;
        try {
            p = Path.of(stripTrailing(name));
            if (workDir != null) {
                p = workDir.resolve(p);
            }
        } catch (RuntimeException e) {
            u.status = NOFILE;
            return;
        }
        try {
            if (input) {
                load(u, Files.readString(p, StandardCharsets.ISO_8859_1));
                u.input = true;
            } else {
                Files.writeString(p, "", StandardCharsets.ISO_8859_1);
                u.text = new StringBuilder();
                u.record.setLength(0);
                u.path = p;
                u.output = true;
            }
            u.status = NORM;
        } catch (IOException | RuntimeException e) {
            u.status = NOFILE;
        }
    }

    /**
     * The next field of free-format input: skips blanks, commas and record ends; returns null (and
     * sets the status) if the unit is not open for input or the input is exhausted.
     */
    private static String token(Unit u) {
        if (!u.input) {
            u.status = NOTOPEN;
            return null;
        }
        while (true) {
            if (u.scanning == null) {
                if (u.next >= u.records.size()) {
                    u.status = EOF;
                    return null;
                }
                u.scanning = u.records.get(u.next++);
                u.pos = 0;
            }
            String r = u.scanning;
            while (u.pos < r.length() && (r.charAt(u.pos) == ' ' || r.charAt(u.pos) == ',')) {
                u.pos++;
            }
            if (u.pos >= r.length()) {
                u.scanning = null;
                continue;
            }
            int start = u.pos;
            while (u.pos < r.length() && r.charAt(u.pos) != ' ' && r.charAt(u.pos) != ',') {
                u.pos++;
            }
            return r.substring(start, u.pos);
        }
    }

    // ================================================================== conversions to text

    /** Fixed-point notation, rounded half away from zero (PUTF). */
    public static String fixedNotation(BigDecimal v, int digits) {
        BigDecimal r = v.setScale(digits, RoundingMode.HALF_UP);
        String s = r.abs().toPlainString();
        return r.signum() < 0 ? "-" + s : s;
    }

    /** Scientific notation, as in -1.2346E+03 (PUTE). */
    public static String scientific(BigDecimal v, int digits) {
        if (v.signum() == 0) {
            return "0" + (digits > 0 ? "." + "0".repeat(digits) : "") + "E+00";
        }
        BigDecimal r = v.abs().round(new MathContext(digits + 1, RoundingMode.HALF_UP));
        int exponent = r.precision() - r.scale() - 1;
        String d = r.unscaledValue().toString();
        if (d.length() < digits + 1) {
            d = d + "0".repeat(digits + 1 - d.length());
        } else if (d.length() > digits + 1) {
            d = d.substring(0, digits + 1);
        }
        StringBuilder sb = new StringBuilder();
        if (v.signum() < 0) {
            sb.append('-');
        }
        sb.append(d.charAt(0));
        if (digits > 0) {
            sb.append('.').append(d, 1, digits + 1);
        }
        sb.append('E').append(exponent < 0 ? '-' : '+');
        String e = Integer.toString(Math.abs(exponent));
        if (e.length() < 2) {
            sb.append('0');
        }
        return sb.append(e).toString();
    }

    /** A bit string of MAXBIT bits as beads (PUTB). */
    public static String beads(long bits, int bead, int width) {
        int count = (MAXBIT + bead - 1) / bead;
        StringBuilder sb = new StringBuilder();
        for (int i = count - 1; i >= 0; i--) {
            int shift = i * bead;
            int d = shift >= 64 ? 0 : (int) (bits >>> shift) & ((1 << bead) - 1);
            sb.append(BEADS.charAt(d));
        }
        String all = sb.toString();
        if (width == 0) {
            String t = all.replaceFirst("^0+", "");
            return t.isEmpty() ? "0" : t;
        }
        if (width >= all.length()) {
            return "0".repeat(width - all.length()) + all;
        }
        String lost = all.substring(0, all.length() - width);
        if (!lost.chars().allMatch(c -> c == '0')) {
            return "*".repeat(width);
        }
        return all.substring(all.length() - width);
    }
}
