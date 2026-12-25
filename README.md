# J73-jvm

An implementation of JOVIAL (J73), as defined by MIL-STD-1589C (USAF, 6 July 1984), on the JVM: a
compiler to JVM bytecode, an interpreter, and a run-time library for input and output, mathematical
functions and a simulated MIL-STD-1553B data bus.

JOVIAL is the language of much avionics software of the 1970s to 1990s. J73-jvm compiles programs of
the standard language and runs them as the target machine would: a *profile* gives the word size, the
integer ranges and the floating-point format, for example those of the 16-bit MIL-STD-1750A
architecture.

## Quick start

J73-jvm needs JDK 25, in `JAVA_HOME` or on the path. Unpack a
[release](https://github.com/stefan-zobel/J73-jvm/releases/latest) (`j73-jvm-VERSION.zip`) and run
one of its example programs, `examples/cli/hello.jov`:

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

## Programs of several files

The first file is the program; its compools and procedure modules follow:

```
$ bin/j73 run --profile mil1750a examples/compools/monitor.jov examples/compools/limits.jov examples/compools/clamp.jov
   20   85  120   99  120
```

- A compool-directive or copy-directive finds a file by its name, with or without the extension:
  `!COMPOOL ('LIMITS')` reads `limits.jov`.
- A further file that no directive names and that holds procedure modules is linked with the
  program, here `clamp.jov`.
- The tool warns about a file that plays no part: one that no directive names and that holds a
  compool or a main program.

## Compiled programs

`j73 compile` translates a program into a jar, or into a directory. The jar holds only the program,
so it runs with the jar of J73-jvm on the class path; `java -jar hello.jar` alone does not work:

```
$ bin/j73 compile --profile j73-32 -d hello.jar examples/cli/hello.jov
$ java -cp lib/j73-jvm.jar:hello.jar j73.p.Program
Hello, world!
```

On Windows the class path is separated by a semicolon:

```
java -cp "lib\j73-jvm.jar;hello.jar" j73.p.Program
```

Arguments of the program follow the class name; with `j73 run` they follow `--`.

## Libraries

J73 leaves input and output to the implementation. J73-jvm supplies:

| Library | Use | Description |
|---|---|---|
| Input and output, files, program arguments | `!COMPOOL ('J73IO');` | [`docs/runtime-io.md`](docs/runtime-io.md) |
| Mathematical functions, such as `SQRT` and `SIN` | always present | [`docs/runtime-io.md`](docs/runtime-io.md) |
| Virtual bus: connects a program to a device written in Java, which reads and writes a window of its storage once in every frame | `!COMPOOL ('J73BUS');` | [`docs/runtime-bus.md`](docs/runtime-bus.md) |
| Simulated MIL-STD-1553B bus with the program as its bus controller | the device `MIL1553` of `J73BUS` | [`docs/bus-mil1553.md`](docs/bus-mil1553.md) |

## Documentation

- The book [*JOVIAL (J73) in Modern Terms*](https://github.com/stefan-zobel/J73-Book) teaches the language
  ([PDF](https://github.com/stefan-zobel/J73-Book/releases/latest/download/J73.pdf)).
- The **User's Guide and Reference**
  ([PDF](https://github.com/stefan-zobel/J73-jvm/releases/latest/download/j73-jvm-guide.pdf))
  describes the tool, the profiles, the library, the messages and the bus. A release contains it as
  `j73-jvm-guide.pdf`; its source is in [`manual/`](manual/README.md).
- [`docs/interpretations.md`](docs/interpretations.md) records how J73-jvm reads the standard where
  it leaves a choice or is unclear.
- [`docs/README.md`](docs/README.md) is for readers of the source: the test corpus, the packages,
  the tools of the repository and the notes on the bytecode compiler.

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

## Building from source

Requires JDK 25 in `J73_JDK` or, if that is not set, in `JAVA_HOME`. Maven is fetched by the wrapper.
In PowerShell:

```
. .\scripts\env.ps1
.\mvnw verify
.\scripts\j73.ps1 run --profile j73-32 manual\examples\cli\hello.jov
```

In a Unix shell:

```
. scripts/env.sh
./mvnw verify
scripts/j73 run --profile j73-32 manual/examples/cli/hello.jov
```

`verify` runs all tests; `./mvnw -o -q package -DskipTests` builds only the jar, once Maven has
fetched what it needs. The start scripts keep an AOT cache of the tool in `target/j73.aot`, which
they build after each change of the jar.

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
