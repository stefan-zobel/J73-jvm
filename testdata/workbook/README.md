# Workbook exercises

`exercises.tsv` holds the exercises of *The JOVIAL (J73) Workbook* (SofTech, 1981; DTIC AD-A108527,
AD-A108528, AD-A108529), transcribed in `../../../J73-Workbook/`, together with the answers the
workbook prints. Each row is one exercise item. The workbook teaches the language of
MIL-STD-1589A, so every case states its dialect, and cases whose answer depends on a rule that
MIL-STD-1589C changed are flagged.

The code blocks of the workbook are doc cases with ids `wb-<segment>-<n>` (`../doc/cases.tsv`);
exercises refer to them instead of repeating their text.

## Columns

| Column | Content |
|---|---|
| `id` | `wbx-<segment>-<n>`, stable |
| `source` | workbook file and line of the answer (`J73-Workbook/01b-integer-and-floating-point.md:827`) |
| `page`, `pdf` | printed page of the answer (`1:5-7`) and its PDF page in the volume of the file |
| `section` | heading of the exercise set |
| `item` | number of the item within the set, as printed (`3`, `2b`) |
| `kind` | what is checked, see below |
| `decls` | ids of doc cases whose text precedes the input, separated by blanks (usually the declarations block of the exercise) |
| `input` | the formula, statements or code; `@<doc case id>` stands for the text of that doc case |
| `query` | depends on the kind, see below |
| `expect` | the expected result, see below |
| `type` | the expected type in J73 notation (`S 15`, `F 23`, `B 4`, `C 3`, `A 3,4`, `U 15`, `P`), or empty |
| `raw` | the answer exactly as printed |
| `profile` | the implementation parameters the answer assumes (`../profiles/`) |
| `dialect` | `1589A` (the workbook), or `CHOL` for segments 13 to 15 |
| `flags` | comma-separated: `differs-1589C` (the answer would be different under MIL-STD-1589C), `erratum` (the printed answer is wrong), `corrected` (`expect` holds the corrected answer, `raw` the printed one), `impl-dependent` (the answer depends on implementation choices the profile does not fix), `syntax` (a rejected text breaks a syntax equation of MIL-STD-1589C or a lexical rule of its Section 8, so a checker that only parses must reject it; rules that need the types of names, such as the distinction of integer and real formulas, do not count) |
| `status` | `reviewed` (checked against the page image and the rules of the language), `draft`, or `disabled` (not usable as an oracle; `note` says why) |
| `note` | reasoning for corrections, flags and disabled cases |

## Kinds

| Kind | `input` | `query` | `expect` | Engine capability |
|---|---|---|---|---|
| `expr` | a formula | – | its value (`22`, `1B'0101'`, `'ABC'`, `V(RED)`, `-3.5`; alternatives separated by `\|`) | `EVALUATE` |
| `exec` | statements, optionally preceded by declarations; empty to ask for values right after the presets | a formula evaluated after the statements | its value | `EXECUTE` |
| `check` | code | the start symbol (`DECLARATIONS`, `STATEMENTS`, `FORMULA`, `MODULE`, `DIRECTIVE`) | `accept` or `reject` | `CHECK` |
| `layout` | the name of a table, block or item, optionally preceded by lines of declarations | `bitsize`, `words` (per entry), or the name of an item | a number, or `word,bit,bits` of the item (counted from 0, bit 0 is the leftmost) | `LAYOUT` |
| `expand` | text containing define-calls | – | the text after define expansion | not run yet |
| `text` | the question | – | the answer as text | not run |

`WorkbookTest` runs the reviewed cases of the first four kinds on every engine with the capability,
except the cases flagged `differs-1589C`. Cases flagged `impl-dependent` are drafts.
