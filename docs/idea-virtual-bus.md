# Idea: a virtual bus mapped into J73 storage

Status: idea for a future extension, not planned or implemented.

This note describes a way to connect J73 programs to a simulated data bus driven from Java. The bus
data would live in a `MemorySegment` (or a similar buffer) that J73 programs reach through
data declared at absolute addresses. Java would clock the bus, write input data, invoke J73
subroutines and read the output data. The aim is closed-loop demonstrations: a J73 controller
working against a plant model written in Java, and later perhaps against an external flight
simulator.

## 1. Anchors in MIL-STD-1589C

**Absolute addresses (2.6).** An overlay-declaration may begin at an absolute address:

```
OVERLAY POS(16#F000#) : BUSIN, BUSOUT;
```

The standard says that "the meaning of an `<overlay-address>` is implementation-dependent and
machine dependent." An implementation may therefore define that addresses in a given window
denote the words of a bus buffer. This definition would be recorded in `docs/interpretations.md`.
An absolute address must not appear in an overlay-declaration within a block or block type (2.6).

**Interference (9.5).** Overlap that results from absolute addresses in separate overlays must be
stated with an interference-directive; the compiler may otherwise assume that distinct data names
denote distinct storage.

**Bit layouts (2.1.2.4).** Specified tables with `POS(bit, word)` describe message formats with
bit fields directly.

**Linkage (9.3).** The linkage-directive names an implementation-dependent linkage for a
subroutine that does not follow the standard J73 conventions. It is a possible way to mark the
subroutines a host invokes, should they need a linkage of their own.

**What the standard does not cover.**
- 1589C says nothing about invoking J73 subroutines from code written in another language. A DEF
  subroutine may be invoked from the main program module or from another procedure module (1.2.2);
  invocation from a Java host is an implementation matter outside the standard.
- 1589C has no interrupts, tasks or other concurrency. Any such mechanism is an extension.

## 2. State of the implementation

- The parser and the semantic analysis accept absolute addresses (`Parser.java`, production
  absolute-address; `sema/Overlays.java` checks the constraint on blocks).
- The interpreter rejects them at run time: "an overlay-declaration with an absolute address is not
  supported" (`interp/Storage.java`).
- `rt/Memory` is a word memory addressed by bit. Bit 0 of a word is its most significant bit; the
  word size is BITSINWORD. Static data is allocated upwards from word 1 in the lower half; the stack
  grows downwards from the top of the upper half.
- The bytecode compiler keeps the members of overlay-declarations in this shared memory with the
  interpreter's layout (`docs/bytecode-backend.md`, section 3). A bus window in `Memory` would
  therefore serve both back ends at once.

## 3. Execution model

**Recommended: a synchronous cyclic executive.** Java is the clock. In each frame (for example
20 ms at 50 Hz):

1. the bus writes the input data into the window;
2. Java invokes a J73 subroutine, for example `DEF PROC FRAME;`;
3. the bus reads the output data from the window.

Benefits:
- J73 code and the bus never run at the same time, so there are no data races, and the compiler's
  optimizations (such as keeping static scalars in locals during a run) stay valid.
- A run is deterministic. A controller together with its plant model gives the same output on every
  engine, so it can be a golden case.

**Asynchronous variant.** If the bus later runs on its own thread, the window is double-buffered:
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
| Absolute overlays with a bus window in `Memory`; the window defined by profile properties | small to medium | The window must not collide with static data (from below) or the stack (from above); the cost of the additional range check in word access has to be measured |
| Host API: load a program, initialize its presets, invoke DEF subroutines repeatedly, on both engines | medium | A new public interface; defines what STOP and ABORT mean in continuous operation |
| Bus simulator in Java (bus controller, remote terminals, frame schedule) | medium | Plain Java, testable on its own |
| Demonstration: closed loop with a plant model in Java | small to medium | Deterministic, as a golden case |
| Optional: bridge to an external flight simulator | medium | A separate process; not part of `verify` |

## 5. Why it fits this project

- **The `mil1750a` profile.** It has 16-bit words with the most significant bit first. A
  MIL-STD-1553B bus also carries 16-bit data words, at most 32 per message, between a bus
  controller and up to 31 remote terminals. J73, MIL-STD-1750A and MIL-STD-1553B were a common
  combination in US Air Force avionics of the 1980s, so a simulated 1553-style bus would be
  historically consistent.
- **Fixed types get a real purpose.** Types such as `A,R 14, 0` are the arithmetic that controllers
  of that era used. The golden cases so far show them only in Rosetta tasks.

## 6. Possible demonstrations

In increasing order of size:

1. **Tank level or thermostat.** A PI controller in J73 with fixed types; the plant in Java. Small,
   and a good first golden case.
2. **Inverted pendulum on a cart.** Not trivial but still clear; striking with a graphical display.
3. **Pitch attitude hold** with a linear aircraft model in Java. An air data computer and an
   inertial unit are simulated remote terminals; the J73 autopilot is the mission computer.
4. **External flight simulator.** FlightGear can send flight data over UDP in a user-defined
   ("generic") protocol and accept control inputs the same way. A Java bridge would pack the data
   into bus words for the J73 autopilot. The computational load of a 50 Hz controller is small
   enough even for the interpreter. The simulator stays a separate process.

## 7. Risks

- **Own semantics.** The meaning of the bus window is a definition of this implementation, not of
  the standard. It does not affect the existing golden cases, but it must be documented in
  `docs/interpretations.md`.
- **A new API.** The project would have a Java interface to maintain for the first time.
- **External dependency.** A flight simulator stage depends on software outside the project; it
  should stay an example outside the build.

## 8. Suggested order

1. Absolute overlays with the bus window.
2. The host API.
3. The bus simulator.
4. The tank or pendulum controller as a golden case.

After these steps it can be decided whether the aircraft or flight simulator stage follows.
