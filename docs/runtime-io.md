# Run-Time Library of J73-jvm

J73 has no input/output statements. The *Computer Programming Manual for the JOVIAL (J73)
Language* gives the reason in its first chapter: "JOVIAL does not have any operations for
input-output or file maintenance because it is assumed that a JOVIAL program runs in a relatively
specialized environment that provides subroutines for those operations." J73-jvm is such an
environment. It supplies two things:

| Part | What it is | How a program gets it |
|---|---|---|
| Compool `J73IO` | Input/output and program environment: ordinary external procedures, declared in a compool module written in J73 | `!COMPOOL ('J73IO');` |
| Machine-specific functions | Mathematical functions (MIL-STD-1589C 3.5) | always present, at system scope |
| Compool `J73BUS` | Connection to a device written in Java that reads and writes a window of storage once in every frame; described in [`runtime-bus.md`](runtime-bus.md) | `!COMPOOL ('J73BUS');` |

This document is the contract for the golden test cases (`testdata/golden/`). The programs there
use only what is described here.

## Design

J73IO is designed the way a J73 vendor library of the years 1974 to 1984 could have been. It is
built only from what the language offers, and it carries on the file model of JOVIAL J3.

- **A real compool.** The source of J73IO is
  [`src/main/resources/org/j73/lib/J73IO.jov`](../src/main/resources/org/j73/lib/J73IO.jov): a
  compool module with `REF PROC` declarations, the form the Programming Manual uses for routines
  that a module does not define itself (chapter 16 declares `REF PROC GETVALUE(ARGTAB)` in a
  compool; chapter 17 uses `REF PROC RANDOM U`). The semantic analysis checks every call against
  these declarations like any other call. A compool-directive whose file name no unit of the
  source set has finds the supplied compool; `'J73IO'` and `'J73IO.jov'` both name it.
- **The J3 file model.** JOVIAL J3 had file declarations and the statements `OPEN INPUT`,
  `INPUT`, `SHUT INPUT`, `OPEN OUTPUT`, `OUTPUT` and `SHUT OUTPUT`. A file was a sequence of
  records, and each statement transferred a whole record (SDC TM-555/002/02, *The JOVIAL Grammar
  and Lexicon*, 1964, sections 3.56 to 3.58; standardized in Air Force Manual 100-24, 1967). J73IO
  keeps that vocabulary as procedures: `OPENIN`, `INPUT`, `SHUTIN`, `OPENOUT`, `OUTPUT`, `SHUTOUT`.
- **File status as a status type.** In J3 a file name could be compared with its status
  constants; the Honeywell Series 600/6000 JOVIAL manual (BS06, 1973, Section IX) shows
  `IF READ EQ V(EOF)`. J73IO reports the outcome of every operation as a value of the status type
  `IOSTAT`, read with the function `FSTAT`: `IF FSTAT(10) = V(EOF); ...`.
- **Unit numbers.** Files are designated by unit numbers. Units 5 and 6 are standard input and
  standard output, the numbers the Honeywell compiler reserved for its system files (file codes 05
  and 06).
- **Editing into records.** J3 transferred the internal representation of data, with no
  conversion to text; programs built their print lines themselves. J73IO adds edit routines that
  convert a value and append it to the current output record of a unit, one routine for each kind
  of edit descriptor in the manner of FORTRAN formats (`A`, `I`, `F`, `E`, `X`, `T`). Bit strings
  are written with the beads of J73 bit literals (MIL-STD-1589C 8.3.2).

The edit and conversion rules are this implementation's own; no historical J73 library is
reproduced.

## Units and file status

| Name | Declaration in J73IO | Meaning |
|---|---|---|
| `IOUNIT` | `TYPE IOUNIT U 6;` | A unit number, 0 to 63. |
| `SYSERR` | `CONSTANT ITEM SYSERR IOUNIT = 0;` | Standard error (messages). Open for output. |
| `SYSIN` | `CONSTANT ITEM SYSIN IOUNIT = 5;` | Standard input. Open for input. |
| `SYSOUT` | `CONSTANT ITEM SYSOUT IOUNIT = 6;` | Standard output. Open for output. |
| `MAXREC` | `CONSTANT ITEM MAXREC S 15 = 2048;` | The most characters a record holds. |
| `MAXNAM` | `CONSTANT ITEM MAXNAM S 15 = 80;` | The most characters of a file name. |
| `MAXBIT` | `CONSTANT ITEM MAXBIT S 15 = 64;` | The most bits `PUTB` writes. |

The other units, 1 to 4 and 7 to 63, are closed when the program starts. The three standard units
are open for the whole run; opening, shutting or rewinding them sets `V(ERROR)` and does nothing
else.

`MAXREC` is generous by the standards of the time, when a record was a card of 80 or a printer line
of 132 characters, so that lines of present-day text files fit. It does not exceed `MAXBYTES` of
any profile (4094 for `mil1750a`). A program may read into a shorter item and compare `LENGTH`
with its size (see `INPUT`).

```
TYPE IOSTAT STATUS (V(NORM), V(EOF), V(BUF), V(DATA), V(NOFILE), V(NOTOPEN), V(ERROR));
```

| Status | Meaning |
|---|---|
| `V(NORM)` | The operation completed normally. |
| `V(EOF)` | Input: there is no further record or value. |
| `V(BUF)` | A record was longer than `MAXREC` characters; the excess characters are lost. |
| `V(DATA)` | Free-format input: the characters read are not a value of the kind requested. Edit routines: a width, digit count or bead size is out of range. |
| `V(NOFILE)` | The file could not be opened. |
| `V(NOTOPEN)` | The unit is not open for the kind of operation requested (input or output). |
| `V(ERROR)` | Any other failure, among them opening a unit that is already open. |

| Routine | Parameters | Effect |
|---|---|---|
| `FSTAT(UNIT)` | `IOUNIT`; result `IOSTAT` | The status of the last operation on `UNIT`. Before any operation: `V(NORM)` for the standard units and `V(NOTOPEN)` for the other units. |

Every routine of J73IO that has a unit parameter sets the status of that unit, except the two
inquiry functions `FSTAT` and `RECTRM`, which change nothing. No routine of
J73IO aborts the program; a program that does not test the status continues after a failed
operation.

## Files

| Routine | Parameters | Effect |
|---|---|---|
| `OPENIN(UNIT, NAME)` | `IOUNIT`, `C MAXNAM` | Opens the file `NAME` for input on `UNIT`. Trailing blanks of `NAME` are ignored; a relative name is resolved against the working directory. `V(NOFILE)` if the file cannot be read. |
| `OPENOUT(UNIT, NAME)` | `IOUNIT`, `C MAXNAM` | Opens the file `NAME` for output on `UNIT`, creating it or replacing its contents. |
| `SHUTIN(UNIT)` | `IOUNIT` | Closes an input unit. |
| `SHUTOUT(UNIT)` | `IOUNIT` | Closes an output unit. An unfinished current record (see below) is written first, without a record end. |
| `REWIND(UNIT)` | `IOUNIT` | Positions an input unit before its first record. `V(NOTOPEN)` for an output unit. |

A file is a sequence of records, stored as lines of text in the character set ASCII. On input a
record ends at a line feed, and a carriage return immediately before the line feed is removed; a
last line without a line feed is a record too, and `RECTRM` tells it apart from the others. On
output every record end is written as a line feed.

## Record transfer

| Routine | Parameters | Effect |
|---|---|---|
| `INPUT(UNIT : RECORD, LENGTH)` | `IOUNIT`; output (result binding): `C MAXREC`, `S 15` | Reads the next record. `RECORD` receives it, padded with blanks; `LENGTH` receives the number of its characters. At the end of the file `RECORD` is all blanks, `LENGTH` is 0 and the status is `V(EOF)`. A record of more than `MAXREC` characters delivers its first `MAXREC` characters with status `V(BUF)`. |
| `RECTRM(UNIT)` | `IOUNIT`; result `B 1` | `TRUE` if the record that the last `INPUT` on `UNIT` delivered ended with a line feed. `FALSE` if it was a last line without a line feed, if the last `INPUT` delivered no record, and if no `INPUT` has been made since the unit was opened or rewound. Free-format input does not change the result. |
| `OUTPUT(UNIT, RECORD, LENGTH)` | `IOUNIT`, `C MAXREC`, `S 15` | Appends the first `LENGTH` characters of `RECORD` (0 ≤ `LENGTH` ≤ `MAXREC`) to the current record of `UNIT` and ends the record. |

The actual parameters are converted to and from the formal parameters by the rules of
MIL-STD-1589C 7.0: a character actual parameter shorter than `MAXREC` is padded with blanks on the
right, and on return the value of `RECORD` is truncated on the right to the size of the actual
output parameter. A program that reads into `ITEM LINE C 80` can detect a longer record by
`LENGTH > 80`.

If free-format input (below) has read part of the current record, `INPUT` skips the rest of it.

## Edited output

Each unit that is open for output has a *current record*. The edit routines convert a value to
characters and append them to it; `ENDREC` writes the current record and starts a new, empty one.
All edit routines treat their width parameter alike:

- `WIDTH = 0`: the value takes as many characters as it needs (free format).
- `WIDTH > 0`: the value is right-justified in a field of `WIDTH` characters. A value that needs
  more characters fills the field with asterisks.
- `WIDTH < 0`: nothing is appended; the status is `V(DATA)`.

| Routine | Parameters | Effect |
|---|---|---|
| `PUTA(UNIT, TEXT, WIDTH)` | `IOUNIT`, `C MAXREC`, `S 15` | Characters. `WIDTH = 0`: `TEXT` without its trailing blanks. `WIDTH > 0`: the first `WIDTH` characters of `TEXT`; since the actual parameter is padded with blanks to `MAXREC` characters, a width larger than the actual parameter appends blanks. |
| `PUTI(UNIT, VALUE, WIDTH)` | `IOUNIT`, `S MAXINTSIZE`, `S 15` | An integer in decimal, with a leading `-` if it is negative. |
| `PUTF(UNIT, VALUE, WIDTH, DIGITS)` | `IOUNIT`, `F MAXFLOATPRECISION`, `S 15`, `S 15` | A float in fixed-point notation with `DIGITS` digits after the decimal point (0 ≤ `DIGITS` ≤ 30), rounded half away from zero. At least one digit precedes the decimal point; with `DIGITS = 0` there is no decimal point. A `-` precedes the digits if the value is negative and the rounded digits are not all zero. |
| `PUTE(UNIT, VALUE, WIDTH, DIGITS)` | `IOUNIT`, `F MAXFLOATPRECISION`, `S 15`, `S 15` | A float in scientific notation: one digit before the decimal point (not 0 unless the value is 0), `DIGITS` digits after it, rounded half away from zero, then `E`, the sign of the exponent and at least two exponent digits, as in `-1.2346E+03`. |
| `PUTB(UNIT, VALUE, BEAD, WIDTH)` | `IOUNIT`, `B MAXBIT`, `U 3`, `S 15` | A bit string as the beads of a bit literal (MIL-STD-1589C 8.3.2): `BEAD` (1 to 5) bits per digit, digits `0` to `9` and `A` to `V`. `WIDTH = 0`: without leading zeros, at least one digit. `WIDTH > 0`: the rightmost `WIDTH` beads; asterisks if a nonzero bead would be lost. |
| `PUTX(UNIT, COUNT)` | `IOUNIT`, `S 15` | `COUNT` blanks (`COUNT` ≥ 0). |
| `PUTT(UNIT, COLUMN)` | `IOUNIT`, `S 15` | Appends blanks until the current record has `COLUMN - 1` characters, so that the next character goes to column `COLUMN`. Nothing if the record is already that long. |
| `ENDREC(UNIT)` | `IOUNIT` | Writes the current record and a record end. An empty current record gives an empty line. |

The actual parameters are converted by the rules of MIL-STD-1589C 7.0. Any integer type converts
to `S MAXINTSIZE`, and any float type to `F MAXFLOATPRECISION` without loss. A bit string shorter
than `MAXBIT` is padded with zeros on the left; a longer one loses its leftmost bits. Fixed values
are not implicitly converted to float; write `PUTF(SYSOUT, (* F MAXFLOATPRECISION *)(SPEED), 0, 2)`.
A conversion to `F` without a precision gives FLOATPRECISION bits (24 for `j73-32`) and may lose
digits: for `ITEM PRICE A 31,10 = 1234567.123;` under `j73-32`, `(* F *)(PRICE)` with 3 digits
writes `1234567.000`, `(* F MAXFLOATPRECISION *)(PRICE)` writes `1234567.123`. The conversion to
`F MAXFLOATPRECISION` is exact for every fixed value under `mil1750a` (31 fixed bits, 39 mantissa
bits) and for fixed values of at most 53 significant bits under `j73-32`. Character values are not
converted to numbers or back, so the semantic analysis rejects `PUTI(SYSOUT, LINE, 0)` for a
character item `LINE`.

There is no edit routine for fixed values. MIL-STD-1589C 7.0 converts a fixed value implicitly only
to a fixed type whose scale and fraction are both at least as large, and a fixed type has at most
MAXFIXEDPRECISION bits, so no single formal parameter type accepts every fixed value.

`PUTF` and `PUTE` write the decimal expansion of the exact binary value, rounded as stated; the
result does not depend on the host.

A current record that would grow beyond `MAXREC` characters keeps its first `MAXREC` characters;
the status is `V(BUF)`. An edit routine on a unit that is not open for output does nothing and sets
`V(NOTOPEN)`.

## Free-format input

| Routine | Parameters | Effect |
|---|---|---|
| `GETI(UNIT : VALUE)` | `IOUNIT`; output (result binding): `S MAXINTSIZE` | Reads the next integer: an optional sign and decimal digits. |
| `GETF(UNIT : VALUE)` | `IOUNIT`; output (result binding): `F` | Reads the next number: an optional sign, digits with an optional decimal point, and an optional exponent (`E` or `e`, optional sign, digits). The value is rounded to the default float precision (FLOATPRECISION). |
| `GETD(UNIT : VALUE)` | `IOUNIT`; output (result binding): `F MAXFLOATPRECISION` | Reads the next number like `GETF`, rounded to the greatest float precision (MAXFLOATPRECISION). |

Both routines scan the current input record from where the last scan stopped and continue in the
following records as needed. They skip blanks, commas and record ends before the number; the
number ends at a blank, a comma or the end of the record. The status is `V(EOF)` if nothing but
blanks, commas and record ends remains. It is `V(DATA)` if the characters are not a number of the
kind requested or the value is out of the range of the formal parameter; the field is then skipped
up to the next blank, comma or record end. In both cases `VALUE` is 0.

The value is converted to the actual output parameter on return (MIL-STD-1589C 7.0); it must be
in the range of the actual parameter's type. A float converts implicitly only to the same or a
greater precision, so the declared precision of the actual parameter decides which routine fits:

| Actual parameter | Routine | Digits kept |
|---|---|---|
| `F`, or a precision from FLOATPRECISION up to MAXFLOATPRECISION | `GETF` | FLOATPRECISION bits |
| `F MAXFLOATPRECISION` | `GETD` | MAXFLOATPRECISION bits |

A precision below FLOATPRECISION fits neither, and `GETD` into an item of a smaller precision is
rejected by the semantic analysis. The two routines correspond to the input of `REAL` and `DOUBLE
PRECISION` values in FORTRAN. Read with `GETF`, the input `0.1` becomes 0.10000000149011612 under
the profile `j73-32`; read with `GETD`, it becomes 0.10000000000000001.

## Program environment and termination

| Routine | Parameters | Effect |
|---|---|---|
| `ARGCNT` | function, result `S 15` | The number of command line arguments. |
| `GETARG(INDEX : TEXT, LENGTH)` | `S 15`; output (result binding): `C MAXREC`, `S 15` | Argument `INDEX` (counted from 1), stored as `INPUT` stores a record. `LENGTH` is -1 if there is no such argument. |

The exit status of a program is 0 when its body completes, and the value of the
`<integer-formula>` of a `STOP` statement (MINSTOP ≤ value ≤ MAXSTOP; MIL-STD-1589C 4.9); a `STOP`
without a formula gives 0. An `ABORT` that no abort phrase handles ends the program with exit
status 1 and a message on standard error.

A program that violates a run-time constraint of MIL-STD-1589C (an index outside the bounds of a
table, an integer result outside the range of its type, a division by zero, the dereference of
NULL, ...) is stopped with exit status 70 and a message on standard error that names the place,
the rule and the constraint:

```
run-time error at src.jov:12:7: the index 11 is outside the bounds 1:10 of TT (6.1) [constraint 6.1/C7]
```

When the program ends, however it ends (its body completes, a `STOP` or an unhandled `ABORT` is
executed, or a run-time error stops it), every open file is shut. An unfinished current record of
an output unit, the standard units included, is written as it stands, without a record end.

## Random numbers and time

MIL-STD-1589C provides neither random numbers nor access to a clock. The Programming Manual uses
`REF PROC RANDOM U` in chapter 17 only to show a routine that comes from outside the program, with
no statement about its values. On an embedded target, a vendor would have offered the time as a
machine-specific function (MIL-STD-1589C 3.5) that reads a hardware timer, such as the interval
timers of MIL-STD-1750A (section 4.4.5). J73-jvm runs as a host program, so it offers elapsed time
and the calendar date instead.

```
REF PROC RANDOM F;                  "next number of the generator, 0 < value < 1"
  BEGIN
  END

REF PROC RANINT(LOW, HIGH) S MAXINTSIZE;  "next number, LOW <= value <= HIGH"
  BEGIN
  ITEM LOW S MAXINTSIZE;
  ITEM HIGH S MAXINTSIZE;
  END

REF PROC RANSET(VALUE);             "restart the generator"
  ITEM VALUE S MAXINTSIZE;

REF PROC ELAPSE F;                  "seconds since the program started"
  BEGIN
  END

REF PROC GETDAT(: BYRES TEXT);      "local date, 'YYYYMMDD'"
  ITEM TEXT C 8;

REF PROC GETTIM(: BYRES TEXT);      "local time of day, 'HHMMSS'"
  ITEM TEXT C 6;
```

| Routine | Parameters | Effect |
|---|---|---|
| `RANDOM` | function, result `F` | Advances the generator by one step and returns the new state divided by 2³¹−1, truncated toward zero to the implemented precision of `F`. The result is greater than 0 and less than 1 under every profile. |
| `RANINT(LOW, HIGH)` | `S MAXINTSIZE`, `S MAXINTSIZE`; result `S MAXINTSIZE` | Advances the generator by one step and returns an integer from `LOW` to `HIGH` (see below). |
| `RANSET(VALUE)` | `S MAXINTSIZE` | Sets the state of the generator to 1 + (`VALUE` mod (2³¹−2)), where mod gives a result from 0 to 2³¹−3 also for negative `VALUE`. Every value is a valid seed; `RANSET(0)` sets the state 1. |
| `ELAPSE` | function, result `F` | The real (wall-clock) time in seconds since the program started, truncated toward zero to the implemented precision of `F`. It never decreases during a run. Its resolution is that of the host clock, at least one millisecond. |
| `GETDAT( : TEXT)` | output (result binding): `C 8` | The local date as eight digits, year, month and day: `'19840630'`. |
| `GETTIM( : TEXT)` | output (result binding): `C 6` | The local time of day as six digits, hours (00 to 23), minutes and seconds: `'140509'`. |

The routines of this section do not change the status of any unit.

### The generator

The generator is the multiplicative congruential generator

> s(k+1) = 16807 · s(k) mod (2³¹−1)

with the multiplier of Lewis, Goodman and Miller ("A pseudo-random number generator for the
System/360", *IBM Systems Journal* 8(2), 1969). Its state is an integer from 1 to 2³¹−2, and every
state recurs only after 2³¹−2 steps. Park and Miller later proposed it as a "minimal standard"
("Random number generators: good ones are hard to find", *Communications of the ACM* 31(10), 1988)
and gave a check value for implementations: from the state 1, the state after 10 000 steps is
1043618065.

- **Start.** At program start the state is 123457. Every run of a program therefore produces the
  same numbers unless the program calls `RANSET`. This keeps the golden test cases reproducible.
  (The state 1 would make the first numbers very small: 16807/(2³¹−1) ≈ 0.0000078.)
- **One step per call.** `RANDOM` and `RANINT` share the state; each call advances it by exactly
  one step.
- **Integers in a range.** With N = `HIGH` − `LOW` + 1 and the new state s, `RANINT` returns
  `LOW` + ⌊(s − 1) · N / (2³¹−2)⌋, computed exactly. The result lies from `LOW` to `HIGH`, and
  every value of the range occurs. If `HIGH` is less than `LOW`, or N is greater than 2³¹−2 (only
  possible where MAXINTSIZE is at least 31), the program is stopped as for a run-time error, with
  exit status 70. This is the only routine of J73IO that stops a program; the others report
  failures through `IOSTAT`, but `RANINT` has no unit whose status could tell:
  ```
  run-time error at src.jov:9:9: RANINT(6, 1): the range is empty
  ```

Throwing a die ten times:

```
START !COMPOOL ('J73IO');
PROGRAM DICE;
BEGIN
  ITEM THROW U 8;
  FOR THROW : 1 BY 1 WHILE THROW <= 10;
    PUTI(SYSOUT, RANINT(1, 6), 2);
  ENDREC(SYSOUT);
END
TERM
```

### Time in golden test cases

The values of `ELAPSE`, `GETDAT` and `GETTIM` differ from run to run. The output of a golden test
case must not depend on them; the tests of these routines check only properties (the digits and
their ranges, a non-negative and non-decreasing `ELAPSE`). `GETDAT` and `GETTIM` each read the
clock once, so a date and a time read just before and after midnight do not belong together.

Programs that print random numbers produce the output of this generator. Expected output taken
from another implementation (such as the CLU golden cases) therefore does not apply to them; such
cases get their expected output from this generator, which is itself checked against the check
value above.

## Machine-specific functions

These are machine-specific functions in the sense of MIL-STD-1589C 3.5, which names "sine" as an
example. They are declared at system scope, so a program may declare the same names for its own
purposes in inner scopes. Unlike the procedures of J73IO, they have parameter rules of their own:
they accept a float argument of any precision.

| Function | Parameters | Result |
|---|---|---|
| `SQRT`, `SIN`, `COS`, `TAN`, `ARCSIN`, `ARCCOS`, `ARCTAN`, `EXP`, `LN`, `LOG10` | one float | the argument's type |
| `ARCTAN2(Y, X)` | two floats of the same type | that type |
| `FLOOR(X)`, `CEILING(X)` | one float | `S MAXINTSIZE` |

A result that is not zero but too small for its type is an error, like that of a floating operator
(5.1.2): `EXP(-800.0)` stops the program and does not give zero.

## Idioms

J73 has character items of fixed length and no operations on strings beyond substrings, so the
programs of the golden test cases use a few recurring patterns.

- **Text of variable length.** Keep a buffer and its length, build the text with the pseudo-variable
  `BYTE(BUF, POS, N) = ...`, and write it with `PUTA(SYSOUT, BUF, LEN)`. Note that `PUTA` with width
  0 means free format, so an empty text needs no call at all.
- **Literals that end in blanks.** `PUTA` with width 0 drops trailing blanks; give the exact length
  instead: `PUTA(SYSOUT, 'Door ', 5)`.
- **Character codes.** A character converts to a bit string of BITSINBYTE bits and a bit string to
  an integer (MIL-STD-1589C 7.0); codes are ASCII:
  ```
  CODE = (* U 8 *)((* B 8 *)(CH));     "CH is C 1"
  CHR = (* C 1 *)((* B 8 *)(NN));      "NN is an integer from 0 to 255"
  ```
- **Single characters of a string.** `BYTE(S, I, 1)` has the size of `S`, padded with blanks
  (6.3.4), so convert it to `C 1` (by assignment or as a `C 1` parameter) before taking its code.
- **Exact copies of input.** `OUTPUT` always ends the record. For the last line of a file that
  has no line feed, append the text with `PUTA` instead; the unfinished record is written without
  a record end when the program ends:
  ```
  IF RECTRM(SYSIN);
    OUTPUT(SYSOUT, LINE, LEN);
  ELSE
    PUTA(SYSOUT, LINE, LEN);      "LEN > 0: a last line without a line feed is not empty"
  ```
- **Reserved words.** Words such as `START`, `FIRST`, `LAST`, `NEXT` and `BIT` are reserved
  (8.2.2) and cannot name items or parameters.

## Examples

Output: the 100 doors task (`testdata/golden/100_doors/`).

```
START !COMPOOL ('J73IO');
PROGRAM HUNDREDDOORS;
BEGIN
  TABLE DOORS (1:100);
    ITEM OPEN B 1 = 100(FALSE);
  ITEM PASS U 8;
  ITEM DOOR U 8;

  FOR PASS : 1 BY 1 WHILE PASS <= 100;
    FOR DOOR : PASS BY PASS WHILE DOOR <= 100;
      OPEN(DOOR) = NOT OPEN(DOOR);

  FOR DOOR : 1 BY 1 WHILE DOOR <= 100;
    IF OPEN(DOOR);
      BEGIN
      PUTA(SYSOUT, 'Door ', 5);
      PUTI(SYSOUT, DOOR, 0);
      PUTA(SYSOUT, ' is open.', 0);
      ENDREC(SYSOUT);
      END
END
TERM
```

The width 5 keeps the trailing blank of `'Door '`; width 0 would drop it.

Input: copying a file to standard output, record by record.

```
START !COMPOOL ('J73IO');
PROGRAM LISTING;
BEGIN
  ITEM LINE C 132;
  ITEM LEN S 15;
  OPENIN(10, 'input.txt');
  IF FSTAT(10) <> V(NORM);
    STOP 2;
  INPUT(10 : LINE, LEN);
  WHILE FSTAT(10) = V(NORM);
    BEGIN
    OUTPUT(SYSOUT, LINE, LEN);
    INPUT(10 : LINE, LEN);
    END
  SHUTIN(10);
END
TERM
```
