# The bytecode back end

The bytecode compiler translates an analyzed J73 program into a JVM class with the ClassFile API
of JDK 25 (`java.lang.classfile`) and runs it in a class loader of its own. It shares the front end
(lexer, parser, semantic analysis) with the interpreter, and the interpreter stays the oracle: every
test suite runs on both engines, and the compiled program must give the same standard output,
standard error and exit status, including the message and constraint id of every run-time error.

Every case of the suites golden (Rosetta Code programs, all four profiles), constructs,
workbook-exec, workbook-expr, expr and book-run (examples of the book, all four profiles) runs on
the interpreter, on the compiler, and on the compiler with every statement a method. The pass lists
in `testdata/pass/` (`interp-*`, `jvm-*`, `jvmcut-*`) name the cases.

`NumericFormatsTest` compares both engines on programs that exercise the MIL-STD-1750A and IEEE 754
floating formats and fixed values on three profiles.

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
- **Runtime** (package `org.j73.rt`): `Io` (the J73IO library), `Memory` (the word memory, shared
  with the interpreter), `Site` (the place and message of a check), `Ints`, `Floats` (IEEE 754),
  `Floats1750` (MIL-STD-1750A), `Fixed`, `Chars`, `Tables`, `Rt`, `Proc`, `Signal`, `J73Error`. The interpreter calls the same `Io` and `Memory`,
  so library behavior and storage are the same by construction.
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
An assignment and an actual parameter round the exact value once. Products of fixed values that
would need more than 63 bits are computed with 128 bits when they are the operand of a conversion;
elsewhere the compiler rejects them.

A character string that a formula yields is never changed in place; only the arrays of variables
are. So strings of one character are shared constants (`Chars.first`, `Chars.decode`), and
`(* C 1 *)(BYTE(S, F, N))` reads one byte without building the substring. Where only the
character matters, a string of one character is handled as its code, an int: two of them compare
as codes, `BYTE(S, F, N) = V` with V of one character stores the code (`Chars.put`), and the
operand may be `(* C 1 *)(BYTE(...))` (`Chars.at`) or the conversion of one byte of bits.

## 3. Data in storage

Data whose storage a program can observe lives in a flat word memory with the interpreter's layout:
the objects LOC or REP is applied to, the members of overlay-declarations, and blocks with their
components. All other data lives in locals, static fields and arrays.

`org.j73.interp.StaticStorage` gives the compiler the interpreter's layout: it allocates and
presets the static data in storage with the interpreter's own code, and the compiler embeds the
resulting memory image in the class. Pointer dereferences, LOC, NEXT on pointers, REP, table items
reached through pointers and whole-table copies in storage use the same bit addresses as the
interpreter.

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
storage. Formal parameters in storage (LOC of a formal parameter) are not supported.

## 4. Subroutines

- **Parameters.** Items bound by value are values; output items bound by value-result or result
  return through static fields of the class (no allocation); tables pass their arrays and the
  entry counts of * dimensions; BYVAL and BYRES tables are copied or blank on entry and copied back
  on normal exit (3.3).
- **Reference binding.** A formal item bound by reference is a pair (array, index): a box (an array
  of one element) for an item, the item's array for a table element. Only the items that are passed
  by reference or that nested subroutines use live in boxes. Character items pass their `byte[]`.
  An actual parameter that is not a variable of the formal's type in a place of its own goes through
  a temporary, as in the interpreter.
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
  magnitudes from 0.5 x 2**-128 to MAXFLOAT, and -2**127.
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
| pointers | 2000 | 7 | 65 | 8.73 |
| queens | 10 | 4 | 26 | 6.02 |
| quick | 1000000 | 127 | 179 | 1.41 |
| sieve | 4000000 | 62 | 92 | 1.48 |

The compile time of a kernel is 60 to 100 ms. `pointers` uses the word memory; `queens` runs too
briefly to measure. Runs of the same kernel vary by up to 15 % (`mandel` 1.9 to
2.2 in repeated series).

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
seed is one of the four profiles, chosen by the seed.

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

`--reduce` removes parts of the program (statements, branches, alternatives, subroutines) for as
long as the same engine still differs, and prints the smallest program found. `FuzzTest` runs
seeds 1 to 160 in the test suite. It also runs the reduced programs of the faults found (in
`src/test/resources/org/j73/fuzz/`), which must give the output the standard requires.

Faults found by the fuzzer (all fixed; their reduced programs are regression tests):

| fault | engine |
|---|---|
| An actual output parameter whose pointer or subscripts the invocation could change was rejected. Its place is determined before the invocation, as `interpretations.md` fixes for all actual parameters (3.3 leaves the order of evaluation open): those parts are evaluated into locals, and the store after the invocation takes them from there. | compiler |
| A GOTO to a statement-name parameter, in a subroutine that had passed statement names of its own, left the subroutine marked active. Its next invocation then failed the check for recursion (3.1, 3.2). | compiler |
| A NULL pointer dereferenced in a formula was reported at the statement, not at the dereference. | compiler |
| A table with a * dimension bound by value (BYVAL, BYRES) was bound by reference. | interpreter |

Seeds 1 to 6000 give no difference.

## 10. Open points

- Fixed products of more than 63 bits outside a conversion, for example a product of three
  fixed values with 31 fraction bits each on `j73-32`, and rounded (R) fixed items in tightly
  packed storage: the compiler rejects them.
- The rounding of MIL-STD-1750A values in floating-point registers.
- Subroutine bodies beyond the size limits are not cut (see below).
- Formal parameters in storage (LOC of a formal parameter).
- Performance: floating checks still cost about twice the arithmetic in dependent chains (mandel
  2.0); a range pass that removes index, integer and floating checks; bit and integer tables
  narrower than their values in general; `pointers` (word memory, see below) and short-running kernels.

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

### Access to the word memory

The kernel `pointers` walks a list of 1000 nodes in a table that LOC is applied to, so the table
lives in the word memory. It is 8 to 9 times slower than the Java reference (2000 rounds: 5 ms
against 44 ms; 200000 rounds: 254 ms against about 2200 ms), so the cost lies in each access, not
in the warm-up. The other kernels are 0.8 to 2.2 times as slow as Java.

Each dereference `VALUE @ PP` runs through general code for a field of any width at any bit
address:

1. `Memory.word(pointer, locsInWord, ...)`: the NULL check (6.1), the validity check
   (`pointer % locsInWord == 0` and an addressable word), then `pointer / locsInWord`.
2. The generated code computes the bit address with a `long` multiplication.
3. `Memory.getSigned` calls `get`, which calls `readLong`: a range check, a loop over word
   boundaries with `bit / bitsInWord` and `bit % bitsInWord`, the choice between the arrays `low`
   (static data) and `high` (the stack), then shift, mask and sign extension.

The main cost is the 64-bit divisions. `bitsInWord` is an instance field and `$mem` a static field
that is not final, so the JIT cannot fold them into shifts. Yet the compiler knows the profile and
the layout: `VALUE` is a 32-bit field at the start of a word, and `LINK` fills the next word.

Possible remedies, in order of effort (the gains are estimates, not measured):

1. Emit the profile constants: shifts and masks for `bitsInWord` and `locsInWord` in the
   generated code instead of calls that divide (`/ 4` becomes `>> 2`, `% 4` becomes `& 3`).
2. A fast path for fields that start at a word boundary and fit in one word: one array access,
   a shift and a sign extension. Most pointer programs use only such fields.
3. One array of fixed size for the word memory instead of the growing arrays `low` and `high`,
   so that no access has to choose between them.
4. The NULL check stays (6.1); after step 1 the validity check is a mask and a range comparison.

Steps 1 to 3 should bring the kernel to about 1.5 to 2.5 times the Java time. Pointers as plain
array indices, as in the Java reference, would need a whole-program analysis proving that the
program never observes the numeric value of a pointer (no conversion, REP or OVERLAY involving
it). That is much more work and easier to get wrong. The remedies affect only programs with data
in storage; the interpreter stays the oracle, and the golden programs and random programs check
that the results do not change.
