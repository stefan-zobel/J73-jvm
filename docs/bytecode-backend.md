# The bytecode back end

The bytecode compiler translates an analyzed J73 program into a JVM class with the ClassFile API
of JDK 25 (`java.lang.classfile`) and runs it in a class loader of its own. It shares the front end
(lexer, parser, semantic analysis) with the interpreter, and the interpreter stays the oracle: every
test suite runs on both engines, and the compiled program must give the same standard output,
standard error and exit status, including the message and constraint id of every run-time error.

Every case of the suites golden (Rosetta Code programs, each on one of four profiles), constructs,
workbook-exec, workbook-expr, expr and book-run (examples of the book, all five profiles) runs on
the interpreter, on the compiler, and on the compiler with every statement a method. The pass lists
in `testdata/pass/` (`interp-*`, `jvm-*`, `jvmcut-*`) name the cases.

`NumericFormatsTest` compares both engines on programs that exercise the MIL-STD-1750A and IEEE 754
floating formats and fixed values on four profiles.

## 1. Pipeline

```
FrontEnd / Analysis (bound tree) ─ analyses ─ Gen ─ measure, cut ─ ProgramLoader
```

- **Analyses** (package `org.j73.jvm`): `ProgramIndex` (the routines and the definitions of REF
  names), `SubroutineArguments` (the subroutines each formal subroutine can denote),
  `Captures` (names that nested subroutines share, items passed by reference, routines whose
  statement names are passed), `Counters` (increments that cannot overflow), `Cuts` (runs of
  statements that become methods), and in `Gen` the residents of the word memory.
- **Gen** writes one class, `j73.p.Program`, directly from the bound tree: the main program body is
  `main$()`, each subroutine a static method, static data static fields.
- **Runtime** (package `org.j73.rt`): `Io` (the J73IO library), `Bus` (the J73BUS library,
  `docs/runtime-bus.md`), `Memory` (the word memory, shared with the interpreter), `Site` (the
  place and message of a check), `Ints`, `Floats` (IEEE 754), `Floats1750` (MIL-STD-1750A),
  `Fixed`, `Chars`, `Tables`, `Rt`, `Proc`, `Signal`, `J73Error`. The interpreter calls the same
  `Io`, `Bus` and `Memory`, so library behavior and storage are the same by construction. A call
  of J73BUS passes the program's `Memory` to `Bus`, whose device reads and writes the words of the
  window there.
- **JvmEngine** is a `J73Engine` with the capabilities RUN, EVALUATE and EXECUTE; the test suites
  find it through `ServiceLoader` next to the interpreter. A construct the compiler cannot
  translate yet rejects the program with the diagnostic "not supported by the bytecode compiler".

The generator works on the bound tree, with the analyses as side tables; there is no separate typed
IR between the two.

## 2. Values

| J73 | JVM |
|---|---|
| S n, U n with n ≤ 31 | `int` (S 31 is exactly the range of an `int`) |
| S n, U n with n > 31 | `long` |
| status, pointers, bit strings of at most 64 bits | `long` |
| F (IEEE 754 profiles) | `float` for 24 digits, `double` for 53 |
| F (MIL-STD-1750A profiles) | `double`, truncated to 23 or 39 digits after every operation |
| A (fixed) | `long` V with a fraction e known for each formula: the value V x 2**-e |
| C n | `byte[]` of n characters (ISO 8859-1) |
| table | one array per item of the entries (structure of arrays), row-major; bit strings of at most 8 bits in a `byte[]` |
| data in storage | the word memory (section 3) |

**MIL-STD-1750A floating values.** Both formats (a 24-bit or 40-bit two's complement mantissa,
an 8-bit exponent) are held exactly in a `double`. An operation computes the double result and the
sign of its rounding error (the exact error of a sum, `Math.fma` for products and quotients) and
truncates that to the format's digits toward minus infinity, as the machine truncates every
floating result (MIL-STD-1750A 4.1.8). Truncating the double result alone would be wrong wherever
the double is itself a value of the format but the exact result lies below it; with the error it
agrees bit for bit with the interpreter's exact `BigDecimal` arithmetic (`Floats1750Test`, 1.6
million random operations). Values of other formats and results of library functions are rounded
to the nearest value. Storage uses the MIL-STD-1750A bit layout (`Floats1750.encode`, `decode`).

**Fixed values.** A variable of type A s,f holds V with the fraction of its implemented precision,
as the interpreter's storage does. A formula keeps every bit: a sum has the larger fraction of its
operands, a product the sum of their fractions. So a formula is exact until the interpreter rounds
it: in a conversion (with the round-or-truncate attribute of the conversion), in a quotient by an
integer (towards zero), and in a store (with the attribute of the item or the formal parameter).
An assignment and an actual parameter round the exact value once. An item or an unnamed entry of
a packed or specified table has a field with fewer fraction bits than the implemented precision
of its type (`A 3,4` in a dense table has 4, alone 12 on `mil1750a`): a store rounds the exact
value once to the bits of the field, with the attribute of the item, and leaves the result in the
array or the word memory. A value that rounding up (R) takes beyond the field stops the program
(`Fixed.toField`). A preset does the same at compile time, where the analysis has already rejected
a value that does not fit (`RoundedStorageTest`). The operand of a fixed conversion may exceed the
range of its own type (5.1.3): a sum, product or quotient there is exact in any size, and only the
result is checked (`Fixed.addConvert`, `mulConvert`, `divIntConvert`). Elsewhere the compiler
rejects products of fixed values that would need more than 63 bits.

A character string that a formula yields is never changed in place; only the arrays of variables
are. So strings of one character are shared constants (`Chars.first`, `Chars.decode`), and
`(* C 1 *)(BYTE(S, F, N))` reads one byte without building the substring. Where only the
character matters, a string of one character is handled as its code, an int: two of them compare
as codes, `BYTE(S, F, N) = V` with V of one character stores the code (`Chars.put`), and the
operand may be `(* C 1 *)(BYTE(...))` (`Chars.at`) or the conversion of one byte of bits.

## 3. Data in storage

Data whose storage a program can observe lives in a flat word memory with the interpreter's layout:
the objects LOC or REP is applied to, the members of overlay-declarations, blocks with their
components, and tables with items that share bits. All other data lives in locals, static fields and
arrays.

Items share bits only in a specified table (2.1.2.4): items of one entry at overlapping positions,
or, in a table with variable-length entries (`V`), items of different entries, since such an entry
is one word wherever its items lie. Separate arrays would lose the effect of a store on the other
items. `TableShape.sharesBits` decides from the positions; `SharedBitsTest` and
`testdata/constructs/Shared_bits` check the cases.

`org.j73.interp.StaticStorage` gives the compiler the interpreter's layout: it allocates and
presets the static data in storage with the interpreter's own code, and the compiler embeds the
resulting memory image in the class. Pointer dereferences, LOC, NEXT on pointers, REP, table items
reached through pointers and whole-table copies in storage use the same bit addresses as the
interpreter. Overlay-declarations with an absolute address (2.6) are placed and preset by the same
code before any other static data; the class initializer reserves their regions in the memory
(`Memory.reserve`, which also lowers the top of the stack below a region in the upper half) and
stores their contents (`Memory.place`). Their words are ordinary words of the memory, so an access
costs nothing more (`docs/interpretations.md`, "Absolute addresses").

Automatic data in storage (an automatic item LOC is applied to, the members of an overlay-declaration
of a subroutine, a block declared in a subroutine) lives in a frame that each invocation pushes on
the stack of the word memory, as the interpreter's frames do: the overlay-declarations first, then
the other objects in the order of their declarations. Only the objects in storage get a place in
the frame; the other automatic data stays in locals. The first word of the frame is kept in a
local. A nested subroutine finds it in the frame (`Object[]`) of the invocation around it, so it
can use that subroutine's automatic data in storage. Every way out of the invocation releases the
frame: the normal exit, an ABORT, a STOP and a GOTO to a formal statement name. A released frame
is cleared, so the next invocation finds zeros again. Pointer values into a frame can differ from
the interpreter's, because the compiler pushes no frame for a subroutine without automatic data in
storage. Formal parameters in storage (LOC or REP of a formal parameter, or reference binding of
actual parameters in storage) live in the same frame or denote their actual parameter in the
memory; see section 10.

## 4. Subroutines

- **Parameters.** Items bound by value are values; output items bound by value-result or result
  return through static fields of the class (no allocation); tables pass their arrays and the
  entry counts of * dimensions; BYVAL and BYRES tables are copied or blank on entry and copied back
  on normal exit (3.3).
- **Reference binding.** A formal item bound by reference is a pair (array, index): a box (an array
  of one element) for an item, the item's array for a table element. Only the items that are passed
  by reference or that nested subroutines use live in boxes. Character items pass their `byte[]`.
  An actual parameter that is not a variable of the formal's type in a place of its own goes through
  a temporary, as in the interpreter. A variable in the word memory that the interpreter binds by
  reference (of the formal's type, and a whole word or more that can start at a word) cannot be
  denoted by such a pair, and a temporary would break 3.3 ("Any change in the value of the formal
  parameter entails an immediate change in the value of the actual parameter"). When all actual
  parameters of a formal parameter live in the word memory, the formal parameter lives there too
  and receives the first word of its actual parameter, a `long`; otherwise the compiler declines
  the program (section 10).
- **Nested subroutines.** A subroutine that declares nested subroutines makes a frame for each
  invocation, an `Object[]` with the boxes, tables and parameters they use, and the frame it
  received itself in element 0. A nested subroutine receives the frame of the enclosing invocation
  as its first argument.
- **Subroutines as parameters** are `Proc` objects (an id and the frame for a nested subroutine);
  a call through a formal subroutine is a `lookupswitch` over the subroutines it can denote, with
  `invokestatic` in each branch.
- **Statement names as parameters** are `Signal.Goto` objects that carry the identity of the
  invocation that passed them; a GOTO to a formal statement name throws it, and the invocation that
  owns the name catches it and jumps. Such a routine gives every local of its body a value first,
  so that the jump into the body verifies.
- **Re-entrance** of a subroutine without REC and a function that returns without a value are
  checked with a counter and a flag, as in the interpreter.

## 5. Checks

Every check has the interpreter's constraint id and message. A `Site` holds both, and the fast path
of a check passes it along without using it.

- **Integers.** `Math.*Exact` on `int` for S 31 and on `long` for 63 bits; narrower types are
  checked against their bounds after the operation.
- **Indexes.** An int index is checked with one unsigned comparison of the index minus the lower
  bound against the number of entries (`Site.index`), and the entry number of a table of several
  dimensions is computed in `int`. The JIT then removes the checks from loops by predication.
  Indexes of type S 63 and * dimensions use the `long` checks.
- **Counted loops.** A loop `FOR L : A BY 1 WHILE L < X` steps without a check when the type of X
  is within the type of L: the test before the body bounds L, and the body cannot assign it. The
  same holds for `L <= X` when the largest value of X's type is below L's, and for steps of -1.
- **Counters.** An S 63 item whose only assignments are constants of magnitude at most 2**52 and
  increments by constants of magnitude at most 1024 cannot overflow in fewer than 2**53
  increments, so its increments carry no check. Without the check, C2 turns an increment under a
  hard-to-predict condition into a conditional move (the `bits` kernel: 5.0 to 1.0 times Java).
- **Floating values.** After every operation the result must be zero or a normal finite value
  (5.1.2). The common case is one integer test on the biased exponent field, which is zero for
  zero and subnormal values and all ones for infinities; only then are zero results told apart
  (two comparisons of the double cost about twice as much: `mandel` 4.3 to 2.7 times Java). For MIL-STD-1750A the value set is zero, the
  magnitudes from 0.5 x 2**-128 to MAXFLOAT without -0.5 x 2**-128, and -2**127. Zero has no sign: a product, a quotient,
  a negation and the bits of an item in the word memory give zero where the JVM has a negative zero,
  which ARCTAN2 and REP would show.
- **Fixed values.** A formula is checked against the range of the implemented precision of its
  type (5.1.3), a conversion against the range of its target type (7.0), with bounds in units of
  the formula's fraction computed by the compiler. Conversions from integers and between precisions
  are exact without rounding when the value fits the mantissa; only the other cases round with
  `BigDecimal`.

## 6. Method size

HotSpot does not compile methods above 8000 bytes, and the class file format allows 64 KiB of code.

- **Runs of statements.** `Cuts` picks runs of consecutive statements of the program body that
  become methods `run$N(letters...)I`: the control letters in scope are parameters, and the method
  returns a status for RETURN, EXIT and a GOTO to a statement name outside the run, which the caller
  acts on. A run qualifies only if every GOTO to a name inside it comes from inside it.
- **Loops of the body.** Each loop of the main program body is a run of its own, so the JIT compiles
  it as a method rather than only by on-stack replacement.
- **Innermost loops.** An innermost loop nested in two loops, or in one loop when it indexes a
  table or a string with a step of 1, is a run of its own too. The body runs once, so its loops
  are still compiled by on-stack replacement, which optimizes the index checks of the hottest loop
  less well; as a method invoked many times it is compiled normally and inlined (`matmul` 600 to
  300 ms, `bubble` 310 to 210 ms). Other loops nested in one loop stay inline: they gain nothing
  and pay for the invocation (`bits` 9 % slower).
- **Static items in locals.** A run that invokes no subroutine of the program keeps the static
  scalars it uses in locals and stores them back on every exit, also when an exception leaves it.
  Before a nested run it stores those the nested run names, and reads them back after it, also
  when an exception leaves the nested run.
- **Measured rounds.** If a method is above 7000 bytes (or beyond 64 KiB), the body is cut into runs
  of an estimated size, with smaller runs in each following round, until every method is small.
- **Class initializer.** A large program creates its constants and initializes its data in methods
  of their own; table arrays and boxes are `static final` otherwise, so that the JIT treats them as
  constants.

The test engine `jvmcut` (`CutEveryEngine`, test classpath only) makes every statement that can be
a method one, and runs all suites that way; `MethodSizeTest` compiles programs with 5000 statements,
loop bodies of 3000 statements and jumps across the body.

Subroutine bodies are not cut yet (see "Large subroutine bodies" in section 10). A subroutine
body above 8000 bytes gives a warning (`warning: subroutine NAME compiles to a method of N bytes;
...`) from `j73 run` and `j73 compile`, since HotSpot leaves such a method to its bytecode
interpreter.

## 7. Command line and diagnostics

- `j73 run --profile P FILE` compiles the program and runs it; `--backend interp` runs it with the
  interpreter. A program the compiler cannot translate runs with the interpreter after a warning
  (`warning: not supported by the bytecode compiler: ...`). The compiler declines a program before
  it starts, so the warning comes before any output.
- With the compiler, standard output and standard error go to the terminal while the program runs.
  Standard output is buffered (64 KiB) and is flushed when the program writes standard error and
  when it ends, so the two streams keep their order. The interpreter collects both and writes them
  at the end.
- `j73 compile --profile P -d DIR|PROGRAM.jar FILE` compiles ahead of time. It writes the class
  `j73.p.Program` and the resource `j73/p/profile.properties` (the profile, with inherited values
  resolved), into a directory or a jar with `Main-Class: j73.p.Program`. The class has a method
  `main(String[])` that calls `org.j73.jvm.Launcher`, so the program needs the tool's jar on the
  class path and nothing else:

  ```
  java -cp "target/j73-jvm.jar;PROGRAM.jar" j73.p.Program ARGUMENT...
  ```

  It runs as `j73 run` runs it: standard input is read to its end when the program first reads it,
  and the exit status is the program's. A compiled program does not poll for cancellation.
- `scripts/j73` (sh) and `scripts/j73.ps1` (PowerShell) start the tool from `target/j73-jvm.jar`
  with an AOT cache (JEP 483, JEP 514), `target/j73.aot`. When the cache is missing or older than
  the jar, the script first makes a training run of `scripts/aot-training.jov`, with its output
  discarded, and builds the cache from it. The training does not use the user's program, because
  the JVM writes a line about the recorded configuration to standard output. `J73_AOT=0` turns the
  cache off. The JVM ignores a cache that does not fit, for example one made by another JDK.
- The classes of a program run by `j73 run` are defined by a class loader of their own, so the
  cache holds the tool and the runtime but not the program. A program compiled ahead of time is
  loaded by the application class loader, so its own cache holds its class too:

  ```
  java -XX:AOTMode=record -XX:AOTConfiguration=p.conf -cp "target/j73-jvm.jar;p.jar" j73.p.Program
  java -XX:AOTMode=create -XX:AOTConfiguration=p.conf -XX:AOTCache=p.aot -cp "target/j73-jvm.jar;p.jar"
  java -XX:AOTCache=p.aot -cp "target/j73-jvm.jar;p.jar" j73.p.Program
  ```
- `-Dj73.timing=true` prints the compile and run times to standard error.
- `-Dj73.dump=DIR` writes the generated class to `DIR/j73/p/Program.class` (for `javap -c -p`).
- `-Dj73.cut=every` makes every statement a method; `-Dj73.loops=false` keeps the loops of the body
  inline; `-Dj73.intindex=false` checks every index in `long` arithmetic.
- `-Dj73.jvm.verify=true` verifies every generated class (the test runs use it).

## 8. Measurements

**Start-up** (100 doors, `j73-32`, wall-clock time of the whole process, median of three):

| Command | Without AOT cache | With AOT cache |
|---|---|---|
| `java -jar target/j73-jvm.jar run` (compiler) | 0.26 s | 0.14 s |
| `java -jar target/j73-jvm.jar run --backend interp` | 0.25 s | 0.18 s |
| `scripts/j73.ps1 run` | | 0.14 s |
| `scripts/j73 run` (sh; the shell adds about 0.07 s) | 0.32 s | 0.21 s |
| `java -cp ... j73.p.Program` (compiled ahead of time) | 0.11 s | 0.08 s |

The training run and the building of the cache take about 1.5 s, once after each build.


`scripts/bench.py` runs the micro-benchmarks of `bench/micro` (each a J73 program and an equivalent
Java program), alternating the variants, one JVM at a time, and reports medians. The run time is
the time each program measures itself, without the start of the JVM, the front end and the
compiler. JDK 25.0.5, median of 5 runs:

| kernel | size | Java ms | compiled J73 ms | J73/Java |
|---|---|---|---|---|
| bits | 30000000 | 576 | 561 | 0.97 |
| bubble | 20000 | 239 | 205 | 0.86 |
| bufsum | 200000 | 26 | 126 | 4.76 |
| calls | 100000000 | 402 | 352 | 0.88 |
| case | 200000000 | 282 | 250 | 0.89 |
| chars | 20000000 | 254 | 378 | 1.49 |
| collatz | 3000000 | 622 | 693 | 1.11 |
| fib | 40 | 348 | 426 | 1.22 |
| floats | 10000000 | 191 | 267 | 1.40 |
| formal | 50000000 | 170 | 280 | 1.65 |
| frames | 50000000 | 242 | 184 | 0.76 |
| loops | 20000 | 473 | 703 | 1.49 |
| mandel | 1500 | 160 | 348 | 2.17 |
| matmul | 400 | 324 | 482 | 1.49 |
| output | 1000000 | 206 | 177 | 0.86 |
| pointers | 2000 | 6 | 28 | 5.07 |
| queens | 10 | 4 | 26 | 6.02 |
| quick | 1000000 | 127 | 179 | 1.41 |
| sieve | 4000000 | 62 | 92 | 1.48 |

The compile time of a kernel is 60 to 100 ms. `pointers` and `bufsum` (formal parameters in
storage, section 10) use the word memory, and `pointers` runs briefly at this size (see "Access
to the word memory" below for a longer run); `queens` runs too briefly to measure. Runs of the same
kernel vary by up to 15 % (`mandel` 1.9 to 2.2 in repeated series).

The golden programs the interpreter needs a second or more for (`bench/golden-slow.txt`,
`python scripts/bench.py --goldens`), in one warm JVM, compile time included: the compiled
programs are 20 to 350 times faster than the interpreter (Ackermann function 3400 ms to 45 ms,
Kaprekar numbers 52 s to 0.15 s).

### What the optimizations gain

Each optimization measured on its own with the micro-benchmarks (ratio J73/Java before and after,
median of 3 to 5 runs):

| optimization | gain |
|---|---|
| conversions between floating, fixed and integer values without `BigDecimal` | floating kernels 13 to 23 times faster (floats, mandel) |
| integers of at most 31 bits as `int` | 1.4 to 1.6 times faster (bubble, case, fib) |
| loop counters without overflow checks | bits 4.6 times faster |
| bit strings of at most 8 bits in `byte[]` tables | sieve 2.5 times faster |
| floating checks on the exponent field | mandel 1.6 times faster, floats 7 % |
| innermost loops as methods (loops nested in two loops) | matmul 1.7, mandel 1.5 times faster |
| the same for loops nested in one loop that index with a step of 1 | bubble 1.5, chars 1.7 times faster; every loop nested in one loop as a method would make bits 9 % slower, hence the condition |
| strings of one character as codes (`Chars.at`, `Chars.put`, comparisons) | chars 1.7 times faster |
| shared one-character strings, fused `(* C 1 *)(BYTE(...))`, no padding before a substring assignment | chars 1.5 times faster |
| index checks with one unsigned comparison in `int` (on by default) | bubble about 5 % faster |
| fields in the word memory by word and bit, without divisions | pointers 4.3, bufsum 1.9 times faster |
| index checks with `Objects.checkIndex` (off by default) | bubble 24 % slower, no gain elsewhere |
| static scalars of a loop in locals | nothing measurable (C2 already keeps them in registers) |

MIL-STD-1750A floating values cost more than IEEE 754: a harmonic sum of 20 million terms with a
fixed accumulator next to it runs in 343 ms against 97 ms on `j73-32`. The rounding moves the
double through the integer registers in a dependent chain (about 6 ns for a product and a sum,
11 ns for a quotient and a sum).

## 9. Random programs

`src/test/java/org/j73/fuzz/ProgramGen.java` generates a J73 program from a seed. The program prints
a trace of what it does, and `Fuzz` runs it with the interpreter and with the compiler, normally
and with every statement cut into a method of its own, and compares standard output, standard
error and exit status. Every generated class is verified (`j73.jvm.verify`). The profile of a
seed is one of the five profiles, chosen by the seed.

A program draws its features from the seed:

- **Control flow:** IF and ELSE, FOR with steps of 1, -1 and 2 and with THEN, WHILE, CASE with
  ranges, DEFAULT and FALLTHRU, EXIT, RETURN, and GOTO forward, also out of loops.
- **Subroutines:** procedures and functions with inputs and outputs of every binding, tables as
  parameters (also with a * dimension), statement names and functions as parameters, REC
  procedures, nested procedures that use the items of the procedure around them, and STATIC
  items.
- **Data:** signed and unsigned items, tables of one and two dimensions, a table of several items,
  whole-table and entry assignments, BYTE, BIT, the logical operators and the shift functions,
  floating values of two precisions, fixed values, status values, overlays, a linked list of
  table entries and a pointer to items.
- **Endings:** a quarter of the programs end with a run-time error or a STOP.

Every program terminates and stays within its types:

- Loops count to small bounds, recursion has a depth that decreases, and every procedure spends
  one unit of a global fuel.
- Integer values stay within -99..99, and every formula is built with the bounds of its value
  known, so that no intermediate value leaves S 15. Indexes are reduced into the bounds of their
  table.
- A function call is a statement of its own (an assignment of its result), so that the order of
  evaluation does not matter.

The programs also keep two rules of the standard that leave results open when broken:

- **No interference (3.3).** Without an interference directive, an implementation may assume that
  a subroutine does not reach an actual parameter by another way. The variables a program passes
  as actual parameters are therefore never used directly in another subroutine, the variables that
  subroutines use directly are never passed, no variable is passed twice in one call, and an input
  that is a bare variable is passed as a formula (`(X + 0)`).
- **Matching headings (3.0).** A function passed as a parameter has the parameter bindings of the
  formal subroutine; the analysis rejects any other (see `interpretations.md`, "Parameter bindings
  of headings"). A call through a formal subroutine parameter therefore has one binding for all
  actual subroutines.

```
java -cp "target/classes;target/test-classes" org.j73.fuzz.Fuzz --seeds 1-6000 [--profile NAME] [--out DIR]
java -cp "target/classes;target/test-classes" org.j73.fuzz.Fuzz --show SEED
java -cp "target/classes;target/test-classes" org.j73.fuzz.Fuzz --reduce SEED [--profile NAME]
```

A second generator, `StructureGen` (option `--structure`), writes the constructs that the first one
leaves out: items, table entries, parameters of every binding and function results of all types;
type names, LIKE and status lists with values; constant, packed and specified tables, tables with
up to three dimensions and presets with repetitions and positions; blocks; REP and LOC of data of
every type and untyped pointers; functions within formulas, INLINE, RENT, procedures as
parameters, ABORT with and without an abort phrase; defines; and programs of three modules, with a
compool and DEF and REF names. About a sixth of its programs use a construct the compiler declines
(section 10); they are counted, not compared.

`Census` counts the constructs of programs, from the syntax tree and the bound tree: every kind of
node with its options, and operators, conversions, assignments and parameters with the classes of
their types. It showed what the first generator does not write, and shows what is still missing:

```
java -cp "target/classes;target/test-classes" org.j73.fuzz.Census seeds:1-1000 structure:1-1000 > random.txt
java -cp "target/classes;target/test-classes" org.j73.fuzz.Census --missing random.txt testdata/golden testdata/constructs
```

Of the constructs in the golden and construct programs and in the programs of J73-native, 508 of
1165 occurred in no random program before `StructureGen`, and 85 with it. Of these, 19 are only
letters of loops. The others are mainly conversions between pointers and integers or bit strings
(their size depends on the profile), overlays with an absolute address, and REP and tight tables
in blocks.

`--reduce` removes parts of the program (statements, branches, alternatives, subroutines) for as
long as the same engine still differs, and prints the smallest program found. `FuzzTest` runs
seeds 1 to 160 in the test suite, and seeds 1 to 200 of `StructureGen`. It also runs the reduced programs of the faults found (in
`src/test/resources/org/j73/fuzz/`), which must give the output the standard requires.

Faults found by the fuzzer (all fixed; their reduced programs are regression tests):

| fault | engine |
|---|---|
| An actual output parameter whose pointer or subscripts the invocation could change was rejected. Its place is determined before the invocation, as `interpretations.md` fixes for all actual parameters (3.3 leaves the order of evaluation open): those parts are evaluated into locals, and the store after the invocation takes them from there. | compiler |
| A GOTO to a statement-name parameter, in a subroutine that had passed statement names of its own, left the subroutine marked active. Its next invocation then failed the check for recursion (3.1, 3.2). | compiler |
| A NULL pointer dereferenced in a formula was reported at the statement, not at the dereference. | compiler |
| A table with a * dimension bound by value (BYVAL, BYRES) was bound by reference. | interpreter |
| A table entry or table item of type B with 1 to 8 bits bound by reference (BYREF) went through a temporary. The assigned value was not visible until the return (3.3), and lost if the invocation ended with an ABORT or a GOTO. | compiler |
| A subroutine body that needs no code, for example `BEGIN BEGIN L1: ; END END`, gave an invalid class file if the subroutine had a statement name or a subroutine as a parameter. | compiler |

Seeds 1 to 6000 of `ProgramGen` and seeds 1 to 5000 of `StructureGen` give no difference. The last
two faults were found by `StructureGen`; `BitReferenceTest` covers them.

Two faults were found by comparing the engines on bits that are no value of a floating type
(`FloatBitsReadTest`, `testdata/accept/sema/2.1.6-C4-*.jov`):

- The bits of an infinity or a NaN that REP, an overlay or an item sharing the bits puts into a
  floating variable stop the interpreter where the variable is used as a value. A compiled program
  went on with them, and ended with an internal error when it printed the value. Now it stops too.
  An output parameter may be undefined when the subroutine is invoked (2.1, 3.3), so such bits do
  not stop the invocation.
- Two overlaid items could both have a preset, and the engines disagreed on the one that counts.
  2.1.6 prohibits it, and the analysis now rejects it, as `interpretations.md` describes.

Both engines are also compared with values that a program outside this repository computes with
exact fractions from the rules of the standard. That comparison found these faults (all fixed;
`ExactValueTest` covers them):

| fault | engine |
|---|---|
| An integer converted to a fixed type in units larger than 1 (`A,R 81,-18` with 63 bits) was truncated toward minus infinity, whatever the round-or-truncate attribute. | compiler |
| A product of fixed values lost fraction bits as the argument of ABS and as the operand of a conversion to a floating or integer type. | compiler |
| A fixed sum or a product with an integer stopped the program as the operand of a fixed conversion if its exact value needed more than 63 bits. | compiler |
| The least integer of 64 bits to the power 2 was 1. | compiler |
| ABS of the least value of a fixed type did not stop the program; with 63 bits the compiled program gave a negative value. | both |
| Negations, products and quotients of a floating zero could be a negative zero. | compiler |
| The negation and ABS of -2**127, the least MIL-STD-1750A value, did not stop the program (5.1.2). The interpreter then stored a small positive number. | both |
| An integer power with the value -2**127 stopped the program on the MIL-STD-1750A formats. | compiler |
| The result -2**-129, which has no normalized MIL-STD-1750A representation, did not stop the program (5.1.2, 7.0). In storage it became -2**127. | both |

## 10. Open points

- An entry of a PARALLEL table with several words per entry does not occupy consecutive words
  (2.1.2.2). Both engines assign it as a whole (`ParallelEntryTest`), and the interpreter binds it by
  value, value-result and result. Bound by reference, it stops the interpreter. The compiler
  declines every table entry as an actual parameter of a formal table.
- Fixed products of more than 63 bits outside a conversion, for example a product of three
  fixed values with 31 fraction bits each on `j73-32`: the compiler rejects them. On the 16-bit
  profiles no valid product comes near this limit.
- The conversion of a bit string to a floating type at run time: the compiler rejects it.
- The rounding of MIL-STD-1750A values in floating-point registers.
- Subroutine bodies beyond the size limits are not cut (see below).
- Formal parameters in storage: the cases the compiler still declines (see below).
- Performance: floating checks still cost about twice the arithmetic in dependent chains (mandel
  2.0); a range pass that removes index, integer and floating checks; bit and integer tables
  narrower than their values in general; the rest of the access to the word memory (see below)
  and short-running kernels.

### Large subroutine bodies

The body of the main program is cut into methods (section 6); a subroutine body is not. That
leaves two cases:

- **Above 64 KiB.** The class file cannot hold the method, so the compiler declines the program
  and `j73 run` falls back to the interpreter: correct, but 20 to 350 times slower.
- **Between 8000 bytes and 64 KiB.** The class is built, but HotSpot does not compile a method
  above 8000 bytes (`DontCompileHugeMethods`, `HugeMethodLimit`), so the subroutine runs in the
  bytecode interpreter of the JVM for the whole run. This case gives a warning.

Measured on the 386 golden programs (1944 methods): the largest subroutine is 2515 bytes
(`SHOW` in Smith_Waterman_algorithm, about 46 lines), the largest class initializer 3832 bytes;
no method exceeds 4000 bytes. Rosetta Code programs are thus far below both limits.

A line of source gives roughly 20 bytes of code (a simple assignment such as `XX = XX + 5;`,
measured) to 55 bytes (the dense lines of the largest golden subroutines), so the 8000-byte limit
lies near 150 to 400 lines in one subroutine and 64 KiB near 1200 to 3000 lines. Code
where that matters: legacy programs with long subroutines (state machines, control logic in one
body), generated code (table-driven parsers, long CASE statements), and a compiler written in J73.

Possible remedies, in order of effort:

1. Start the JVM with `-XX:-DontCompileHugeMethods` in `scripts/j73` and the launcher, so that
   HotSpot compiles methods up to 64 KiB. Cheap, but to be measured: the JIT may take long on such
   methods or give up on them.
2. Cut subroutine bodies as the main program body is cut. Harder than for the main program: its
   data is static and lives in fields that every run can reach, while the locals, parameters
   (also BYREF and value-result), the function value, formal labels and recursion of a
   subroutine live in JVM locals that another method cannot see. They would have to be passed
   and stored back, or kept in a frame object, which costs speed again. `jvmcut` and
   `MethodSizeTest` would test it as they test the cuts of the main program.

### Formal parameters in storage

LOC (6.3.1) gives the machine address of the word in which its argument is stored, and REP (7.0)
treats a variable as the bits of storage it occupies. Both apply to any named variable, formal
parameters included. The interpreter gives every formal item a place in the frame of the
invocation (`interp/Storage.java`): a value, value-result or result parameter its own copy, a
reference parameter a place for the temporary that 3.3 requires when the actual parameter cannot
be passed by reference.

The compiler keeps a formal parameter out of the word memory unless the program can observe its
storage. A formal parameter lives in the word memory when LOC or REP is applied to it, or when it
is bound by reference (an item with BYREF, a table without BYVAL or BYRES) or is a table, and every
actual parameter at every call of every subroutine it can belong to, also through formal
subroutines, lives in the word memory (`Gen.residentReferences`). An actual parameter that is
itself such a formal parameter counts as in the word memory, so the step is repeated until nothing
changes. Then:

1. **Value, value-result and result binding.** The parameter has a place in the frame of storage
   of the invocation (section 3), with the automatic data in the order of the declarations. An item
   still arrives as a JVM value and is stored in the frame on entry, unless it is bound by result. A
   table arrives as the first word of its actual parameter, which must live in the word memory, and
   is copied into the frame. On normal exit a value-result or result parameter is read back from
   the frame and assigned to the actual parameter; an ABORT or a GOTO out of the invocation assigns
   nothing (3.3). Nested subroutines find the parameter through the first word of the frame, as
   other automatic data in storage, and each invocation of a reentrant subroutine has its own.
2. **Reference binding.** The JVM parameter is the first word (a `long`) of the actual parameter,
   so the formal parameter denotes the actual parameter itself and LOC gives the same address
   (3.3). An actual parameter that cannot be passed by reference (a formula, or an item that is
   narrower than its type or placed within a word) goes through a temporary pushed on the stack of
   the word memory for the call, as 3.3 requires; an output parameter is copied back from it.

The compiler declines the remaining cases, and `j73 run` falls back to the interpreter:

- a variable outside the word memory as the actual parameter of a formal parameter in storage
  bound by reference, and a table outside the word memory for a formal table in storage. The
  formal parameter would have to denote a JVM array element and an address at once; closing this
  needs the actual parameters to move into the word memory along the whole call chain, or a
  temporary where no other path reaches the actual parameter during the call;
- an entry or an item of a tight table for a formal item in storage bound by reference: whether it
  starts at a word depends on the subscript;
- a temporary for a call with an abort-phrase, which would leave the temporary on the stack;
- a nested subroutine that uses a formal parameter in storage bound by reference of the
  subroutine around it;
- a formal table with * dimensions in storage that is bound by value, value-result or result, that
  has the structure PARALLEL, that a nested subroutine uses, or that is assigned as a whole. Bound
  by reference, such a table is passed as its first word and the numbers of entries of its *
  dimensions.

An actual parameter in the word memory that is bound to a formal item outside it by reference,
because another actual parameter of that formal is not in storage, is declined too: `the item NAME
in storage as an actual parameter bound by reference`. An earlier version passed such an item
through a temporary, which 3.3 allows only for an actual parameter that cannot be passed by
reference: a procedure that changed its formal parameter and then read the actual parameter
directly saw the old value. The check follows the interpreter's rule (`Interpreter.actualInput`,
`actualOutput`): a variable of the formal's type whose place is as wide as the type and may start
at a word is bound by reference; only a narrower place, or one that can never start at a word,
still goes through a temporary.

`testdata/constructs/Byref_storage` (an item, an object a pointer designates, an entry and an item
of a table, and a character item, each changed through the formal parameter and read directly
during the call) and `Formal_storage` (LOC and REP with every binding, items and tables, an abort,
recursion) run on all engines; `FormalStorageTest` runs them on all five profiles and checks the
temporaries and the declined cases. The random programs apply LOC or REP to formal items with
storage of their own (`ProgramGen.storedFormals`, 71 of the 160 seeds). The decisions are made at
compile time: the class files of all golden, construct and random programs and of the book
examples that have no formal parameter in storage are the same as before. They were compared by
their hashes in a JVM with constant identity hash codes (`-XX:+UnlockExperimentalVMOptions
-XX:hashCode=2`): with the usual ones, the bytes of a class can differ between two compilations of
the same program in one JVM, depending on what was compiled before.

The cost lies in the accesses to the word memory (see "Access to the word memory" below). The
kernel `bench/micro/bufsum` keeps a buffer of 256 words in storage and passes it each round to a
function whose formal table LOC is applied to, and one word to a function whose value parameter
LOC is applied to (`j73-32`, median of 5 runs):

| Variant | Run time | Per round |
|---|---|---|
| Java reference, 200000 rounds | 27 ms | 0.14 us |
| compiled, the same program without LOC (all data in JVM arrays and locals), 200000 rounds | 62 ms | 0.31 us |
| compiled, formal parameters in storage, 200000 rounds | 126 ms | 0.63 us |
| interpreter (the fallback before), 2000 rounds | 596 ms | 298 us |

With a buffer of 4 words, so that the calls dominate, a round takes 14 ns compiled with formal
parameters in storage, 13 ns without LOC and 12.6 us in the interpreter. Formal parameters in
storage thus cost about twice the same program on JVM arrays and about 5 times the Java
reference, and are 470 to 900 times faster than the fallback to the interpreter they replace.
Before the fields in the word memory were read by word and bit (see below), a round took 1.28 us
with the buffer of 256 words and 49 ns with the buffer of 4 words.

### Access to the word memory

The kernel `pointers` walks a list of 1000 nodes in a table that LOC is applied to, so the table
lives in the word memory. With 200000 rounds the Java reference takes about 285 ms and the
compiled program about 490 ms in four of seven runs and 720 to 750 ms in the other three: 1.7 to
2.6 times the Java time. With the 2000 rounds of the table above the warm-up dominates (5 times).

The interpreter addresses the word memory by bit: `Memory.get` and `Memory.set` take a bit
address and divide it by BITSINWORD, a field of the memory that the JIT cannot fold, in a loop
over word boundaries. Compiled programs went the same way at first and were 7 to 9 times slower
than the Java reference (200000 rounds of `pointers`: 2130 ms). Yet the compiler knows the profile
and the layout: `VALUE` is a 32-bit field at the start of a word, and `LINK` fills the next word.

- **Places by word and bit.** For a place whose distance in bits from the start of a word is
  known at compile time, the generated code pushes the word and passes the bit within the word
  and the width as constants (`Gen.at`, `Gen.fieldGet`, `Gen.fieldSet`). That holds for items,
  blocks, objects pointers designate, and entries and items of serial tables that are not tight
  and of parallel tables.
- **Fields within one word** are read with `Memory.get1` or `Memory.getSigned1` and written with
  `Memory.set1`: a comparison of the word with the bounds of the storage, one array access, a
  shift and a mask, with the shift and the mask computed by the compiler.
- **Fields in several words** (an S 31 item on a machine with 16-bit words) are read and written
  word by word with `Memory.getAt` and `Memory.setAt`, without a division.
- **Dereferences.** `Memory.wordOf` checks a pointer with a mask and a shift when LOCSINWORD is a
  power of two. On its own this gained nothing measurable: the JIT had already folded the constant
  divisor of `Memory.word`.

The interpreter's access by bit address is unchanged. `MemoryFieldTest` compares the two ways of
access on random fields for eight word sizes, with the errors for places outside the storage and
the pointer check.

What is left, in order of effort:

1. Character items and entries of tight tables (several entries in a word) in storage still go
   by bit address.
2. One array of fixed size for the word memory instead of the growing arrays `low` (static data)
   and `high` (the stack), so that no access has to choose between them. This changes `Memory`
   itself, which the interpreter shares.

Pointers as plain array indices, as in the Java reference, would need a whole-program analysis
proving that the program never observes the numeric value of a pointer (no conversion, REP or
OVERLAY involving it). That is much more work and easier to get wrong. The remedies affect only
programs with data in storage; the interpreter stays the oracle, and the golden programs and random programs check
that the results do not change.
