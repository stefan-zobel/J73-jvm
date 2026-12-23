# J73-jvm

An implementation of JOVIAL (J73), as defined by MIL-STD-1589C (USAF, 6 July 1984), on the JVM: a
compiler to JVM bytecode, an interpreter, and a run-time library for input and output, mathematical
functions and a simulated MIL-STD-1553B data bus.

JOVIAL is the language of much avionics software of the 1970s to 1990s. J73-jvm compiles programs of
the standard language and runs them as the target machine would: a *profile* gives the word size, the
integer ranges and the floating-point format, for example those of the 16-bit MIL-STD-1750A
architecture.

## Quick start

J73-jvm needs JDK 25, in `JAVA_HOME` or on the path. Unpack a release (`j73-jvm-VERSION.zip`) and
run one of its example programs, `examples/cli/hello.jov`:

```
START
!COMPOOL ('J73IO');
PROGRAM HELLO;
BEGIN
  PUTA(SYSOUT, 'Hello, world!', 0);
  ENDREC(SYSOUT);
END
TERM
```

```
$ bin/j73 run --profile j73-32 examples/cli/hello.jov
Hello, world!
```

On Windows, `bin\j73` starts the same tool. The commands are:

| Command | Effect |
|---|---|
| `j73 run --profile PROFILE PROGRAM.jov` | compiles the program and runs it |
| `j73 check --profile PROFILE FILE.jov` | reports the errors of a module without running it |
| `j73 compile --profile PROFILE -d PROGRAM.jar PROGRAM.jov` | translates the program ahead of time |
| `j73 parse FILE.jov` | checks the syntax only |
| `j73 --version` | prints the version |

`PROFILE` is a supplied profile, `j73-32` (32-bit words, IEEE 754) or `mil1750a` (16-bit words,
MIL-STD-1750A formats) for most programs, `j73-64` for 64-bit words, or a file `NAME.properties` of your own.

The **User's Guide and Reference** describes the tool, the profiles, the library, the messages and
the bus. It is `j73-jvm-guide.pdf` in a release; its source is in [`manual/`](manual/README.md).

## Known limitations

- The compiler declines a few rare constructs, such as fixed-point products of more than 63 bits or
  a subroutine of more than 64 KiB of bytecode. `j73 run` then warns and uses the interpreter, which
  is slower; `j73 compile` reports an error. Section 10 of
  [`docs/bytecode-backend.md`](docs/bytecode-backend.md) lists them.
- A very large subroutine (over 8000 bytes of bytecode) runs slowly, after a warning.
- There is no reference compiler to compare with. Where the standard leaves a choice or is unclear,
  J73-jvm follows the reading recorded in [`docs/interpretations.md`](docs/interpretations.md).
- The values of the profiles that MIL-STD-1750A does not fix are choices of this project, and
  programs do not run on a cycle-accurate model of a machine: the profile fixes the data formats and
  ranges, not the timing.
- Input and output are not part of the language. The library `J73IO` is that of J73-jvm; programs
  written for the library of another compiler need changes.

The rest of this file is about the repository.

## Status

| Part | State |
|---|---|
| Test corpus | examples and result tables of the language documents, the exercises of the J73 workbook with their answers, the clause checklist of MIL-STD-1589C, Rosetta Code tasks with reference outputs |
| Test harness | runs; the engine `interp` takes part in all suites (`CHECK`, `LAYOUT`, `EVALUATE`, `EXECUTE`, `RUN`), the engine `jvm` in those with `EVALUATE`, `EXECUTE` and `RUN` |
| Front end | lexer, define processing, text directives and parser for the full syntax of MIL-STD-1589C |
| Semantic analysis | names, types, conversions, compile-time values, storage layout and the static constraints of MIL-STD-1589C; produces a bound tree |
| Interpreter | executes complete programs, statements and formulas on a simulated word memory of the profile's machine; the run-time libraries J73IO and J73BUS |
| Bytecode compiler | translates complete programs, statements and formulas to JVM classes with the ClassFile API; all golden, expr and workbook cases, and the examples of the book on all five profiles, including the MIL-STD-1750A floating format and fixed types ([`docs/bytecode-backend.md`](docs/bytecode-backend.md)) |

## Building

Requires JDK 25 in `J73_JDK` or, if that is not set, in `JAVA_HOME`. Maven is fetched by the wrapper.

```
. .\scripts\env.ps1          # PowerShell; sh: . scripts/env.sh
.\mvnw verify
```

`target/corpus-report.txt` summarizes the corpus after a build. The tests that read the transcribed
documents and the book in the neighboring directories are skipped where those are missing.

The command line tool runs from the jar with the start scripts, which keep an AOT cache of the tool
in `target/j73.aot` (see section 7 of `docs/bytecode-backend.md`):

```
.\mvnw -o -q package -DskipTests
.\scripts\j73.ps1 run --profile j73-32 PROGRAM.jov   # sh: scripts/j73 run ...
```

`scripts/bench.py` runs the micro-benchmarks of `bench/micro` (compiled J73 against equivalent Java)
and the slow golden programs (interpreter against compiler); see `docs/bytecode-backend.md`.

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
| `testdata/book/` | the list of the example programs of the book *JOVIAL (J73) in Modern Terms* (`../book/examples`): start symbol, the compools and modules each needs, the profiles; `BookExampleTest` checks every example and runs those that state the values their variables hold at the end (`NAME.expect`) |
| `testdata/profiles/` | implementation parameters (MIL-STD-1589C 1.4) of the target profiles; the build copies them into the jar, where `--profile NAME` finds them |
| `testdata/pass/` | per engine and suite, the cases that pass; the lists only grow |

The documents are transcribed in `../MIL-STD-1589C/`, `../J73-Programming-Manual/` and
`../J73-Workbook/` (optional). The parts
of the corpus that are derived from them are rebuilt with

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

The first file is the module to parse, check or run, so a program goes before its compools and
procedure modules. A further file is read when a compool-directive or copy-directive names it,
by its file name or by its file name without the extension: `!COMPOOL ('LIMITS')` reads
`limits.jov`. A further file that no directive names and that holds procedure modules is linked
with the program (9.0), so `j73 run timer.jov clock.jov` runs a program whose procedures are in
`clock.jov`. The tool warns about a file that plays no part: one that no directive names and that
holds a compool or a main program.

[`docs/grammar-1589C.bnf`](docs/grammar-1589C.bnf) holds the syntax equations of the standard,
extracted from the transcription; [`docs/grammar-notes.md`](docs/grammar-notes.md) lists their
misprints. Every equation is named by a `@production` tag at the method that implements it
(`GrammarCoverageTest`). [`docs/interpretations.md`](docs/interpretations.md) records every choice
the standard leaves to the implementation or leaves open.

## Semantic analysis

| Package | Content |
|---|---|
| `org.j73.sema` | `Analyzer` (modules, routines, compools), `Declarations` (2), `Formulas` and `MachineParameters` (5, 6, 7, 1.4), `Statements` (4), `Parameters` (3.3), `Overlays` (2.6), `Directives` (9), `Layout` (2.1.2, 2.1.4); the type model (`Type`, `Types`), the number model of the target machine (`Machine`), symbols and scopes |
| `org.j73.sema.bound` | the bound tree: formulas with types and compile-time values, statements, routines and modules; `BoundPrinter` |

The implementation parameters come from a profile (`testdata/profiles`). Values known at compile
time are computed with the range and precision of that target machine (5.0).
[`docs/constraints.tsv`](docs/constraints.tsv) classifies every constraint sentence of the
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
| `org.j73.bus.mil1553` | a simulated MIL-STD-1553B bus whose bus controller is the J73 program: `Mil1553`, `Terminal`, and the supplied device `Mil1553Device` ([`docs/bus-mil1553.md`](docs/bus-mil1553.md)) |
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
see section 9 of [`docs/bytecode-backend.md`](docs/bytecode-backend.md):

```
java -cp "target/classes;target/test-classes" org.j73.fuzz.Fuzz --seeds 1-1000
```

## Engines

Implementations plug into the harness through `org.j73.spi.J73Engine`, registered with
`java.util.ServiceLoader`. An engine announces its capabilities (`CHECK`, `EVALUATE`, `EXECUTE`,
`LAYOUT`, `RUN`); each suite runs on every engine that has the capability, so that an interpreter and a
compiler can be compared case by case. Input/output, which J73 leaves to the implementation, comes
from the supplied compool `J73IO` (`!COMPOOL ('J73IO');`, source in
`src/main/resources/org/j73/lib/`), and mathematical functions are machine-specific functions
(MIL-STD-1589C 3.5); both are described in [`docs/runtime-io.md`](docs/runtime-io.md). The
supplied compool `J73BUS` (`!COMPOOL ('J73BUS');`) connects a program to a device written in Java
that reads and writes a window of its storage once in every frame
([`docs/runtime-bus.md`](docs/runtime-bus.md)); devices plug in through
`org.j73.bus.BusDevice`, also registered with `java.util.ServiceLoader`. The supplied device
`MIL1553` simulates a MIL-STD-1553B bus with the program as its bus controller
([`docs/bus-mil1553.md`](docs/bus-mil1553.md)).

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

## License

The source code, the scripts and the documentation of J73-jvm are licensed under the Apache License,
Version 2.0 ([`LICENSE`](LICENSE)), except for the User's Guide and the test data listed below.
The guide in `manual/`, with its example programs, is dedicated to the public domain under
[CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/).

| Test data | Origin and license |
|---|---|
| `testdata/corpus/rosetta/` | Content from [Rosetta Code](https://rosettacode.org): task descriptions, outputs and the solutions taken from its pages, under the GNU Free Documentation License 1.3 ([`testdata/corpus/LICENSE-GFDL-1.3.txt`](testdata/corpus/LICENSE-GFDL-1.3.txt)) unless otherwise noted on the page. The authors are listed in the page histories on rosettacode.org. |
| `testdata/golden/` | J73 versions of Rosetta Code solutions with their expected output; as works derived from Rosetta Code, they are distributed under the GNU Free Documentation License 1.3 as well. |
| `testdata/doc/`, `testdata/workbook/`, `testdata/spec/` | Excerpts from MIL-STD-1589C, the Computer Programming Manual for the JOVIAL (J73) Language and the JOVIAL (J73) Workbook, documents of the United States Air Force approved for public release with unlimited distribution. |
| `testdata/data/unixdict.txt`, `testdata/corpus/data/unixdict.txt` | The word list that Rosetta Code tasks use; its source is given in `testdata/corpus/README.md`. |
