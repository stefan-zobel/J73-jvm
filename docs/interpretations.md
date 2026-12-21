# How J73-jvm reads MIL-STD-1589C

The front end (lexer, define processing, parser) and the semantic analysis follow MIL-STD-1589C as transcribed in
`../MIL-STD-1589C`. Where the standard leaves a choice to the implementation, or where its text
admits more than one reading, this file records the choice and the passages it rests on. Section
numbers refer to MIL-STD-1589C.

J73-jvm implements MIL-STD-1589C only. Programs written for MIL-STD-1589A or 1589B, for
the extensions described in the J73 workbook, or for the dialect of other J73 tools are
rejected where they differ from 1589C.

## Characters and symbols (Section 8)

| Topic | Choice | Basis |
|---|---|---|
| Lower-case letters | Accepted outside character literals and comments, and treated as the corresponding upper-case letters (names, reserved words, the letters of type descriptions, the `E` of exponents, the `B` and the beads of bit literals). In character literals and comments, also those produced by define-calls, they are distinct characters. | 8.1: "An implementation that has both lower and upper case letters available may permit use of lower case letters [...] provided that the implementation always considers them interchangeable" |
| Other characters | Any character other than a line end may appear in character literals and comments. Outside them, only the letters, digits and marks of 8.1 are accepted; a tab is not a blank. | 8.1: `<other-characters>` "are accepted within `<character-literals>` and `<comments>`"; the blank is the only space character among the marks. |
| Alternate characters | Not accepted: neither the alternates of the CDC and Univac character sets nor `[` and `]` for `(*` and `*)`. | 8.1: alternates "must be used" only "if any of the above standard characters are unavailable"; the brackets are an option ("may allow"). |
| Input records | An input record is a line. A line ends with LF, CR LF or CR. | 8.2: symbols other than comments, define-strings, quoted define parameters, bit literals and character literals "are terminated by the end of an input record". |
| Literals across lines | A character literal or bit literal may continue on the next line; the line end is not part of its value. | 8.2 permits the continuation but gives the line end no meaning; a record end is not a character of the text. |
| Names | A name is significant in its first 31 characters; the spelling as written is kept for messages. A single letter is never a name; it is a control letter, a formal define parameter, a type letter, or the `V` of a status constant, where the syntax provides for one. | 8.2.1: `<name> ::= <letter-or-$> <letter-digit-$-or-prime>...`; "Only the first 31 characters of a J73 `<name>` are used to determine uniqueness." |
| `(*` and `*)` | The lexer delivers `(` and `*` (or `*` and `)`) as two symbols and notes whether a blank separates them. Where a formula is expected, an adjacent `(*` begins a conversion; elsewhere (`TABLE AA (*)`, `POS (*, 0)`) the two symbols stand for themselves. `( *` with a blank does not begin a conversion. | 8.5: "whether `(*` represents one or two `<symbols>` is contextually determined"; blanks cannot appear within symbols. |
| Reserved words | All words of 8.2.2 are reserved, including those marked with an asterisk; they are rejected as names. A reserved word may be the `<status>` of a status constant, as in `V(IF)`. | 8.2.2; 2.1.1.6: `<status> ::= <name> \| <letter> \| <reserved-word>`. |

## Formulas (Sections 5 to 7)

| Topic | Choice | Basis |
|---|---|---|
| Typed formulas | The parser recognizes the union of the integer, floating, fixed, bit, character, status, pointer and table formulas; which kind a formula is, and whether its operands fit, is decided by semantic analysis. The structure common to all kinds is enforced: a sign only at the beginning of a numeric formula, `**` binding tighter than `* / MOD`, which bind tighter than `+ -`, one relational operator per relational expression, one logical operator per bit formula unless parentheses are used, and NOT applied to one logical operand. | 5.1.1 to 5.1.3, 5.2, 5.2.1: the equations of each kind have this shape. Without the types of the names, `A + B` cannot be classified. |
| Integer formulas | Where the syntax requires a `<compile-time-integer-formula>` (sizes, precisions, scales, bounds, positions, counts, the formula of STOP), the parser reads a numeric formula, so that an item preset after a size (`ITEM X U 10 = 0;`) is not taken as a relational expression. | 2.1.1.1 and the other equations that use `<integer-formula>`; an integer formula contains no relational operator (5.1.1). |
| Names with a parenthesized list | `X(...)` is recorded as a name with a list, which may be a table entry or table item with a subscript, a function call, a conversion by a type name, or a machine parameter such as `MAXINT(15)`. Semantic analysis decides. | 6.1, 6.3, 7.0, 1.4: all are written alike. |
| Actual output parameters | An actual output parameter must have the form of a variable or block reference: a name with optional subscript and dereference, a dereference, or a BIT, BYTE or REP function variable. A conversion or a literal there is rejected. | 4.5: `<actual-output-parameter> ::= <variable> \| <block-reference>`. |
| Dereference with subscript | `@ P(9)` is a dereference followed by a subscript (a table entry); in `ITEM'NAME @ P(9)` the subscript would follow the dereference of a table item, which the syntax does not allow. | 6.1: `<table-entry> ::= <table-dereference> <subscript>`; `<table-item> ::= <table-item-name> [<subscript>] [<table-dereference>]`. |

## Declarations (Section 2)

| Topic | Choice | Basis |
|---|---|---|
| Type name or table type name | Without a structure specifier, `TABLE T(9) N;` is recorded as an entry whose item type is the type name `N`; whether `N` is an item type name or a table type name is decided by semantic analysis. | 2.1.2: `<table-description>` allows both `<entry-specifier>` (with `<item-type-description>`) and `<table-type-name>`. |
| Bits per entry | After `T`, a name is taken as the bits-per-entry if an entry specifier follows it, or if it is followed by a semicolon and a table body; otherwise it is the type name of the entry. | 2.1.2.2: `T [<bits-per-entry>]` followed by an entry specifier that may begin with a type name. |
| Words per entry | After `W`, a name directly followed by POS is the type name of the specified item; otherwise a formula there is the entry size. | 2.1.2.4: the specified item description ends with POS. |
| Status size | In `STATUS N (V(A), V(B))`, a name directly followed by a parenthesis is the status size, and the parenthesis begins the status list. | 2.1.1.6: `STATUS [<status-size>] ( <status-list> )`. |
| Repetition counts | In a table or block preset, a formula followed by a parenthesized list is a repetition count. A name with a parenthesized list (`N(1,2)`) is recorded as a name with a list; semantic analysis decides whether it is a repetition. | 2.1.6: `<repetition-count> ( <preset-values-option>,... )`, where the count may be a named constant. |
| Block presets | In a block preset, a parenthesized element is the preset list of a table or block of the block. | 2.1.6: `<block-preset-values-option>` with `( <table-preset-list> )` and `( <block-preset-list> )`. |
| Subroutine declaration or definition | After the heading and its semicolon, a declaration (including `BEGIN` with declarations only) makes a subroutine-declaration; a statement, or `BEGIN` with at least one statement, makes a subroutine-definition. A body with only null statements is a definition that violates 3.1. | 3.0, 3.1: "A `<subroutine-body>` must contain at least one non-null `<statement>`"; a `<subroutine-declaration>` "contains no executable code". |
| Compool declarations | A compool module accepts only external, constant, type, define, overlay and null declarations, and groups of them. | 1.2.1, 2.0: `<compool-declaration>`. |

## Define processing (2.4, 2.4.1)

| Topic | Choice | Basis |
|---|---|---|
| When a define applies | A define-declaration applies to the text after its semicolon, in its scope and the scopes it encloses. Scopes are the module, the program-body and each subroutine. | 2.4: "a `<define-name>` is known in the scope containing its declaration and may be redeclared in an inner scope"; 1.3.2 lists the scopes. |
| Names being declared | Where a name is being declared (data, types, statement names in LABEL, subroutines, formal parameters, program and compool names), it is not expanded even if it is a define-name. The declaration hides an outer define-name of the same spelling within its scope. | 2.4.1: "A `<define-call>` must not be used as the `<name>` being declared within a declaration" or as a formal parameter; 2.4: define-names may be redeclared in an inner scope; 3.0 requires a subroutine-declaration "when the name of the subroutine is the same as a `<define-name>` in an enclosing scope", which presupposes that the inner name hides the define-name. |
| Actual parameter list | Blanks and line ends may stand between the define-name and the list. If the define-name is the last symbol of an expansion, the list is read from the text that follows the call. | 2.4.1: the expansion is scanned "as though [its symbols] had appeared in the original text"; 8.5 permits blanks between symbols. |
| Line ends in parameters | A quoted actual parameter may extend across lines; an unquoted one may not. Line ends in define-strings and quoted parameters are kept in the substituted text, where they separate symbols. | 8.2 names quoted define parameters among the symbols that may extend across records. |
| `!` in a define-string | `!!` stands for `!`; `!` followed by a formal parameter letter (in either case) is a reference to it. Any other `!` is reported as an error when the define is called. | 2.4: "Reference to a `<formal-define-parameter>` within the `<define-string>` is indicated by preceding the parameter name with an exclamation point. [...] the exclamation point (!) can be used as simple characters by doubling them." |
| Circular definitions | The define layer detects a define-call within its own expansion. Semantic analysis also reports a define-declaration whose define-string calls its own define-name, directly or through define-names declared in the same scope: every call of such a definition is circular. Cycles through define-names of other scopes depend on the scope of the call and are found only when the call is expanded. | 2.4 Constraints; 2.4: calls in a define-string are expanded "using the definition active in the scope of the `<define-call>`". |

## Directives (Section 9)

| Topic | Choice | Basis |
|---|---|---|
| Directive words | The word after `!` is never a define-call; the rest of a directive is scanned like other text. | 9.0: the word following the exclamation point identifies the directive. |
| Placement | A directive must follow BEGIN, END, START, DEF, REF, ELSE, FALLTHRU or a semicolon, or the colon of a case-index-group or default-option. A directive that follows another directive follows that directive's semicolon. At the start of a fragment (a text parsed as declarations, statements, a formula or directives) the preceding symbol is unknown, and the directive is accepted. A compool-directive must follow START or another compool-directive. | 9.0, 9.1 Constraints. |
| Other directives | The 22 directives of 9.0 are recognized; any other word after `!` is an error. This implementation adds no directives. | 9.0: "Each implementation can specify `<directives>` in addition to those described here". |
| File names | The `<character-literal>` of `!COPY` and the `<compool-file-name>` of `!COMPOOL` name a unit of the source set given to the front end: first by exact name, then ignoring case. | 9.1, 9.2.1: the file name is "implementation-dependent". |
| Compool directives | Only the define-names of the designated compool are made available during parsing, because they change how the module is scanned; the names declared there are a matter of semantic analysis. If the compool is not available, or the directive names no compool file, a warning is given. This implementation has no implicit unnamed compool. | 9.1: "If it is omitted, an implicit unnamed compool is assumed", whose contents the standard does not define. |
| Suppressed text | After an active `!BEGIN`, the text is divided into symbols (so that comments and literals are skipped as units) without reporting errors, and only `!BEGIN` and `!END` are recognized. | 9.2.2: "all symbols are ignored except nested !BEGIN/!END symbol pairs and the !END symbol which terminates suppression"; 1.3.1: "the suppressed source may contain errors". |
| Pairing | `!BEGIN` and `!END` are paired over the whole source unit. | 9.2.2 requires pairing within a module; a unit that holds several modules is checked as a whole. |

## Fragments

Most examples in the documents are fragments, not modules. The test harness gives a start
symbol (`org.j73.spi.StartSymbol`) with each text:

| Start symbol | Accepted text |
|---|---|
| `MODULE` | `<complete-program>`: one or more modules (1.1). |
| `DECLARATIONS` | declarations, followed by subroutine definitions, as in a procedure module (1.2.2). |
| `STATEMENTS` | declarations, followed by statements: the inside of a program-body without BEGIN and END (1.2.3, 3.1). |
| `FORMULA` | declarations, followed by one formula. |
| `DIRECTIVE` | directives only. |

## Inconsistencies in the standard

| Place | Observation | Effect |
|---|---|---|
| 2.4.1, example `MAKEDEF(NEW, HELLO)` | The expansion `DEFINE NEW "HELLO";` declares the define-name NEW, but NEW is a reserved word (8.2.2 lists `NEW*`), which "cannot be used as `<names>`". | The front end rejects the expansion. `DefineTest` checks the example with another name. |
| Syntax equations | Misprints in the equations are listed in `grammar-notes.md`. | Read as described there. |

## Semantic analysis (Sections 1 to 7, 9)

The constraints of the standard and how they are checked are listed in `constraints.tsv`, one
row per constraint sentence of `testdata/spec/clauses.tsv`. Its classes: `static` (checked by
semantic analysis), `front-end` (checked while scanning and parsing), `runtime` (depends on values
that are in general known only at run time; checked by the semantic analysis when the values are
known at compile time, and otherwise by the interpreter during execution),
`program` (concerns a complete program of several modules), `warning` (reported as a warning, as
the standard asks), `vacuous` (checked, but no program that satisfies the other constraints can
violate it) and `commentary` (a sentence of a constraints paragraph that restricts no program).

| Topic | Choice | Basis |
|---|---|---|
| Modules | Each module of a text is analyzed as though it had been submitted separately. The constraints on a complete program (exactly one main program module, unique external names, a DEF for each REF) are therefore not checked by `check`. | 1.1, Note: a compiler that accepts a file with several modules "must process each `<module>` as though it had been submitted separately". |
| Fragments | A text parsed as statements or a formula is analyzed as the body of a main program; a text parsed as declarations as the declarations of a procedure module. | The documents' examples are fragments of such bodies. |
| Compile-time values | Values known at compile time (5.0) are computed exactly and then brought to the range and precision of the target machine given by the profile: integers are checked against MININT and MAXINT of their size, fixed values are kept in the implemented precision IMPLFIXEDPRECISION, floating values are rounded to IMPLFLOATPRECISION mantissa bits. | 5.0: "All compile-time computations are performed using the range and precision parameters of the target machine." |
| Truncation without attribute | Where a type has no round-or-truncate attribute, conversion to that type truncates towards minus infinity (as T). | 2.1.1.1, 2.1.1.2, 2.1.1.3: "If the attribute is omitted, truncation in an implementation-dependent manner will occur." |
| Floating results | The compile-time result of a floating operator is rounded to the nearest value of the implemented precision, ties to even; with FLOATFORMAT `mil-std-1750a` it is truncated toward minus infinity, as MIL-STD-1750A 4.1.8 truncates every floating result. | 5.1.2, Note: "Floating formulas are evaluated in an implementation-dependent manner with respect to how exact results are approximated to the implemented precision." |
| Literal conversion | A real literal converted to a fixed type is rounded or truncated, according to the attribute of the context, with respect to the implemented precision of the fixed type. | 2.1.1.3: "Rounding and truncation take place with respect to the implemented precision of the fixed type"; 8.3.1. |
| Floating formats | `FLOATFORMAT=ieee754`: binary32 for implemented precisions up to 24 bits, else binary64; mantissa bits include the hidden bit. `FLOATFORMAT=mil-std-1750a`: 32-bit format (24-bit two's complement mantissa) up to 23 bits, else the 48-bit format (40-bit mantissa), both with an 8-bit two's complement exponent. MAXFLOAT, MINFLOAT, FLOATUNDERFLOW, FLOATRELPRECISION and the BITSIZE of floating items follow from the format. | 1.4: the floating parameters describe "the implementation's floating point representation". |
| Status types of status constants | A status constant belongs to the status types declared in the visible scopes (including those made available from compools) whose status lists contain it. Where 7.0 lists no disambiguating context, a constant that belongs to exactly one visible status type takes that type; otherwise a status conversion is required. | 7.0, Status: "A `<status-conversion>` [...] will be required when a status constant belongs to more than one type and it is used in a context other than those enumerated above". |
| Default status size | The minimum number of bits needed for the representations, excluding a sign bit, and at least one. | 2.1.1.6: the size "defaults to the minimum needed for the representation as an integer value"; a type of zero bits would have no BITSIZE (6.3.8). |
| Relational status operands | The two status types must be equivalent, including the size attribute. | 5.2.1: "their types must be identical". |
| Indices of constant tables | An index of a constant table must have a type equivalent to that of its dimension; implicit conversion is not applied. | 6.2: "the type of each `<index>` must be the same as the type of the corresponding `<dimension>`", whereas 6.1 adds "or be implicitly convertible to". |
| Output parameters | The types of an item output parameter and its actual parameter must be implicitly convertible in both directions (unless BYRES, which needs only the direction from formal to actual), since the value is passed in and out. | 3.3: value-result binding assigns the actual to the formal on entry and the formal to the actual on exit; "the rules for implicit attribute conversion apply". |
| Parameter bindings of headings | Headings that must match (a subroutine-declaration and its definition; a formal subroutine parameter and each actual subroutine) must also have the same parameter binding for each parameter, as written: BYREF, BYVAL, BYRES or none. | 3.0: the headings "must have identical attributes, and the parameters (both input and output) must agree in number, type, and order"; 3.3: actual and formal subroutines "must match exactly, as described in Section 3.0 constraints". The binding is part of the heading. A module that calls a subroutine through its REF declaration, or through a formal parameter, knows only that heading and must pass the arguments as it prescribes. |
| Recursive calls | A call of a subroutine within its own body that is not declared REC is reported as a warning. | 3.1, 3.2: a subroutine "must not be invoked recursively if it is not declared REC" restricts executions, not the text. |
| Statement names in GOTO | The statement name of a GOTO statement, abort phrase or statement-name actual parameter must label a statement in the same subroutine or program-body (or be a formal statement-name parameter of the current subroutine). A statement name that is only declared (LABEL) or declared in a REF specification labels a statement in another module. | 4.7, 4.5, 3.3. |
| "Must not follow a statement" | A directive follows a statement if it stands after the first statement of a program-body or subroutine-body, outside the nested subroutine definitions that follow the statements. | 9.5, 9.7.2, 9.10. |
| "Declared prior" | A name used in !TRACE or !INTERFERENCE is declared prior to the directive if its declaration stands earlier in the text, or if it was made available by a compool-directive. | 9.4, 9.5. |
| Overlay locations | A data name that appears twice in overlay-declarations of the same analysis, or twice in one overlay-declaration, is given more than one physical location. | 2.6: "`<Overlay-declarations>` cannot be used to specify more than one physical location to any data object." |
| Compool names | A compool-declared name makes available the names that 9.1 lists. The type names, the table of a table item, the items of a parenthesized table, the components of a parenthesized block and the status lists and status type names of a table's dimensions are added if they are declared in the compool itself. | 9.1. |
| Unnamed compool | A compool-directive without a file name makes no names available (see Directives). | 9.1. |

## Storage layout (2.1.2, 2.1.4, 9.11)

Where the standard leaves the layout to the implementation, J73-jvm allocates as follows.

| Topic | Choice | Basis |
|---|---|---|
| Allocation order | Items of an ordinary table entry are allocated in the order of their declarations (the items of a like-option keep their positions). Without !ORDER a packed item takes the first place in the entry that the packing rules allow; with !ORDER it takes the first such place after the item declared before it. | 2.1.2.3: without !ORDER the items "will be reordered, if necessary, to reduce the storage"; 9.11. |
| Unpacked items | An item with packing N starts at bit 0 of a word of its own and occupies the bits of its implemented precision (IMPLINTSIZE, IMPLFIXEDPRECISION) or its BITSIZE. | 2.1.2.3: N "indicates that the items are not packed. No items share a word." |
| M packing | M packing is the same as D packing. | 2.1.2.3: "The exact meaning is implementation-dependent." |
| Dense packing | A non-character item shorter than a word does not cross a word boundary; an item of a word or more starts on a word boundary; a character item starts on a byte boundary (BYTEPOS). | 2.1.2.3, D packing (a), (b): an implementation "may (but need not) allocate the bytes of other character items on byte boundaries". |
| Tight tables | An entry of a tight table is counted as one word for NWDSEN. | 6.3.10 counts "words of storage allocated to each entry"; a tight entry lies within one word (2.1.2.2). |
| Specified items with `POS(*, w)` | The item starts at bit 0 of word w and occupies the bits of an unpacked item of its type. | 2.1.2.4: "the item should occupy the same amount of storage and be aligned in the same way it would if it were allocated outside a table". |
| Blocks | The components of a block that no overlay-declaration places are allocated one after the other in declaration order; an item takes the words of its implemented precision, a table all its words. Each overlay-declaration of the block takes the words of its longest overlay-string, whose elements and spacers follow one another. | 2.1.4: "No allocation order is implied by the order of the declarations within a block"; 2.6. |
| Overlay-declarations outside blocks | The names of an overlay-declaration outside a block occupy a region of their own, as long as its longest overlay-string; each overlay-string starts at the beginning of the region. | 2.6. |
| Absolute addresses | An overlay-address is the value of LOC for the first word of the overlay: the overlay begins at word `address / LOCSINWORD`. The address must be a positive multiple of LOCSINWORD (0 is NULL), and the overlay must lie within the storage and must not extend across its middle word (see Storage under Execution), where static data and the stack meet. The analysis rejects other addresses. Data at an absolute address belongs to the module that allocates it: an overlay-declaration with an address cannot name data declared by a REF specification. | 2.6: "The meaning of an `<overlay-address>` is implementation-dependent and machine dependent." |
| Overlap of absolute overlays | Overlay-declarations with addresses may overlap one another and share those words. The analysis warns about two such declarations that overlap unless an interference-directive relates a name of the one to a name of the other. | 9.5: overlap "as a result of absolute addresses in separate overlays, must be stated by the use of an `<interference-directive>`"; neither engine relies on its absence. |
| Items outside tables | An item occupies the bits of its implemented precision (IMPLINTSIZE, IMPLFIXEDPRECISION) or its BITSIZE, starting at bit 0 of its first word. | The standard does not say where within its words an item lies. |
| Order of table entries | The entries of a table with several dimensions are stored in the order in which a preset initializes them: the last index varies fastest. | 2.1.6: entries "are normally initialized in order, the first entry being the one with the lowest value of each dimension index, and proceeding with the rightmost indices increasing most rapidly"; the storage order itself is not specified. |

## Execution (interpreter)

The interpreter executes the bound tree of the semantic analysis. Where the standard leaves the
effect of a program to the implementation, it behaves as follows.

| Topic | Choice | Basis |
|---|---|---|
| Violated run-time constraints | A violated constraint of the class `runtime` stops the program: a message on standard error names the place, the rule and the constraint (for example `[constraint 6.1/C7]`), and the exit status is 70. | The standard says what a program must not do, not what happens when it does; for an oracle the only useful answer is to stop and report. |
| Values | Formulas are computed with the same rules as compile-time values (`ValueOps`): integers and fixed values exactly, a floating result rounded to the nearest value of the implemented precision, ties to even (truncated toward minus infinity with FLOATFORMAT `mil-std-1750a`), after every operation. A fixed value is rounded to the fraction bits of its storage only when it is stored, according to the round-or-truncate attribute of the variable. | 5.1.2, note: "Floating formulas are evaluated in an implementation-dependent manner with respect to how exact results are approximated to the implemented precision"; 5.1.3. |
| Storage | Data lives in words of BITSINWORD bits, as many as a pointer of BITSINPOINTER bits can address (at most 2^26). Word 0 is never allocated; static data follows from word 1 on in the lower half, the automatic data of each invocation lies in a frame on a stack that grows downwards from the top of the upper half. | 2.1.5 specifies the permanence of storage, not its addresses. |
| Data at absolute addresses | The overlays with an absolute address are placed and preset before the program starts, unlike other static data, which is allocated and preset when the program first refers to it: data at an absolute address can be reached in other ways too (through an overlapping overlay, 9.5), so a later preset could overwrite a value. Other static data skips their words; when one lies in the upper half, the stack starts below the lowest such overlay, and a program whose stack would reach it stops with the run-time error for a stack that is too deep. Words of such an overlay without a preset are undefined like other uninitialized data. | 2.1.6: "Initial values are values of the variables after a module has been loaded but prior to any dynamic reference to the variables"; 2.6 does not specify when an overlay is allocated. |
| Representation | Integers and status values in two's complement, fixed values as scaled two's complement integers, floating values in the format of FLOATFORMAT (IEEE 754 binary32/binary64, or the 32-bit and 48-bit formats of MIL-STD-1750A, 4.1.5 and 4.1.6 of that standard), characters as ASCII codes, one per byte. REP, overlays and conversions between bit strings and other types see these representations. | 1.4: the machine parameters describe "the implementation's floating point representation"; the standard fixes no representation of the other types. |
| Pointers | A pointer is the address of a word times LOCSINWORD; NULL is 0. LOC of a statement name or subroutine is the address of a word reserved for it. A pointer is valid if it is the address of a word of the address space. | 2.1.1.7, 6.3.1, 6.1 constraint "the implementation-defined set of valid values for pointers". |
| Uninitialized data | Data that has received no value consists of zero bits, except in the fill mode of the interpreter (`-Dj73.fill=SEED` or `-Dj73.fill=ones`), which starts it with pseudo-random words or one bits. Programs that rely on zero bits are not valid golden test cases; the golden programs and the book examples give the same results in both fill modes. Value-result binding copies an undefined actual parameter of an equivalent type bit for bit, so that an undefined value that is no value of the type (such as a NaN pattern) does not stop the program on entry or exit. `!INITIALIZE` presets the STATIC data without presets that follow it in its namescope to zero bits (9.10). | 2.1: "The value of an uninitialized data object is undefined until it receives a value in an executable statement." |
| Allocation of static data | Static data is allocated, and preset, when the program first refers to it. Presets are known at compile time, so this cannot be told apart from allocation before the program starts. | 2.1.6: a preset value is a `<compile-time-formula>`. |
| Order of evaluation | Operands are evaluated from left to right. In an assignment the formula is evaluated first, then the variables from left to right. The actual parameters of a call are evaluated from left to right before the invocation. | 3.3: "The order of evaluation of actual parameters is unspecified"; 4.1 and 5.0 do not fix an order. AND and OR with one-bit operands are short-circuited, as 5.2 requires. |
| Parameter binding | The standard rules of 3.3 apply: reference binding for tables and blocks, value binding for input items, value-result binding for output items. An item parameter declared BYREF whose actual parameter has another type or does not start at bit 0 of a word is passed through a temporary with value or value-result binding. | 3.3: "the compiler shall allocate a temporary variable" in that case. |
| Recursion and re-entrance | A subroutine that is invoked while an invocation of it is active must be declared REC; otherwise the run stops (constraints 3.1 and 3.2). A program runs as a single task, so a re-entrant invocation is always a recursive one. | 3.1: RENT means the subroutine "may therefore be executed concurrently in a concurrent processing environment"; the interpreter runs one task. |
| STOP and ABORT | The value of a STOP formula is the exit status of the program; without a formula it is 0. An ABORT that no active call with an abort phrase handles ends the program with exit status 1 (see runtime-io.md). | 4.9: the value is made available to the environment, "where its semantics are implementation-dependent"; "Absence of an `<integer-formula>` implies the value is not determined"; 4.10. |
