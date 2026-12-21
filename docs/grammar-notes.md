# Notes on the MIL-STD-1589C syntax equations

`grammar-1589C.bnf` reproduces the syntax equations of MIL-STD-1589C exactly as they appear in the
transcription in `../MIL-STD-1589C`, misprints included. This file lists every place where an
equation cannot be read literally and says how the front end reads it. `GrammarTest` checks that
the list is complete: every non-terminal that is referenced but not defined, and every
non-terminal bracket that is not closed, must have a row in the table below, and every row must
still occur in the equations.

## Misprints and non-terminals without an equation

| Kind | As printed | Read as | Where | Evidence |
|---|---|---|---|---|
| unclosed | `<fraction-specifier` | `<fraction-specifier>` | 1.4, page 5, `IMPLFIXEDPRECISION` | Right angle bracket missing in the original (transcriber note in `01-global-concepts.md`). `<fraction-specifier>` is defined in 2.1.1.3. |
| unclosed | `<compile-time-floating-formula` | `<compile-time-floating-formula>` | 1.4, page 6, `MINRELPRECISION` | Right angle bracket missing in the original (transcriber note in `01-global-concepts.md`). The neighboring `MINFRACTION` and `MINSCALE` alternatives have the same argument with the bracket. |
| undefined | `<by-or-then phrase>` | `<by-or-then-phrase>` | 4.2, page 59, `<continuation>` | Blank instead of hyphen in the original (transcriber note in `04-statements.md`). The second alternative of the same equation spells it `<by-or-then-phrase>`, which is defined in 4.2. |
| undefined | `<logical operand>` | `<logical-operand>` | 5.2, page 78, `<or-continuation>` | Blank instead of hyphen in the original (transcriber note in `05-formulas.md`). The other three continuations use `<logical-operand>`, which is defined in 5.2. |
| undefined | `<other-character>` | defined in prose | 8.1, page 109, `<character>` | 8.1 Semantics: "`<Other-characters>` are the remaining implementation-dependent characters, which are accepted within `<character-literals>` and `<comments>`. [...] Each implementation must define these characters". See `interpretations.md`. |

## Equations that are not reached from `<complete-program>`

| Non-terminal | Reason |
|---|---|
| `<complete-program>` | The start symbol. |
| `<directive>` | 9.0 places directives by a prose rule ("immediately after BEGIN, END, START, DEF, REF, ELSE, FALLTHRU, and semicolon symbols, and in `<case-statements>` immediately following a `<case-index-group>` or the first colon in a `<default-option>`"), not by the equations. |

## Other remarks

- The `<reserved-word>` list (8.2.2, page 112) ends the line `| NEXT | NOT | NULL |` with a bar
  and no word; the next line continues with `| NWDSEN`. The extracted equation therefore has one
  empty alternative. It is not a reserved word.
- The typed formula equations of Section 5 (`<integer-formula>`, `<floating-formula>`,
  `<bit-formula>`, and so on) cannot be told apart without the types of the names involved. The
  parser recognizes their union and leaves the classification to semantic analysis; see
  `interpretations.md`.
