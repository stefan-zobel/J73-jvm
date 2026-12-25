# Working on J73-jvm

This file is for readers of the source: the state of the parts, the test corpus, the packages and
the tools of the repository. How to use J73-jvm is described in the top-level
[`README.md`](../README.md) and in the User's Guide ([`manual/`](../manual/README.md)).

Paths such as `testdata/` and `scripts/` are relative to the root of the repository, and the
commands are run there. Paths that begin with `../` in code type, such as `../MIL-STD-1589C/` and
`../book/`, name directories next to the repository: transcriptions of the language documents and
the book [*JOVIAL (J73) in Modern Terms*](https://github.com/stefan-zobel/J73-Book). They are not
part of the repository and are not needed to build it; the tests that read them are skipped where
they are missing. For the tests that read the book, clone it under the name `book`:

```
git clone https://github.com/stefan-zobel/J73-Book.git ../book
```

## Documents

| File | Content |
|---|---|
| [`interpretations.md`](interpretations.md) | how J73-jvm reads MIL-STD-1589C where the standard leaves a choice or is unclear |
| [`runtime-io.md`](runtime-io.md) | the library J73IO and the mathematical functions |
| [`runtime-bus.md`](runtime-bus.md) | the library J73BUS, and how to write a device in Java |
| [`bus-mil1553.md`](bus-mil1553.md) | the simulated MIL-STD-1553B bus, the device `MIL1553` |
| [`bytecode-backend.md`](bytecode-backend.md) | the bytecode compiler: design, measurements, open points |
| [`grammar-1589C.bnf`](grammar-1589C.bnf), [`grammar-notes.md`](grammar-notes.md) | the syntax equations of the standard, and notes on their misprints |
| [`constraints.tsv`](constraints.tsv) | every constraint sentence of the standard, and where it is checked |

## Status

| Part | State |
|---|---|
| Test corpus | examples and result tables of the language documents, the exercises of the J73 workbook with their answers, the clause checklist of MIL-STD-1589C, Rosetta Code tasks with reference outputs |
| Test harness | runs; the engine `interp` takes part in all suites (`CHECK`, `LAYOUT`, `EVALUATE`, `EXECUTE`, `RUN`), the engine `jvm` in those with `EVALUATE`, `EXECUTE` and `RUN` |
| Front end | lexer, define processing, text directives and parser for the full syntax of MIL-STD-1589C |
| Semantic analysis | names, types, conversions, compile-time values, storage layout and the static constraints of MIL-STD-1589C; produces a bound tree |
| Interpreter | executes complete programs, statements and formulas on a simulated word memory of the profile's machine; the run-time libraries J73IO and J73BUS |
| Bytecode compiler | translates complete programs, statements and formulas to JVM classes with the ClassFile API; all golden, expr and workbook cases, and the examples of the book on all five profiles, including the MIL-STD-1750A floating format and fixed types ([`bytecode-backend.md`](bytecode-backend.md)) |

## Build outputs, benchmarks and releases

The top-level [`README.md`](../README.md) shows how to build. `target/corpus-report.txt` summarizes
the corpus after a build.

`scripts/bench.py` runs the micro-benchmarks of `bench/micro` (compiled J73 against equivalent Java)
and the slow golden programs (interpreter against compiler); see [`bytecode-backend.md`](bytecode-backend.md).

`scripts/release.py` packs the release archive `target/j73-jvm-VERSION.zip` from the jar and the
guide, which are built first (`./mvnw verify`, `manual/build.sh pdf`).

## Test corpus

There is no usable reference implementation of standard J73, so the expectations come from
independent sources (`testdata/ORACLES.txt`):

| Folder | Content |
|---|---|
| `testdata/doc/` | every `jovial` code block of the transcribed documents (`cases.tsv`, one `.jov` file per block): start symbol, accept or reject, profile, review status |
| `testdata/expr/` | formulas with value and type from the result tables of the documents |
| `testdata/workbook/` | the exercises of the J73 workbook with their answers: formulas, statements with resulting values, accept/reject cases, storage layouts (`README.md` there) |
| `testdata/layout/` | storage layouts stated in the documents |
| `testdata/spec/` | every syntax production, semantics paragraph, constraint sentence and note of MIL-STD-1589C, with a stable id |
| `testdata/coverage/` | the constructs of the cross-reference index of MIL-STD-1589C |
| `testdata/accept/` | hand-written conformance cases for the constraints, accepted or rejected, with the lines of the expected errors (`sema/`; compools they use in `sema/units/`) |
| `testdata/golden/` | complete programs with expected standard output, standard error and exit status; a case may also have standard input (`stdin.txt`), command line arguments (`args.txt`, one per line), files of its working directory (`files/`) and shared data files it reads (`"data"` in `case.json`, from `testdata/data/`) and shared copy files that its copy-directives name (`"lib"` in `case.json`, from `testdata/golden/lib/`); `"engines"` in `case.json` limits a case to the named engines, for programs that the interpreter runs too slowly for the test suite |
| `testdata/constructs/` | hand-written complete programs laid out like golden cases, for constructs that no Rosetta Code task exercises; `"clauses"` in `case.json` names the sections of MIL-STD-1589C that fix the expected output |
| `testdata/data/` | data files shared by golden cases, such as the word list `unixdict.txt` of Rosetta Code |
| `testdata/runtime/` | one program per run-time constraint of MIL-STD-1589C; the interpreter must stop it with a message that names the constraint (`expected.tsv`) |
| `testdata/corpus/` | Rosetta Code tasks with reference outputs, among them outputs of CLU solutions verified with the reference CLU implementation |
| `testdata/book/` | the list of the example programs of the book [*JOVIAL (J73) in Modern Terms*](https://github.com/stefan-zobel/J73-Book) (`../book/examples`): start symbol, the compools and modules each needs, the profiles; `BookExampleTest` checks every example and runs those that state the values their variables hold at the end (`NAME.expect`) |
| `testdata/profiles/` | implementation parameters (MIL-STD-1589C 1.4) of the target profiles; the build copies them into the jar, where `--profile NAME` finds them |
| `testdata/pass/` | per engine and suite, the cases that pass; the lists only grow |

The documents are transcribed in `../MIL-STD-1589C/`, `../J73-Programming-Manual/` and
`../J73-Workbook/`, next to the repository. The parts of the corpus that are derived from them are
rebuilt with

```
.\scripts\extract.ps1            # or scripts/extract.sh
.\scripts\extract.ps1 --check    # reports what a rebuild would change
```

The extraction keeps the reviewed columns of existing cases. A case whose block changed in the
transcription becomes `orphaned`, and the build fails until it is resolved.

Each case has a status: `draft` (extracted, guesses end with `?`), `reviewed` (checked against the
document), `disabled` or `orphaned`. Only reviewed cases count; `-Dj73.drafts=true` also runs the
drafts, and `target/doc-by-start-report.txt` then counts the passing cases by start symbol.

Flags of the accept/reject cases that concern the checking level: `open` (doc cases) asks for a
check of the syntax only; `syntax` (workbook cases) marks a rejected text that breaks a syntax
equation or a lexical rule of Section 8; `differs-1589C` marks a case whose answer MIL-STD-1589C
changes, which is not run. An engine that only parses counts a rejected case only if it is `open`
or `syntax`. The workbook cases and the doc cases without `open` are checked at the semantic level.

## Front end

| Package | Content |
|---|---|
| `org.j73.source`, `org.j73.diag` | source texts, positions, diagnostics that lead back from define expansions and copied files to the source unit |
| `org.j73.lex` | symbols of Section 8 |
| `org.j73.pre` | define-calls (2.4.1) and the text directives `!COPY`, `!SKIP`, `!BEGIN`, `!END` (9.2) |
| `org.j73.ast`, `org.j73.parse` | syntax tree and recursive-descent parser for Sections 1 to 6 and 9 |
| `org.j73.cli` | `java -cp target/classes org.j73.cli.J73 parse [--start S] [--tokens] [--ast] FILE...` |
| | `java -cp target/classes org.j73.cli.J73 check --profile j73-32 [--start S] [--bound] FILE...` |

The rules for the files after the first, compools, copied files and procedure modules, are in the
top-level [`README.md`](../README.md), "Programs of several files".

[`grammar-1589C.bnf`](grammar-1589C.bnf) holds the syntax equations of the standard,
extracted from the transcription; [`grammar-notes.md`](grammar-notes.md) lists their
misprints. Every equation is named by a `@production` tag at the method that implements it
(`GrammarCoverageTest`). [`interpretations.md`](interpretations.md) records every choice
the standard leaves to the implementation or leaves open.
## Semantic analysis

| Package | Content |
|---|---|
| `org.j73.sema` | `Analyzer` (modules, routines, compools), `Declarations` (2), `Formulas` and `MachineParameters` (5, 6, 7, 1.4), `Statements` (4), `Parameters` (3.3), `Overlays` (2.6), `Directives` (9), `Layout` (2.1.2, 2.1.4); the type model (`Type`, `Types`), the number model of the target machine (`Machine`), symbols and scopes |
| `org.j73.sema.bound` | the bound tree: formulas with types and compile-time values, statements, routines and modules; `BoundPrinter` |

The implementation parameters come from a profile (`testdata/profiles`). Values known at compile
time are computed with the range and precision of that target machine (5.0).
[`constraints.tsv`](constraints.tsv) classifies every constraint sentence of the
standard: checked statically, by the front end, at run time, only for a complete program, or not a
restriction. Each statically checked constraint is named by a `@constraint` tag where it is
checked and has a reject case in `testdata/accept/` whose diagnostic cites the section
(`ConstraintCoverageTest`). `FormulaTypeTest` compares the types of the formulas of the result
tables and the workbook with the analysis.

## Interpreter

| Package | Content |
|---|---|
| `org.j73.interp` | `Interpreter` (formulas, statements, subroutine invocation), `Code` (statements lowered to instructions with jumps), `Storage` (allocation, tables, blocks, overlays, presets), `Representation` (two's complement, scaled fixed values, IEEE 754 and MIL-STD-1750A floating formats, ASCII), `Library` (J73IO, J73BUS), `MathLib` (machine-specific functions), `Execution` (runs, sessions, exit status) |

The interpreter executes the bound tree of the semantic analysis. Values are computed with the same
rules as compile-time values (`org.j73.sema.ValueOps`); `FoldingConsistencyTest` checks that every
formula of the corpus whose value the analysis knows at compile time has the same value when the
interpreter computes it. Data lives in the representation of the profile's machine, so that REP,
overlays and specified tables behave as on that machine. A violated run-time constraint stops the
program with a message that names the constraint and exit status 70; each run-time constraint has
a case in `testdata/runtime/` (`ConstraintCoverageTest`).

The value of a data object without a preset is undefined until a statement assigns it (1589C 2.1).
The interpreter normally starts all storage as zero bits; `-Dj73.fill=SEED` fills newly allocated
storage with pseudo-random words instead, and `-Dj73.fill=ones` with one bits, so that a program
that depends on undefined values shows different results. `!INITIALIZE` presets the STATIC data
without presets to zero bits in either mode (9.10). The golden programs and the book examples give
the same results with both fills, for example:

```
JAVA_TOOL_OPTIONS=-Dj73.fill=ones ./mvnw -o -q test -Dtest=GoldenTest,BookExampleTest
```

```
java -cp target/classes org.j73.cli.J73 run --profile j73-32 --backend interp PROGRAM.jov [-- ARGUMENT...]
```

## Bytecode compiler

| Package | Content |
|---|---|
| `org.j73.jvm` | `Gen` (the class of a program), `JvmEngine` (compiling, rounds of cuts, running), `Launcher` (programs compiled ahead of time), analyses: `ProgramIndex`, `SubroutineArguments`, `Captures`, `Counters`, `Cuts` |
| `org.j73.bus` | the Java interface of the devices of J73BUS: `BusDevice`, `Window`, `BusException`, and the supplied device `LoopDevice` |
| `org.j73.bus.mil1553` | a simulated MIL-STD-1553B bus whose bus controller is the J73 program: `Mil1553`, `Terminal`, and the supplied device `Mil1553Device` ([`bus-mil1553.md`](bus-mil1553.md)) |
| `org.j73.rt` | the runtime shared with the interpreter: `Io` (J73IO), `Bus` (J73BUS), `Memory` (words of BITSINWORD bits), `Site`, `Ints`, `Floats` (IEEE 754), `Floats1750` (MIL-STD-1750A), `Fixed`, `Chars`, `Tables`, `Rt`, `Proc`, `Signal`, `J73Error` |

`j73 run` compiles the program and runs it; a program the compiler cannot translate runs with the
interpreter, after a warning. `j73 compile` translates a program ahead of time into a directory or
a jar, which runs with the tool's jar on the class path:

```
java -cp target/classes org.j73.cli.J73 run --profile j73-32 PROGRAM.jov [-- ARGUMENT...]
java -cp target/classes org.j73.cli.J73 compile --profile j73-32 -d PROGRAM.jar PROGRAM.jov
java -cp "target/j73-jvm.jar;PROGRAM.jar" j73.p.Program [ARGUMENT...]
```

Random programs (`org.j73.fuzz`, in the test sources) compare the compiler with the interpreter;
see section 9 of [`bytecode-backend.md`](bytecode-backend.md):

```
java -cp "target/classes;target/test-classes" org.j73.fuzz.Fuzz --seeds 1-1000
```

## Engines

Implementations plug into the harness through `org.j73.spi.J73Engine`, registered with
`java.util.ServiceLoader`. An engine announces its capabilities (`CHECK`, `EVALUATE`, `EXECUTE`,
`LAYOUT`, `RUN`); each suite runs on every engine that has the capability, so that an interpreter and a
compiler can be compared case by case.

The sources of the supplied compools `J73IO` and `J73BUS` are in `src/main/resources/org/j73/lib/`
([`runtime-io.md`](runtime-io.md), [`runtime-bus.md`](runtime-bus.md)). The devices of J73BUS plug in
through `org.j73.bus.BusDevice`, also registered with `java.util.ServiceLoader`.

## Rosetta Code data

```
python3 scripts/fetch_rosetta.py ~/j73/rc-cache          # throttled download into a cache
python3 scripts/extract_rosetta.py ~/j73/rc-cache testdata
python scripts/import_clu_golden.py <CLU-jvm>/testdata testdata
python scripts/import_a68.py <a68j>/tests/rosetta <a68j>/backend/a68j-backend.jar testdata <name>...
```

`testdata/corpus/clu-triage.tsv` sorts the CLU programs without a J73 golden program by what a J73
version needs and records the state of each port; `testdata/corpus/clu-triage-solutions.tsv` does
the same for the new CLU solutions of the CLU-jvm oracle harness, written for tasks whose page has
no CLU section. `testdata/corpus/a68-triage.tsv` sorts the Rosetta Code tasks whose ALGOL 68
solution runs with ga68, a68j and Algol 68 Genie and that have no J73 golden program yet; for these the
output of a68j is the oracle (imported per solution into `corpus/rosetta/<Task>/a68/<name>/`), and the
column `targets` names the J73 constructs a port would exercise.
`target/golden-coverage.txt`, written by the test
`GoldenCoverageReport`, lists the reserved words and the kinds of statements and formulas that the
golden programs and the construct cases use, each with its occurrences and the number of golden
programs that use it, the number of golden programs with a fixed type or with units of their own,
and the reserved words that none of them uses. The build does not run it; run it with
`./mvnw -o -q test -Dtest=GoldenCoverageReport`.

Content from Rosetta Code is available under the GNU Free Documentation License 1.3 unless
otherwise noted (`testdata/corpus/README.md`).
