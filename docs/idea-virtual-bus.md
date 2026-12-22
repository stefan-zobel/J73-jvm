# Idea: a virtual bus mapped into J73 storage

Status: idea for a future extension. Its first four building blocks are implemented (section 2):
absolute addresses, the bus compool J73BUS of variant A ([`runtime-bus.md`](runtime-bus.md)), a
simulated MIL-STD-1553B bus ([`bus-mil1553.md`](bus-mil1553.md)), and a first closed loop, a tank
level controller, as a test case. The larger demonstrations of section 6 are not planned yet.

This note describes a way to connect J73 programs to a simulated data bus driven from Java. The bus
data would live in a `MemorySegment` (or a similar buffer) that J73 programs reach through
data declared at absolute addresses. Java would clock the bus, write input data, invoke J73
subroutines and read the output data. The aim is closed-loop demonstrations: a J73 controller
working against a plant model written in Java, and later perhaps against an external flight
simulator.

## 1. Anchors in MIL-STD-1589C

**Absolute addresses (2.6).** An overlay-declaration may begin at an absolute address:

```
OVERLAY POS(61440) : BUSIN, BUSOUT;
```

The standard says that "the meaning of an `<overlay-address>` is implementation-dependent and
machine dependent." This implementation takes it as the value of LOC for the first word of the
overlay (`docs/interpretations.md`, "Absolute addresses"); on `mil1750a`, whose addresses are
words, `POS(61440)` is word 61440 (hexadecimal F000). An absolute address must not appear in an
overlay-declaration within a block or block type (2.6).

**Interference (9.5).** Overlap that results from absolute addresses in separate overlays must be
stated with an interference-directive; the compiler may otherwise assume that distinct data names
denote distinct storage.

**Bit layouts (2.1.2.4).** Specified tables with `POS(bit, word)` describe message formats with
bit fields directly.

**Linkage (9.3).** The linkage-directive names an implementation-dependent linkage for a
subroutine that does not follow the standard J73 conventions. It is a possible way to mark the
subroutines a host invokes, should they need a linkage of their own.

**External procedures (1.2.2, 9.1).** A compool module can declare REF procedures that a
program invokes like any other subroutine. The input/output library J73IO is supplied this way
(`docs/runtime-io.md`): its procedures are declared in J73 and implemented by the runtime. A bus
library could be supplied the same way.

**What the standard does not cover.**
- 1589C says nothing about invoking J73 subroutines from code written in another language. A DEF
  subroutine may be invoked from the main program module or from another procedure module (1.2.2);
  invocation from a Java host is an implementation matter outside the standard. The variant of
  section 3 in which the program invokes the bus avoids this.
- 1589C has no interrupts, tasks or other concurrency. Any such mechanism is an extension.
- 1589C has no notion of data that change outside the program (there is no counterpart to
  `volatile`). Bus data that change only during the invocation of an external procedure need none:
  to the program they are changed by that procedure.

## 2. State of the implementation

- **Absolute addresses work in both engines.** The analysis checks an overlay-address against the
  rules of this implementation (`sema/Overlays.java`). `interp/Storage.java` places and presets the
  overlays with an address before the program starts; the bytecode compiler takes the same layout
  through `interp/StaticStorage.java` and reserves the regions in its class initializer
  (`docs/bytecode-backend.md`, section 3). Static data skips the regions, and a region in the upper
  half lowers the top of the stack. Access to their words costs nothing extra. The constructs
  `Absolute_overlay` and `Absolute_stack` (a buffer at word 61440 defined in a procedure module and
  declared in a compool) run on both engines.
- The interference-directive (9.5) is parsed and checked, and the analysis warns about absolute
  overlays that overlap without one. No engine relies on its absence: neither assumes that
  distinct data names in storage denote distinct storage. The compiler keeps only static scalars
  outside storage in locals, never words of storage.
- `rt/Memory` is a word memory addressed by bit. Bit 0 of a word is its most significant bit; the
  word size is BITSINWORD. Static data is allocated upwards from word 1 in the lower half; the stack
  grows downwards from the top of the upper half.
- The bytecode compiler keeps the members of overlay-declarations in this shared memory with the
  interpreter's layout (`docs/bytecode-backend.md`, section 3). A bus buffer at an absolute address
  therefore serves both back ends at once.
- **The bus compool J73BUS is supplied** (variant A of section 3; `docs/runtime-bus.md`). A program
  opens a device written in Java with `BUSOPEN`, giving it the value of LOC of a window of storage
  and the number of its words, and advances it one frame with each `BUSFRAME`. Devices implement
  the Java interface `org.j73.bus.BusDevice` and are found with `ServiceLoader`; the device `LOOP`
  is supplied for tests. Both back ends run the same Java code (`org.j73.rt.Bus`), and the
  bytecode compiler translates programs that use J73BUS.
- **A MIL-STD-1553B bus is simulated** (`docs/bus-mil1553.md`). The J73 program is the bus
  controller: it writes command words into message blocks of its window, and each `BUSFRAME` sends
  the messages to remote terminals written in Java, with status words, broadcast, terminal to
  terminal transfers, some mode codes, a bus time per frame and faults chosen by options. The
  device `MIL1553` has terminals that return the data they receive; a plant model attaches its own
  terminals through the package `org.j73.bus.mil1553`.
- **A closed loop runs as a test case.** The construct case `testdata/constructs/Tank_controller`
  is a PI level controller with fixed types and the bus controller of a tank on the simulated bus;
  the tank is the test device `TANK` (`TestDevices.Tank`, only in the tests). Its expected output
  comes from an independent reference model, `scripts/tank_model.py`, which computes the plant with
  the same floating operations and the controller's fixed arithmetic exactly by the rules of
  MIL-STD-1589C. Both engines reproduce it, and the compiler translates the controller.

## 3. Execution model

**Recommended: a synchronous cyclic executive.** The bus and the J73 program never run at the same
time. In each frame (for example 20 ms at 50 Hz) the bus writes the input data into the bus
buffer, the J73 code computes, and the bus reads the output data from the buffer. There are two
ways to arrange this.

**Variant A, recommended: the program invokes the bus.** The main program owns the frame loop and
invokes an external procedure of a bus compool at each frame boundary:

```
START !COMPOOL ('J73BUS');
PROGRAM CONTROLLER;
  BEGIN
  TABLE BUSMEM W 32;
    ITEM WD U 16 POS(0,0);
  OVERLAY POS(61440) : BUSMEM;
  ITEM RUNNING B 1 = TRUE;
  IF BUSOPEN('TANK', ' ', LOC(BUSMEM), WORDSIZE(BUSMEM)) <> V(NORM);
    STOP 1;
  WHILE RUNNING;
    BEGIN
    BUSFRAME(: RUNNING);
    "compute the outputs from the inputs in the buffer"
    END
  END
TERM
```

During `BUSFRAME` Java reads the outputs, advances the plant model by one frame and writes the
next inputs. The device name `TANK` is an example; `docs/runtime-bus.md` defines the procedures.
- The program is an ordinary complete program, with a main program module, and needs nothing
  outside the standard except the implementation of the external procedures, as J73IO does.
- The bus data change only during the invocation of an external procedure, which is ordinary J73
  semantics.
- STOP and ABORT keep their meaning; the program ends when the bus procedure reports the end of
  the run, for example through an output parameter that ends the loop.
- No new host API is needed; both engines already invoke the external procedures of J73IO.
- The window need not be at an absolute address: J73BUS takes the value of LOC of any table that
  stays allocated while the device is open. An absolute address fixes the place of the buffer as
  the shared memory of a bus interface would.

**Variant B: the host invokes the program.** Java is the clock and invokes a J73 subroutine, for
example `DEF PROC FRAME;`, in each frame. This needs a host API on both engines and definitions the
standard does not give: whether and when the main program body runs, how the presets are
initialized, and what STOP and ABORT mean in continuous operation.

Benefits of both variants:
- J73 code and the bus never run at the same time, so there are no data races, and the compiler's
  optimizations (such as keeping static scalars in locals during a run) stay valid.
- A run is deterministic. A controller together with its plant model gives the same output on every
  engine, so it can be a golden case.

**Asynchronous variant.** If the bus later runs on its own thread, the buffer is doubled:
the bus writes one buffer while the program reads the other, and the buffers are swapped at a frame
boundary. Remote terminals of real data buses commonly double-buffer their data for the same
reason, so that a message is never half old and half new.

**Interrupts.** The recommendation is deferred interrupts: the host invokes a registered DEF
subroutine between two frames. Preemption in the middle of a subroutine would be possible in the
interpreter at statement boundaries. The bytecode would have to poll at every loop back edge, which
costs performance and complexity, and a control loop does not need it.

## 4. Building blocks

| Building block | Effort | Notes |
|---|---|---|
| Absolute overlays in `Memory` | done | Any address in the storage that is a multiple of LOCSINWORD and does not straddle its middle; static data skips the regions and the stack starts below one in the upper half (`docs/interpretations.md`, "Absolute addresses"). No range check in word access. On `j73-32` the arrays of the memory grow up to the highest address used, up to 256 MB for an address near the middle or the top |
| Bus compool (variant A): external procedures such as `BUSFRAME`, implemented in Java | done | The compool J73BUS with `BUSOPEN`, `BUSFRAME` and `BUSSHUT`, supplied like J73IO, on both engines; devices implement `org.j73.bus.BusDevice` (`docs/runtime-bus.md`) |
| Host API (variant B only): load a program, initialize its presets, invoke DEF subroutines repeatedly, on both engines | medium | A new public interface; defines what STOP and ABORT mean in continuous operation |
| Bus simulator in Java (bus controller, remote terminals, frame schedule) | done | The device `MIL1553` and the package `org.j73.bus.mil1553`; the program is the bus controller and writes the schedule into its window (`docs/bus-mil1553.md`) |
| Demonstration: closed loop with a plant model in Java | done | The construct case `Tank_controller` with the test device `TANK` and the reference model `scripts/tank_model.py` (section 2) |
| Optional: bridge to an external flight simulator | medium | A separate process; not part of `verify` |

## 5. Why it fits this project

- **The `mil1750a` profile.** It has 16-bit words with the most significant bit first. A
  MIL-STD-1553B bus also carries 16-bit data words, at most 32 per message, between a bus
  controller and up to 31 remote terminals. J73, MIL-STD-1750A and MIL-STD-1553B were a common
  combination in US Air Force avionics of the 1980s, so a simulated 1553-style bus would be
  historically consistent.
- **Fixed types get a real purpose.** Types such as `A,R 14, 0` are the arithmetic that controllers
  of that era used. Apart from Rosetta tasks, the construct case `Tank_controller` uses them in a
  controller.

## 6. Possible demonstrations

In increasing order of size:

1. **Tank level or thermostat.** A PI controller in J73 with fixed types; the plant in Java. Small,
   and a good first golden case. Done as the construct case `Tank_controller` (section 2).
2. **Inverted pendulum on a cart.** Not trivial but still clear; striking with a graphical display.
3. **Pitch attitude hold** with a linear aircraft model in Java. An air data computer and an
   inertial unit are simulated remote terminals; the J73 autopilot is the mission computer.
4. **External flight simulator.** FlightGear can send flight data over UDP in a user-defined
   ("generic") protocol and accept control inputs the same way. A Java bridge would pack the data
   into bus words for the J73 autopilot. The computational load of a 50 Hz controller is small
   enough even for the interpreter. The simulator stays a separate process.

## 7. Risks

- **Own semantics.** The meaning of an overlay-address is a definition of this implementation, not
  of the standard; it is documented in `docs/interpretations.md` and does not affect the existing
  golden cases.
- **A new API.** Variant A brought a small public Java interface for devices,
  `org.j73.bus.BusDevice` with `Window` and `BusException`. Variant B would add a host API that
  loads and invokes programs, a much larger interface to maintain.
- **Addresses of formal parameters.** Bus code is likely to pass buffers by reference and apply LOC
  or REP to them. The bytecode compiler handles this when the buffers live in storage, as buffers
  at absolute addresses or named in overlay-declarations do: the formal parameter then receives
  the first word of its actual parameter. The compiler still declines, and the whole program falls
  back to the interpreter, in these cases (see `docs/bytecode-backend.md`, section 10, "Formal
  parameters in storage"):
  - a formal table with a * dimension in storage. Generic routines over buffers of any length, such
    as a checksum over `TABLE T(*)`, are common in bus code, so this is the most likely case;
  - a procedure that is called with a buffer in storage and also with a variable outside storage.
    A program avoids this by applying LOC to the other variable as well, or by declaring it in an
    overlay-declaration;
  - a nested subroutine that uses a formal parameter of the enclosing subroutine bound by
    reference in storage, an entry of a tight table as the actual parameter of a formal parameter
    in storage, and a temporary in storage for a call with an abort-phrase.
- **Fixed arithmetic.** Controllers use fixed types, and the compiler declines two forms of them:
  fixed products of more than 63 bits outside a conversion (for example three factors with 31
  fraction bits each on `j73-32`), and assignments to rounded (R) fixed items in storage when the
  value has more fraction bits of implemented precision than the item. The first does not occur
  on the 16-bit profiles. The second affects bus code directly: every item of a bus buffer lies in
  storage, and a field such as `ITEM SP A,R 7,8 POS(0,0)` in a specified table is declined even
  for a plain copy from an `A 3,4` item. One such field makes the whole program run with the
  interpreter. A program avoids it by rounding with an explicit conversion before the assignment,
  as in `SP(1) = (* A,R 7,8 *)(KK * EE);`, or by declaring the fields without R.
- **Speed of storage.** Data in storage cost about 8 to 10 times the Java reference
  (`docs/bytecode-backend.md`, section 10, "Access to the word memory"). A controller at 50 Hz does
  not notice; the remedies listed there would help larger programs.
- **Overlapping buffers.** Overlap of absolute overlays must be stated with an
  interference-directive (9.5). No engine relies on its absence, so a missing directive does no
  harm; the analysis warns when absolute overlays overlap without one.
- **External dependency.** A flight simulator stage depends on software outside the project; it
  should stay an example outside the build.

## 8. Suggested order

1. Absolute overlays, in both engines, with their definition in `docs/interpretations.md` (done).
2. The bus compool of variant A (done: J73BUS, `docs/runtime-bus.md`).
3. The bus simulator (done: MIL1553, `docs/bus-mil1553.md`).
4. The tank or pendulum controller as a golden case (done: the construct case `Tank_controller`).
5. Formal tables with * dimensions in storage, if the controller's routines need them. The tank
   controller does not: it works on its window directly and has no subroutines.

After these steps it can be decided whether the aircraft or flight simulator stage follows.
