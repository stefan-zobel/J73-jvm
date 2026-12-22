#!/usr/bin/env python3
"""Run the examples of the guide with J73-jvm, and check or record their output.

Usage:
  run_examples.py [--java JAVA] [--record] [NAME ...]
  run_examples.py --extract DIR

An example lives in manual/examples/CHAPTER/.  It is either a program
NAME.jov without a configuration, which is run as

  j73 run --profile mil1750a.properties NAME.jov

or a session NAME.cfg, a file of lines "key: value" (lines that begin with
# are comments):

  command: j73 ARGS      a command of the session, run in the order given;
  command: java ARGS     "j73" stands for java -jar target/j73-jvm.jar, the
                         tool that scripts/j73 starts.  In a java command,
                         j73-jvm.jar after -jar or in a class path is that
                         jar, and ":" in a class path is the path separator
                         of the host.
                         Without a command line, the session runs NAME.jov
                         as above
  files: NAMES           further files of the directory that the session
                         needs (compools, procedure modules, profiles,
                         input); NAME.jov is always included
  stdin: NAME            the standard input of every command
  exit: N                the exit status the last command must give
                         (default 0)
  compare: no            the output differs from run to run (it shows the
                         time, say): the example is run and its exit
                         status checked, but its output is neither
                         compared nor recorded
  mask: REGEX -> TEXT    replace every match of the regular expression in
                         the output by TEXT before it is compared or
                         recorded, for parts that change from run to run
                         (a time in milliseconds, say)
  device: DIR            compile the Java sources of the subdirectory DIR
                         against the jar of J73-jvm, with javac next to the
                         java launcher, and write them with the other
                         files of DIR (the service file under META-INF) to
                         DIR.jar in the directory of the run, where a
                         command can name it in a class path
  engines: one           the output depends on the engine (it shows the
                         difference, or uses --backend or compile):
                         ManualExampleTest does not run it again with the
                         interpreter.  run_examples.py ignores the key

Every example runs in a new temporary directory that holds its files and
the profiles of testdata/profiles, so that commands and messages name
files without a directory.  A program that is named in the files of a
session is not run on its own.

The recorded output NAME.out of a program is its standard output and
standard error, in the order they were written.  The recorded output of a
session also shows each command line, as "$ j73 ARGS", and after a command
that ends with a status other than 0 the line "$ echo $?" and the status.
The outputs are part of the guide: the typeset text shows them, so the
guide can be built without running J73-jvm.  Without --record, the outputs
are compared with the recorded ones; with --record they are written.

The run also checks that every reference \\bigbook{N}{TITLE} in chapters/
names chapter N of the book "JOVIAL (J73) in Modern Terms" (../../book)
by its title, that the implementation parameters of the listing style in
preamble.tex are those of org.j73.sema.MachineParameters, that every
program shown uses names of J73IO, J73BUS and mathematical functions only
after a mark \\explains{NAME,...} names them, and that target/j73-jvm.jar is
newer than the sources.

--extract DIR writes the listing of every program to DIR (same relative
path): the whole program, or, if it contains lines " begin excerpt " and
" end excerpt ", only the lines between them (several excerpts are joined
with an empty line), with the common indentation removed.  It also writes
DIR/machines/params.tex, the table of implementation parameters, from the
recorded outputs machines/params-PROFILE.out and the profiles, and
DIR/errors/runtime.tex, the table of the constraints checked at run time,
from docs/constraints.tsv and testdata/spec/clauses.tsv.  It runs
nothing.
"""
import argparse, difflib, os, re, shutil, subprocess, sys, tempfile

MANUAL = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ROOT = os.path.dirname(MANUAL)
EXAMPLES = os.path.join(MANUAL, "examples")
CHAPTERS = os.path.join(MANUAL, "chapters")
PROFILES = os.path.join(ROOT, "testdata", "profiles")
JAR = os.path.join(ROOT, "target", "j73-jvm.jar")
BOOK = os.path.join(os.path.dirname(ROOT), "book")
TIMEOUT = 120
# The profiles of the parameter table, in the order of its columns.
TABLE_PROFILES = ["j73-32", "mil1750a", "pm16"]


def config(path):
    """The configuration of a session: a dict of lists of values."""
    cfg = {}
    with open(path, encoding="utf-8") as f:
        for n, line in enumerate(f, 1):
            line = line.rstrip("\n")
            if not line.strip() or line.startswith("#"):
                continue
            if ":" not in line:
                sys.exit(f"{path}:{n}: not a line 'key: value'")
            key, value = line.split(":", 1)
            key = key.strip()
            if key not in ("command", "files", "stdin", "exit", "compare", "mask", "engines",
                           "device"):
                sys.exit(f"{path}:{n}: unknown key {key}")
            cfg.setdefault(key, []).append(value.strip())
    return cfg


def examples():
    """All examples: (chapter, name, cfg or None), and the names used as files."""
    found, used = [], set()
    for chapter in sorted(os.listdir(EXAMPLES)):
        d = os.path.join(EXAMPLES, chapter)
        if not os.path.isdir(d):
            continue
        names = sorted(os.listdir(d))
        for f in names:
            if f.endswith(".cfg"):
                cfg = config(os.path.join(d, f))
                for value in cfg.get("files", []):
                    for name in value.split():
                        used.add(os.path.join(chapter, name))
                found.append((chapter, f[:-4], cfg))
        sessions = {f[:-4] for f in names if f.endswith(".cfg")}
        for f in names:
            if f.endswith(".jov") and f[:-4] not in sessions:
                found.append((chapter, f[:-4], None))
    return [e for e in found if e[2] is not None or os.path.join(e[0], e[1] + ".jov") not in used]


def run_example(java, chapter, name, cfg):
    """Runs an example; returns its output as the guide shows it."""
    d = os.path.join(EXAMPLES, chapter)
    session = cfg is not None and "command" in cfg
    cfg = cfg or {}
    commands = cfg.get("command") or [f"j73 run --profile mil1750a.properties {name}.jov"]
    files = [n for v in cfg.get("files", []) for n in v.split()]
    if os.path.exists(os.path.join(d, name + ".jov")):
        files.append(name + ".jov")
    out = []
    status = 0
    with tempfile.TemporaryDirectory(prefix="j73-manual-") as tmp:
        for p in os.listdir(PROFILES):
            if p.endswith(".properties"):
                shutil.copy(os.path.join(PROFILES, p), tmp)
        for f in files:
            shutil.copy(os.path.join(d, f), tmp)
        for device in cfg.get("device", []):
            problem = build_device(java, os.path.join(d, device), os.path.join(tmp, device + ".jar"))
            if problem:
                return None, f"{chapter}/{name}: {problem}"
        stdin = cfg.get("stdin", [None])[0]
        for command in commands:
            words = command.split()
            if words[0] == "j73":
                argv = [java, "-jar", JAR] + words[1:]
            elif words[0] == "java":
                argv = [java]
                for i, w in enumerate(words[1:]):
                    if i > 0 and words[i] in ("-cp", "-classpath"):
                        parts = [JAR if p == "j73-jvm.jar" else p for p in w.split(":")]
                        w = os.pathsep.join(parts)
                    elif i > 0 and words[i] == "-jar" and w == "j73-jvm.jar":
                        w = JAR
                    argv.append(w)
            else:
                sys.exit(f"{chapter}/{name}: a command begins with j73 or java: {command}")
            data = open(os.path.join(d, stdin), "rb").read() if stdin else b""
            try:
                r = subprocess.run(argv, cwd=tmp, input=data, stdout=subprocess.PIPE,
                                   stderr=subprocess.STDOUT, timeout=TIMEOUT)
            except subprocess.TimeoutExpired:
                return None, f"{chapter}/{name}: timed out"
            text = r.stdout.decode("utf-8").replace("\r\n", "\n")
            for m in cfg.get("mask", []):
                pattern, replacement = m.split(" -> ", 1)
                text = re.sub(pattern, replacement, text)
            status = r.returncode
            if session:
                out.append("$ " + command + "\n")
            out.append(text)
            if session and status != 0:
                if text and not text.endswith("\n"):
                    out.append("\n")
                out.append("$ echo $?\n" + str(status) + "\n")
    expected = int(cfg.get("exit", ["0"])[0])
    if status != expected:
        return "".join(out), f"{chapter}/{name}: exit status {status}, expected {expected}"
    return "".join(out), None


def build_device(java, source, jar):
    """Compiles the Java sources of the directory SOURCE against the jar of
    J73-jvm and writes them, with the other files of the directory (the
    service file under META-INF), to JAR.  Returns a problem or None."""
    import zipfile
    javac = os.path.join(os.path.dirname(java), "javac") if os.path.dirname(java) else "javac"
    classes = jar + ".classes"
    sources, others = [], []
    for base, _, names in os.walk(source):
        for n in names:
            (sources if n.endswith(".java") else others).append(os.path.join(base, n))
    r = subprocess.run([javac, "-cp", JAR, "-d", classes] + sorted(sources),
                       stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if r.returncode != 0:
        return "javac failed:\n" + r.stdout.decode("utf-8", "replace")
    with zipfile.ZipFile(jar, "w") as z:
        for base, _, names in os.walk(classes):
            for n in sorted(names):
                path = os.path.join(base, n)
                z.write(path, os.path.relpath(path, classes).replace(os.sep, "/"))
        for path in sorted(others):
            z.write(path, os.path.relpath(path, source).replace(os.sep, "/"))
    return None


def book_chapters():
    """The titles of the chapters of the big book, by number."""
    with open(os.path.join(BOOK, "book.tex"), encoding="utf-8") as f:
        text = f.read()
    main = text.split("\\mainmatter", 1)[1].split("\\appendix", 1)[0]
    titles = {}
    for n, inc in enumerate(re.findall(r"\\include\{([^}]*)\}", main), 1):
        with open(os.path.join(BOOK, inc + ".tex"), encoding="utf-8") as f:
            m = re.search(r"\\chapter\{([^}]*)\}", f.read())
        titles[n] = m.group(1) if m else None
    return titles


def check_references():
    titles = book_chapters()
    problems = []
    for f in sorted(os.listdir(CHAPTERS)):
        if not f.endswith(".tex"):
            continue
        with open(os.path.join(CHAPTERS, f), encoding="utf-8") as fh:
            text = fh.read()
        for m in re.finditer(r"\\bigbook\{(\d+)\}\{([^}]*)\}", text):
            n, title = int(m.group(1)), m.group(2)
            if titles.get(n) != title:
                problems.append(f"chapters/{f}: \\bigbook{{{n}}}{{{title}}}, but chapter {n} "
                                f"of the book is {titles.get(n)!r}")
    return problems


def check_parameter_words():
    """The implementation parameters of the listing style (class 2 of the
    language J73 in preamble.tex) must be those the semantic analysis knows."""
    with open(os.path.join(MANUAL, "preamble.tex"), encoding="utf-8") as f:
        m = re.search(r"morekeywords=\[2\]\{([^}]*)\}", f.read())
    style = set(re.findall(r"[A-Z]+", m.group(1)))
    src = os.path.join(ROOT, "src", "main", "java", "org", "j73", "sema", "MachineParameters.java")
    with open(src, encoding="utf-8") as f:
        text = f.read()
    scalars = re.search(r"SCALARS = Set\.of\((.*?)\);", text, re.S).group(1)
    functions = re.search(r"FUNCTIONS = Map\.ofEntries\((.*?)\);", text, re.S).group(1)
    known = set(re.findall(r'"([A-Z]+)"', scalars)) | set(re.findall(r'"([A-Z]+)"', functions))
    problems = []
    if style != known:
        problems.append("preamble.tex: the implementation parameters of the listing style differ "
                        f"from MachineParameters: missing {sorted(known - style)}, "
                        f"unknown {sorted(style - known)}")
    return problems


def environment_names():
    """The names a program can use without declaring them: the declarations
    of the supplied compools J73IO and J73BUS (types, constants, procedures
    and the values of their status types) and the mathematical functions of
    org.j73.sema.MachineSpecific."""
    names = set()
    for lib in ("J73IO", "J73BUS"):
        path = os.path.join(ROOT, "src", "main", "resources", "org", "j73", "lib", lib + ".jov")
        with open(path, encoding="utf-8") as f:
            text = f.read()
        names |= set(re.findall(r"^(?:TYPE|CONSTANT ITEM|REF PROC)\s+([A-Z][A-Z0-9]*)", text, re.M))
        for status in re.findall(r"^TYPE [A-Z]+ STATUS \((.*?)\);", text, re.M | re.S):
            names |= {f"V({v})" for v in re.findall(r"V\(([A-Z]+)\)", status)}
    src = os.path.join(ROOT, "src", "main", "java", "org", "j73", "sema", "MachineSpecific.java")
    with open(src, encoding="utf-8") as f:
        java = f.read()
    names |= set(re.findall(r'"([A-Z][A-Z0-9]*)"', java))
    return names


def used_names(program, known):
    """The names of KNOWN that the listing of a program uses."""
    text = re.sub(r"(?<![A-Za-z0-9$'])'(?:[^']|'')*'", " ", program)   # character literals
    text = re.sub(r'"[^"]*"|%[^%]*%', " ", text)                         # comments
    words = set(re.findall(r"[A-Za-z$][A-Za-z0-9$']*", text))
    words |= {"V(" + v + ")" for v in re.findall(r"V\s*\(\s*([A-Z][A-Z0-9]*)\s*\)", text)}
    return words & known


def check_explained():
    r"""Every program shown (\program, \example) may use a name of the
    environment only if a mark \explains{NAME,...} names it before the
    program, or after it but before the next program or heading: the text
    may explain a listing right after it.  Every mark must name names of
    the environment, and every name of the environment must be explained
    somewhere."""
    known = environment_names()
    with open(os.path.join(MANUAL, "book.tex"), encoding="utf-8") as f:
        order = re.findall(r"\\include\{chapters/([^}]*)\}", f.read())
    explained, pending, problems = set(), [], []

    def settle():
        for where, name, names in pending:
            missing = names - explained
            if missing:
                problems.append(f"{where}: {name} uses {', '.join(sorted(missing))} "
                                "before the guide explains it")
        pending.clear()

    for chapter in order:
        with open(os.path.join(CHAPTERS, chapter + ".tex"), encoding="utf-8") as f:
            text = f.read()
        marks = r"\\explains\{([^}]*)\}|\\(?:program|example)\{([^}]*)\}|\\(?:chapter|section|subsection)\*?\{"
        for m in re.finditer(marks, text):
            where = f"chapters/{chapter}.tex:{text.count(chr(10), 0, m.start()) + 1}"
            if m.group(1) is not None:
                names = {n.strip() for n in m.group(1).split(",")}
                for n in sorted(names - known):
                    problems.append(f"{where}: \\explains names {n}, which is not a name "
                                    "of J73IO, J73BUS or a mathematical function")
                explained |= names
                continue
            settle()
            if m.group(2) is not None:
                with open(os.path.join(EXAMPLES, m.group(2) + ".jov"), encoding="utf-8") as f:
                    pending.append((where, m.group(2), used_names(excerpt(f.read()), known)))
        settle()
    for n in sorted(known - explained):
        problems.append(f"the guide explains {n} nowhere (no \\explains)")
    return problems

def check_jar():
    if not os.path.exists(JAR):
        sys.exit(f"{JAR} is missing; build it with ./mvnw -o -q package -DskipTests")
    jar_time = os.path.getmtime(JAR)
    for base, _, files in os.walk(os.path.join(ROOT, "src", "main")):
        for f in files:
            if os.path.getmtime(os.path.join(base, f)) > jar_time:
                sys.exit(f"{JAR} is older than {os.path.join(base, f)}; "
                         "build it with ./mvnw -o -q package -DskipTests")


def excerpt(text):
    """The listing of a program: its excerpts, or the whole program."""
    lines = text.split("\n")
    if text.endswith("\n"):
        lines.pop()
    if not any(l.strip() == '" begin excerpt "' for l in lines):
        return "\n".join(lines) + "\n"
    parts, current = [], None
    for l in lines:
        if l.strip() == '" begin excerpt "':
            current = []
        elif l.strip() == '" end excerpt "':
            parts.append(current)
            current = None
        elif current is not None:
            current.append(l)
    out = []
    for p in parts:
        indent = min((len(l) - len(l.lstrip()) for l in p if l.strip()), default=0)
        if out:
            out.append("")
        out.extend(l[indent:] for l in p)
    return "\n".join(out) + "\n"


def profile_values(name, seen=()):
    """The values of a profile, with extends resolved."""
    values = {}
    with open(os.path.join(PROFILES, name + ".properties"), encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line and not line.startswith("#") and "=" in line:
                k, v = line.split("=", 1)
                values[k.strip()] = v.strip()
    if "extends" in values:
        base = profile_values(values.pop("extends"))
        base.update(values)
        values = base
    return values


def tex(s):
    return s.replace("\\", "\\textbackslash{}").replace("_", "\\_").replace("#", "\\#") \
            .replace("&", "\\&").replace("%", "\\%").replace("$", "\\$")


def params_table():
    """The LaTeX table of the implementation parameters of the profiles."""
    columns = []
    for p in TABLE_PROFILES:
        path = os.path.join(EXAMPLES, "machines", f"params-{p}.out")
        with open(path, encoding="utf-8") as f:
            rows = [l.split(" ", 1) for l in f.read().splitlines() if l and not l.startswith("$")]
        columns.append(dict(rows))
    names = list(columns[0])
    profiles = [profile_values(p) for p in TABLE_PROFILES]
    out = ["\\begin{center}\\small",
           "\\begin{tabular}{l" + "r" * len(TABLE_PROFILES) + "}",
           "\\toprule",
           "Parameter & " + " & ".join(f"\\texttt{{{p}}}" for p in TABLE_PROFILES) + " \\\\",
           "\\midrule"]
    for n in names:
        out.append(f"\\texttt{{{tex(n)}}} & " + " & ".join(tex(c[n]) for c in columns) + " \\\\")
    out.append("\\midrule")
    for key in ("IMPLINTSIZE", "IMPLFLOATPRECISION", "IMPLFIXEDPRECISION", "BYTEPOS",
                "FLOATFORMAT"):
        out.append(f"\\texttt{{{key}}} & "
                   + " & ".join(f"\\texttt{{{tex(v[key].replace(',', ', '))}}}" for v in profiles)
                   + " \\\\")
    out += ["\\bottomrule", "\\end{tabular}", "\\end{center}", ""]
    return "\n".join(out)


def runtime_table():
    """The LaTeX table of the constraints that are checked while a program
    runs: the rows of class runtime in docs/constraints.tsv, with the text
    of each constraint from testdata/spec/clauses.tsv."""
    import csv
    with open(os.path.join(ROOT, "docs", "constraints.tsv"), encoding="utf-8", newline="") as f:
        ids = [r["id"] for r in csv.DictReader(f, delimiter="\t") if r["class"] == "runtime"]
    with open(os.path.join(ROOT, "testdata", "spec", "clauses.tsv"), encoding="utf-8", newline="") as f:
        texts = {r["id"]: r["text"] for r in csv.DictReader(f, delimiter="\t")}
    out = ["\\begin{longtable}{@{}>{\\raggedright}p{0.13\\linewidth}"
           ">{\\raggedright\\arraybackslash}p{0.82\\linewidth}@{}}",
           "\\toprule", "Constraint & Rule of the standard \\\\", "\\midrule", "\\endhead"]
    for i in ids:
        text = texts[i].replace("`", "")
        parts = re.split(r"(<[a-zA-Z-]+>)", text)
        text = "".join("\\emph{" + tex(s[1:-1]) + "}" if s.startswith("<") else tex(s) for s in parts)
        out.append(f"\\texttt{{{i}}} & {text} \\\\")
    out += ["\\bottomrule", "\\end{longtable}", ""]
    return "\n".join(out)


def extract(target):
    for chapter, name in all_programs():
        src = os.path.join(EXAMPLES, chapter, name + ".jov")
        os.makedirs(os.path.join(target, chapter), exist_ok=True)
        with open(src, encoding="utf-8") as f:
            text = f.read()
        with open(os.path.join(target, chapter, name + ".jov"), "w", encoding="utf-8",
                  newline="\n") as f:
            f.write(excerpt(text))
    os.makedirs(os.path.join(target, "machines"), exist_ok=True)
    with open(os.path.join(target, "machines", "params.tex"), "w", encoding="utf-8",
              newline="\n") as f:
        f.write(params_table())
    os.makedirs(os.path.join(target, "errors"), exist_ok=True)
    with open(os.path.join(target, "errors", "runtime.tex"), "w", encoding="utf-8",
              newline="\n") as f:
        f.write(runtime_table())


def all_programs():
    """Every program of the examples directory, as (chapter, name)."""
    out = []
    for chapter in sorted(os.listdir(EXAMPLES)):
        d = os.path.join(EXAMPLES, chapter)
        if os.path.isdir(d):
            out += [(chapter, f[:-4]) for f in sorted(os.listdir(d)) if f.endswith(".jov")]
    return out


def main():
    ap = argparse.ArgumentParser(description="Run the examples of the guide.")
    ap.add_argument("--java", default=None, help="the java launcher (default: J73_JDK or JAVA_HOME, else java)")
    ap.add_argument("--record", action="store_true", help="write the outputs instead of comparing")
    ap.add_argument("--extract", metavar="DIR", help="write the listings and tables to DIR")
    ap.add_argument("names", nargs="*", help="examples to run, as CHAPTER/NAME (default: all)")
    args = ap.parse_args()
    if args.extract:
        extract(args.extract)
        return 0
    java = args.java
    if java is None:
        home = os.environ.get("J73_JDK") or os.environ.get("JAVA_HOME")
        java = os.path.join(home, "bin", "java") if home else "java"
    check_jar()
    failures = check_references() + check_parameter_words() + check_explained()
    count = 0
    for chapter, name, cfg in examples():
        if args.names and f"{chapter}/{name}" not in args.names:
            continue
        count += 1
        out, problem = run_example(java, chapter, name, cfg)
        if out is not None and (cfg or {}).get("compare", ["yes"])[0] != "no":
            path = os.path.join(EXAMPLES, chapter, name + ".out")
            if args.record:
                with open(path, "w", encoding="utf-8", newline="\n") as f:
                    f.write(out)
            else:
                old = open(path, encoding="utf-8").read() if os.path.exists(path) else ""
                if old != out:
                    diff = "".join(difflib.unified_diff(old.splitlines(True), out.splitlines(True),
                                                        f"{chapter}/{name}.out (recorded)",
                                                        f"{chapter}/{name}.out (now)"))
                    failures.append(f"{chapter}/{name}: output differs\n{diff}")
        if problem:
            failures.append(problem)
    for f in failures:
        print(f, file=sys.stderr)
    print(f"{count} examples, {len(failures)} problems")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
