# Implementation profiles

A profile fixes the implementation parameters of MIL-STD-1589C 1.4 (manual: Appendix B) for a
test case. Files are Java properties (UTF-8). `extends=<name>` inherits from another profile.

Scalar parameters are given directly. The parameters with an argument are given as follows:

| Key | Meaning |
|---|---|
| `IMPLINTSIZE` | ascending list of sizes; IMPLINTSIZE(n) is the first entry >= n |
| `IMPLFLOATPRECISION` | ascending list; IMPLFLOATPRECISION(p) is the first entry >= p |
| `IMPLFIXEDPRECISION` | ascending list; IMPLFIXEDPRECISION(s,f) is the first entry >= s+f |
| `BYTEPOS` | the list BYTEPOS(0), BYTEPOS(1), ... (BYTESINWORD entries) |

MAXINT, MININT, MINSIZE, MAXFLOAT, MINFLOAT, FLOATRELPRECISION, FLOATUNDERFLOW, MINFRACTION,
MINSCALE, MINRELPRECISION, MAXFIXED and MINFIXED follow from these values and from
`INTREPRESENTATION` (twos-complement) and `FLOATFORMAT` (ieee754 | mil-std-1750a).

**The values are design decisions of this project, not historical data**, except where a
comment names a source. In `mil1750a.properties` each value is marked: stated by MIL-STD-1750A
(with its section), derived from the 1750A data formats, or a choice of this project. The manual's examples state only BITSINWORD = 16 and BITSINBYTE = 8.

`j73-64` extends `j73-32` with 64-bit words and pointers. Integer, fixed and floating items without
a size get the 64-bit formats; smaller ones keep the 32-bit formats of `j73-32`, so `S 15` is
computed with 31 bits on both. The first character of a word is in its most significant byte, as in
the other profiles.

`pm16` is the machine the examples of the Programming Manual and the Workbook assume. It extends
`mil1750a` and restates only these two values, so both profiles currently resolve to the same
parameters; `pm16` is kept as a separate name so that it can diverge if more about that machine
becomes known. `tiny16` extends `pm16` with MAXINTSIZE 15.
