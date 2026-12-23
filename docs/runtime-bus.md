# Bus Library of J73-jvm

The compool `J73BUS` connects a J73 program to a device written in Java: a simulated data bus, a
plant model, or a bridge to another program. The device reads and writes a window of the
program's storage once in every frame. The window may lie at a fixed place, given by an
overlay-declaration with an absolute address (MIL-STD-1589C 2.6;
[`interpretations.md`](interpretations.md), "Absolute addresses").

| Part | What it is | How a program gets it |
|---|---|---|
| Compool `J73BUS` | External procedures that open a device, advance it by one frame and close it, declared in a compool module written in J73 | `!COMPOOL ('J73BUS');` |
| Device `LOOP` | A device for tests that returns the outputs of the program, each increased by one | `BUSOPEN('LOOP', ...)` |
| Device `MIL1553` | A simulated MIL-STD-1553B bus whose bus controller is the program ([`bus-mil1553.md`](bus-mil1553.md)) | `BUSOPEN('MIL1553', ...)` |
| Java interface `org.j73.bus.BusDevice` | The interface a device implements; devices are found with `java.util.ServiceLoader` | a class on the class path |
| Java package `org.j73.bus.mil1553` | The bus of `MIL1553` as a library: a device attaches its own simulated terminals ([`bus-mil1553.md`](bus-mil1553.md)) | a class on the class path |

## Design

J73BUS is supplied like J73IO ([`runtime-io.md`](runtime-io.md)): its source is
[`src/main/resources/org/j73/lib/J73BUS.jov`](../src/main/resources/org/j73/lib/J73BUS.jov), a
compool module with `REF PROC` declarations, and a compool-directive whose file name no unit of
the source set has finds it. Both back ends implement its procedures with the same Java code
(`org.j73.rt.Bus`), so a program gives the same output under either.

- **The program owns the frame loop.** The main program opens a device and invokes `BUSFRAME` at
  each frame boundary. During `BUSFRAME` the device reads the outputs of the program from the
  window, advances by one frame and writes the next inputs. The program and the device never run
  at the same time, and a run is deterministic when the device is.
- **The window is ordinary storage.** The program gives `BUSOPEN` the value of `LOC` of the first
  word of the window (6.3.1) and the number of its words. The device defines what the words mean;
  the program describes them with a specified table whose items have positions (2.1.2.4), which is
  how message formats with bit fields are written in J73.
- **No rule beyond the standard.** MIL-STD-1589C has no notion of data that change outside the
  program. The words of the window change only while `BUSOPEN` or `BUSFRAME` runs, so to the
  program they are changed by an external procedure it invoked (1.2.2, 9.1), as an output
  parameter is. Neither back end keeps the words of storage anywhere else across a call.
- **One device at a time.** A run has at most one open device. A simulated bus with several
  terminals is one device.

Three alternatives were considered and not taken:

- **Java invokes the program.** Java could be the clock and invoke a J73 subroutine in each frame.
  MIL-STD-1589C does not define this: it leaves open whether and when the main program body runs,
  how the presets are initialized, and what STOP and ABORT mean between two frames. When the
  program invokes the bus, it is an ordinary complete program and all of these keep their meaning.
- **Interrupts.** MIL-STD-1589C has no interrupts or tasks, and a control loop with a fixed frame
  does not need them. If they are ever added, the simplest form is a subroutine invoked between
  two frames. An interrupt in the middle of a subroutine would force the compiled code to poll in
  every loop.
- **A bus on its own thread.** The program and the bus would then need two buffers, swapped at the
  frame boundary, so that the program never reads a message that is half old and half new.

## Limits and status

| Name | Declaration in J73BUS | Meaning |
|---|---|---|
| `MAXDEV` | `CONSTANT ITEM MAXDEV S 15 = 16;` | The most characters of a device name. |
| `MAXOPT` | `CONSTANT ITEM MAXOPT S 15 = 80;` | The most characters of the options. |

```
TYPE BUSSTAT STATUS (V(NORM), V(NODEV), V(OPTION), V(WINDOW), V(BUSY));
```

| Status | Meaning |
|---|---|
| `V(NORM)` | The device is open. |
| `V(NODEV)` | No device has this name. |
| `V(OPTION)` | The device rejects the options. |
| `V(WINDOW)` | The window is not words of storage (`BASE` is NULL, does not designate the first location of a word, or the window extends beyond the address space; `WORDS` is less than 1), or the device rejects it, for example because it has too few words. |
| `V(BUSY)` | A device is already open; it stays open. |

## Routines

| Routine | Parameters | Effect |
|---|---|---|
| `BUSOPEN(DEVICE, OPTIONS, BASE, WORDS)` | `C MAXDEV`, `C MAXOPT`, `P`, `S 15`; result `BUSSTAT` | Opens the device named `DEVICE` with a window of `WORDS` words from the word that `BASE` designates. Leading and trailing blanks of `DEVICE` and `OPTIONS` are ignored, and the name is compared without regard to case. The device may write the first inputs into the window. |
| `BUSFRAME(: RUNNING)` | output (result binding): `B 1` | One frame of the open device. `RUNNING` is `FALSE` when the device ends the run. |
| `BUSSHUT` | none | Closes the open device. With no device open it does nothing. |

A character literal has at least one character (8.3.4), so a program without options passes a
blank: `BUSOPEN('LOOP', ' ', LOC(BUF), 7)`. `WORDSIZE` (6.3.5) gives the number of words of a
table: `BUSOPEN('LOOP', ' ', LOC(BUF), WORDSIZE(BUF))`.

The window must stay allocated while the device is open: a table declared in the main program, in
a compool or with STATIC, or named in an overlay-declaration with or without an absolute address.
The automatic data of a subroutine that returns while the device is open do not qualify; the
implementation does not check this.

**Errors.** The following end the program with exit status 70 and a message on standard error, as
a violated run-time rule does ([`runtime-io.md`](runtime-io.md), "Program environment and
termination"):

```
run-time error at ctl.jov:14:5: BUSFRAME: no device is open
run-time error at ctl.jov:9:3: BUSOPEN: the device TANK failed: no hardware
run-time error at ctl.jov:14:5: BUSFRAME: the device TANK failed: word 4 is outside the window of 4 words
```

The first is an error of the program; the others are failures of a device, which throws an
exception while it opens or advances, for example when it uses a word outside the window.

**End of the program.** When the program ends, however it ends, an open device is closed. A
failure of the device while it closes is then ignored.

## The device LOOP

`LOOP` is supplied for tests and examples. With a window of w words and h = (w - 1) / 2:

| Words | Written by | Meaning |
|---|---|---|
| 0 | the device | The number of the frame: 0 after `BUSOPEN`, k after frame k. |
| 1 to h | the program | Its outputs. |
| h + 1 to 2h | the device | Its inputs: in frame k, input i is output i plus one, modulo the word size. |

A last word of an even window is not used. The option `FRAMES=n` (n from 0 to 2147483647; blanks
around `=` are allowed, the case of the letters does not matter) sets the number of frames; the
default is 10. `RUNNING` is `TRUE` after frames 1 to n - 1 and `FALSE` after frame n; further
frames change nothing and give `FALSE`. Any other option gives `V(OPTION)`.

## Writing a device

A device is a Java class that implements `org.j73.bus.BusDevice`, has a public constructor without
parameters, and is listed in a file `META-INF/services/org.j73.bus.BusDevice` on the class path.

| Member | Meaning |
|---|---|
| `String name()` | The name `BUSOPEN` finds the device by: letters and digits, at most `MAXDEV` characters. |
| `Connection open(String options, Window window)` | Opens a connection. Throws `BusException` of kind `OPTION` or `WINDOW` to reject the options or the window. |
| `boolean Connection.frame()` | One frame; the result is `RUNNING`. |
| `void Connection.close()` | Called once, by `BUSSHUT` or at the end of the program. |
| `Window` | `bitsInWord()`, `words()`, `get(i)` (unsigned), `getSigned(i)`, `set(i, value)` (the low `bitsInWord()` bits). |

A word has BITSINWORD bits; its bit 0 is the most significant bit, as in the positions of specified
tables (2.1.2.4). The representations are those of [`interpretations.md`](interpretations.md)
("Representation"): integers in two's complement, and fixed values as scaled two's complement
integers. An item `A s,f` of a specified table occupies 1 + s + f bits (its BITSIZE) and holds its
value times 2**f; on `mil1750a`, `A 7,8` fills a word, and 1.5 is the word 0180 (hexadecimal).

A device of a golden test case must compute deterministically. Java's `double` arithmetic and
`Math.sqrt` are exactly specified; `StrictMath` gives the other functions the same results on
every platform.

```java
package demo;

import org.j73.bus.BusDevice;
import org.j73.bus.BusException;
import org.j73.bus.Window;

/** TANK: word 0 is the valve command (A 0,15, 0 to 1), word 1 the level (A 7,8). */
public final class Tank implements BusDevice {

    @Override
    public String name() {
        return "TANK";
    }

    @Override
    public Connection open(String options, Window w) throws BusException {
        if (w.words() < 2) {
            throw new BusException(BusException.Kind.WINDOW, "TANK needs 2 words");
        }
        double[] level = {0};
        return () -> {
            double valve = w.getSigned(0) / 32768.0;
            level[0] = Math.max(0, level[0] + 0.02 * (2.0 * valve - 0.5 * Math.sqrt(level[0])));
            w.set(1, Math.round(level[0] * 256));
            return true;
        };
    }
}
```

## Example

The window is a specified table at word 61440 (hexadecimal F000) of `mil1750a`, above the stack
(`interpretations.md`, "Absolute addresses"); the frame loop runs until `LOOP` ends the run.

```
START !COMPOOL ('J73IO');
!COMPOOL ('J73BUS');
PROGRAM ECHO;
  BEGIN
  TABLE BUSMEM W 5;
    BEGIN
    ITEM FRAME U 16 POS(0,0);         "frame number, written by the device"
    ITEM OUTA S 15 POS(0,1);          "outputs of the program"
    ITEM OUTB S 15 POS(0,2);
    ITEM INA S 15 POS(0,3);           "inputs, written by the device"
    ITEM INB S 15 POS(0,4);
    END
  OVERLAY POS(61440) : BUSMEM;
  ITEM RUNNING B 1 = TRUE;
  IF BUSOPEN('LOOP', 'FRAMES=4', LOC(BUSMEM), WORDSIZE(BUSMEM)) <> V(NORM);
    STOP 1;
  OUTA = 100;
  OUTB = -3;
  WHILE RUNNING;
    BEGIN
    BUSFRAME(: RUNNING);
    PUTI(SYSOUT, FRAME, 2);
    PUTI(SYSOUT, INA, 6);
    PUTI(SYSOUT, INB, 6);
    ENDREC(SYSOUT);
    OUTA = INA * 2;
    OUTB = INB;
    END
  BUSSHUT;
  END
TERM
```

Output:

```
 1   101    -2
 2   203    -1
 3   407     0
 4   815     1
```

Fixed fields of a window work like any other items in storage: an assignment rounds or truncates
the value once to the fraction bits of the field, as the round-or-truncate attribute of the item
says.
