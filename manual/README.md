# J73-jvm: User's Guide and Reference

A guide to J73-jvm as a tool: the command line, the target machines
(profiles), compools and the files of a program, the run-time library
J73IO, the choices of the implementation, its messages, the interpreter
and the compiler, and the virtual bus (J73BUS). It does not teach the language; for that
it refers to the book [*JOVIAL (J73) in Modern Terms*](https://github.com/stefan-zobel/J73-Book) and to
MIL-STD-1589C. It is dedicated to the public domain under CC0 1.0.

## Building

The guide is built on Linux or in WSL with XeLaTeX (TeX Live, with the
KOMA-Script, listings and tcolorbox packages), latexmk, pandoc 3 and
Python 3:

```
./build.sh            # build/book.pdf and build/html/
./build.sh pdf        # build/book.pdf only
./build.sh html       # build/html/ only
./build.sh gray       # build/book-gray.pdf: all colors as gray
```

The PDF uses the fonts Latin Modern and DejaVu Sans Mono. `pagebreaks.tex`
keeps short listings and outputs on one page and headings off the foot of
a page; only the PDF reads it.

## Examples

Every program in the guide is a file in `examples/`, and every output it
shows, error messages included, is a recorded output `examples/*/*.out`.
Building the guide does not run the programs.

```
python3 tools/run_examples.py            # check
python3 tools/run_examples.py --record   # record
```

The tool runs every example with `target/j73-jvm.jar` (built with
`./mvnw -o -q package -DskipTests`; JDK 25 in `J73_JDK` or `JAVA_HOME`)
and compares its output with the recorded one. An example is a program
`NAME.jov`, run with the profile `mil1750a`, or a session `NAME.cfg` of
one or more commands; the comment at the top of the tool describes the
keys of a session. A bus device written in Java for the guide
(`examples/bus/tank`) is compiled by the tool with `javac` (key `device`).

The test `ManualExampleTest` of J73-jvm (`src/test/java/org/j73/suites`)
runs the same examples in every `./mvnw verify`, and runs each program a
second time with the interpreter, which must give the same output unless
the session has the key `engines: one`. The tool also checks that every reference to a chapter
of *Modern Terms* (`\bigbook{N}{TITLE}`) names that chapter by its title,
that the implementation parameters of the listing style agree with the
semantic analysis, and that no program shown uses a procedure of `J73IO` or `J73BUS`
or a mathematical function before the text explains it.

The tool reads the book from the directory `book` next to the repository; `docs/README.md` in the
repository shows how to clone it there.

The table of implementation parameters in the chapter on target machines
is made by `tools/run_examples.py --extract` from the recorded outputs of
`examples/machines/params.jov` on each profile, and the table of the
constraints checked at run time in the chapter on errors from
`../docs/constraints.tsv` and `../testdata/spec/clauses.tsv`.

## Conventions

- US English. Terms are introduced with `\term{...}`, which puts them in
  the index. Sections of the standard are cited with `\std{9.1}`, chapters
  of *Modern Terms* with `\bigbook{11}{Modules and compools}`.
- The place that explains names of `J73IO`, `J73BUS` or mathematical functions is
  marked with `\explains{PUTA,ENDREC}`, which prints nothing. A program
  may use such a name only after the mark, or with the mark right after
  its listing. Section 1.3 introduces every name that an example uses
  before Chapter 4 explains it.
- Every statement about J73-jvm rests on its code, on `../docs`, or on a
  recorded run; every message shown comes from a recorded run.
- Boxes: `pitfall` for mistakes that are easy to make and that J73-jvm
  cannot report; `implnote` for a choice of J73-jvm where the standard
  leaves it open, or a difference between the interpreter and the
  compiler.
- Chapter files are named by their subject (`chapters/cli.tex`), chapter
  labels begin with `ch-`, appendix labels with `app-`.
