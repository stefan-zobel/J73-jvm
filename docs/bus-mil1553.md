# MIL-STD-1553B Bus Simulator of J73-jvm

The device `MIL1553` and the Java package `org.j73.bus.mil1553` simulate a MIL-STD-1553B data bus
at the level of messages. The J73 program is the bus controller: it writes a list of messages into
a window of its storage, and each `BUSFRAME` of the compool J73BUS
([`runtime-bus.md`](runtime-bus.md)) sends the messages to simulated remote terminals written in
Java. It is the third building block of the virtual bus described in
[`idea-virtual-bus.md`](idea-virtual-bus.md).

Section numbers in this note refer to MIL-STD-1553B, *Aircraft Internal Time Division
Command/Response Multiplex Data Bus* (21 September 1978).

| Part | What it is | How a program gets it |
|---|---|---|
| Device `MIL1553` | A bus with terminals that return the data words they receive, for tests and examples | `BUSOPEN('MIL1553', ...)` |
| Class `org.j73.bus.mil1553.Mil1553` | The bus: it sends the messages of the window to the attached terminals | a device builds it on its window |
| Interface `org.j73.bus.mil1553.Terminal` | A simulated remote terminal with the subsystem behind it | a device implements it |

## Design

- **The program is the bus controller.** It writes the command words of the messages into blocks
  of the window. Each frame sends the messages in the order of the blocks and writes the status
  words, the data words that terminals transmit, the status of each block and the bus time into the
  window. Which messages a frame carries, for example in minor and major frames, is the program's
  business.
- **Messages, not signals.** Sync waveforms, Manchester code, parity and the redundant buses of
  real installations are not simulated. Words are never corrupted; faults come from the options
  (section "Faults").
- **Words of 16 bits.** A word of the bus has 16 bits (4.3.3.4), and so must a word of the window:
  the bus works on the profiles whose BITSINWORD is 16 (`mil1750a`, `pm16`, `tiny16`). On other
  profiles `BUSOPEN` gives `V(WINDOW)`.
- **Terminals are Java objects.** A device attaches its terminals to a `Mil1553` and lets the plant
  model behind them advance after the messages of each frame. One device holds the whole bus, as
  J73BUS allows one device at a time.

## The window

The window is a header of 4 words followed by message blocks of 38 words. Bit positions count from
the most significant bit of a word, as the positions of specified tables do (MIL-STD-1589C
2.1.2.4); the standard numbers the 16 bits of a word as bit times 4 to 19.

| Header word | Contents | Written by |
|---|---|---|
| 0 | The number of the frame: 0 after `BUSOPEN`, k after frame k (modulo 65536). | the device |
| 1 | The number of blocks to send. | the program |
| 2 | The bus time of the last frame in microseconds (section "Bus time"), at most 65535. | the device |
| 3 | The number of blocks with an error bit (bits 1 to 6 of the block status) in the last frame. | the device |

| Block word | Contents | Written by |
|---|---|---|
| 0 | Command word 1. | the program |
| 1 | Command word 2: the transmit command of an RT to RT transfer; otherwise not used. | the program |
| 2 | Control word: bit 0 an RT to RT transfer, bit 1 skip the block; bits 2 to 15 zero. | the program |
| 3 | Block status. | the device |
| 4 | Status word 1: the status word of the terminal of command word 1, or 0. | the device |
| 5 | Status word 2: the status word of the terminal of command word 2, or 0. | the device |
| 6 to 37 | Data words 1 to 32. | the program for a receive command, the device for a transmit command |

**Command word (4.3.3.5.1).**

| Bits | Field |
|---|---|
| 0 to 4 | Terminal address, 0 to 30; 31 is the broadcast address (4.3.3.5.1.2). |
| 5 | T/R: 0 receive, 1 transmit, as seen from the terminal (4.3.3.5.1.3). |
| 6 to 10 | Subaddress, 1 to 30; 0 and 31 mean a mode command (4.3.3.5.1.4). |
| 11 to 15 | Word count, where 0 means 32 (4.3.3.5.1.5); or the mode code. |

**Status word (4.3.3.5.3).**

| Bits | Field |
|---|---|
| 0 to 4 | Terminal address. |
| 5 | Message error (4.3.3.5.3.3). |
| 6 to 10 | Instrumentation, service request (bit 7), three reserved bits; only service request is used. |
| 11 | Broadcast command received (4.3.3.5.3.7). |
| 12 | Busy (4.3.3.5.3.8). |
| 13 | Subsystem flag (4.3.3.5.3.9). |
| 14 | Dynamic bus control acceptance; always 0. |
| 15 | Terminal flag (4.3.3.5.3.11). |

**Block status.**

| Bit | Meaning |
|---|---|
| 0 | The message was sent. A skipped block has the block status 0. |
| 1 | No status word from the terminal of command word 1. |
| 2 | Message error in status word 1. |
| 3 | Service request, busy, subsystem flag or terminal flag in status word 1. |
| 4 | No status word from the terminal of command word 2. |
| 5 | Message error in status word 2. |
| 6 | Service request, busy, subsystem flag or terminal flag in status word 2. |

In J73 the window is two specified tables, one after the other in an overlay-declaration; the
example at the end of this note declares them so:

```
TABLE HDR W 4;
  BEGIN
  ITEM FRAME U 16 POS(0,0);
  ITEM COUNT U 16 POS(0,1);
  ITEM BUSTIME U 16 POS(0,2);
  ITEM ERRS U 16 POS(0,3);
  END
TABLE MSG (1:4) W 38;
  BEGIN
  ITEM RTA U 5 POS(0,0);
  ITEM TR B 1 POS(5,0);
  ITEM SA U 5 POS(6,0);
  ITEM WC U 5 POS(11,0);
  ...
  END
OVERLAY POS(61440) : HDR, MSG;
```

## Messages

| Message | Block | What happens |
|---|---|---|
| Bus controller to terminal (4.3.3.6.1) | receive command | The terminal receives data words 1 to n and answers with its status word. |
| Terminal to bus controller (4.3.3.6.2) | transmit command | The terminal answers with its status word and data words 1 to n. |
| Terminal to terminal (4.3.3.6.3) | control bit 0; receive command to A in word 0, transmit command to B in word 1 | B answers with its status word (status word 2) and the data words, which go to A and into the block; A answers with its status word (status word 1). |
| Broadcast (4.3.3.6.7.1) | receive command to address 31 | Every terminal receives the data words; none answers. |
| Broadcast terminal to terminals (4.3.3.6.7.2) | as terminal to terminal, A = 31 | Every terminal but B receives the data words of B; none of them answers. |
| Mode command (4.3.3.6.4 to 4.3.3.6.6, 4.3.3.6.7.3, 4.3.3.6.7.4) | subaddress 0 or 31 | See section "Mode codes"; a data word is data word 1. |

- **No response.** A missing terminal does not answer: the block status has bit 1 (or bit 4) set,
  and the status word in the block is 0. In a terminal to terminal transfer in which B sends no data
  words, A takes no part.
- **Illegal commands.** A terminal that does not implement a subaddress or word count rejects the
  command, as 4.4.3.4 allows: it answers with its status word only, with the message error bit
  set, and does not use the data words. The terminals of the device `MIL1553` accept every
  subaddress.
- **Busy.** A busy terminal moves no data to or from its subsystem; to a transmit command it
  answers with its status word only (4.3.3.5.3.8).
- **The status word.** A terminal sets the bits of its status word anew for each command, except
  for the mode commands transmit status word and transmit last command (4.3.3.5.4). A broadcast sets
  the broadcast command received bit; the bus controller sees it with a later transmit status word.
- **Data words.** The bus writes only the data words that a terminal transmits; the other words of
  a block keep their values.

**Errors.** A block that is not a message of 4.3.3.6 is an error of the program; it ends the program
with a run-time error, as any failure of a device does ([`runtime-bus.md`](runtime-bus.md),
"Errors"):

```
run-time error at ctl.jov:30:5: BUSFRAME: the device MIL1553 failed: the window of 42 words has room for 1 block, not 2
run-time error at ctl.jov:30:5: BUSFRAME: the device MIL1553 failed: block 3: a transmit command to address 31 is not a message format (4.3.3.6)
```

Blocks are counted from 1. The errors are: more blocks than the window holds; bits 2 to 15 of the
control word not zero; a transmit command to address 31 other than a mode command; a mode code from
0 to 15 with the T/R bit 0; a broadcast mode command that table I does not allow; and, for a
terminal to terminal transfer, a command pair other than receive and transmit, a mode code, word
counts that differ, or a transmit command to address 31 or to the address of the receiver.

## Mode codes

The bus decodes the mode commands of table I (4.3.3.5.1.7). The following are implemented; every
other mode code is an illegal command (4.4.3.4) and gives the message error bit.

| Mode code | T/R | Data word | Broadcast | Effect |
|---|---|---|---|---|
| 1, synchronize | 1 | none | allowed | `Terminal.synchronize()`. |
| 2, transmit status word | 1 | none | not allowed | The terminal answers with its status word, which the command does not reset. |
| 17, synchronize with data word | 0 | to the terminal | allowed | `Terminal.synchronize(data)`. |
| 18, transmit last command | 1 | from the terminal | not allowed | The data word is the last command word the terminal received before; the status word is not reset. |
| 19, transmit built-in-test word | 1 | from the terminal | not allowed | The data word is `Terminal.bitWord()`. |

## Bus time

The bus adds up the time of each message in microseconds, from fixed values that this
implementation chooses within the limits of the standard:

| Part | Microseconds | Basis |
|---|---|---|
| Each word on the bus: command, status or data word | 20 | 1 Mbit/s and 20 bit times per word (4.3.3.3, 4.3.3.4) |
| Before each status word | 8 | response time 4 to 12 (4.3.3.8) |
| Each status word that does not come | 14 | the minimum time-out (4.3.3.9) |
| After each message | 4 | the minimum gap (4.3.3.7) |

A receive command with two data words to a terminal that answers takes 3 × 20 + 8 + 20 + 4 = 92
microseconds; the same command to a missing terminal takes 3 × 20 + 14 + 4 = 78. A skipped block
takes no time. The standard measures these times between zero crossings of the signal; the bus
simply adds them, so the bus time is a model, not a measurement.

## Faults

The option `FAULT=rt,kind,first` or `FAULT=rt,kind,first,last` makes the terminal at address `rt`
(0 to 30) fail in the frames `first` to `last`, counted from 1 like the frame number in the header;
without `last`, until the end of the run. The option may appear several times, also for one
terminal.

| Kind | The terminal |
|---|---|
| `NORESP` | does not answer and ignores broadcasts. |
| `MERR` | answers with its status word only, with the message error bit set, and does not use the data. |
| `BUSY` | sets the busy bit. |
| `SSF` | sets the subsystem flag bit. |
| `TF` | sets the terminal flag bit. |

Options are separated by blanks; blanks around `=` and `,` are allowed, and the case of the letters
does not matter. The options of `BUSOPEN` have at most `MAXOPT` (80) characters.

## The device MIL1553

| Option | Meaning |
|---|---|
| `RT=a,b,...` | The addresses of the terminals, 0 to 30, each at most once. Without this option the bus has no terminals. |
| `FRAMES=n` | The number of frames, 0 to 2147483647; the default is 10. `RUNNING` is `TRUE` after frames 1 to n - 1 and `FALSE` after frame n; further frames change nothing and give `FALSE`, as with `LOOP`. |
| `FAULT=...` | Faults, as above. |

Each terminal keeps, for each subaddress, the data words it last received there and transmits them;
before it receives any, it transmits zeros. A window that the bus cannot use gives `V(WINDOW)` even
if the options are also wrong; any other option gives `V(OPTION)`.

## Writing a device with terminals

A device builds a `Mil1553` on its window, takes its options, attaches its terminals and calls
`frame()` in each frame. The terminals read and write the state of the plant model, which then
advances; the inputs the program reads in a frame are thus the state before the plant advanced.

| Member | Meaning |
|---|---|
| `new Mil1553(Window)` | The bus on a window; throws `BusException` of kind `WINDOW` if the words do not have 16 bits or there is no room for one block. |
| `String options(String)` | Takes the faults out of the options and returns the other options, separated by single blanks; throws `BusException` of kind `OPTION` for a malformed fault. |
| `void attach(int, Terminal)` | Attaches a terminal at an address from 0 to 30. |
| `void frame()` | One frame. Throws `IllegalStateException` for an error of the program in the window. |
| `boolean Terminal.receive(int sa, int[] words, boolean broadcast)` | Data words for a subaddress from 1 to 30; false rejects the command as illegal. |
| `boolean Terminal.transmit(int sa, int[] words)` | Fills the data words to transmit; false rejects the command. |
| `int Terminal.flags()` | Any of `SERVICE_REQUEST`, `BUSY`, `SUBSYSTEM_FLAG`, `TERMINAL_FLAG`; 0 by default. |
| `synchronize()`, `synchronize(int)`, `int bitWord()` | The mode commands; by default they do nothing and the built-in-test word is 0. |

```java
package demo;

import org.j73.bus.BusDevice;
import org.j73.bus.BusException;
import org.j73.bus.Window;
import org.j73.bus.mil1553.Mil1553;
import org.j73.bus.mil1553.Terminal;

/**
 * HEATER: the terminal at address 1 receives the heater power on subaddress 1 (0 to 65535 for
 * 0 to 1), the terminal at address 2 transmits the temperature on subaddress 1 (A 7,8).
 */
public final class Heater implements BusDevice {

    @Override
    public String name() {
        return "HEATER";
    }

    @Override
    public Connection open(String options, Window w) throws BusException {
        Mil1553 bus = new Mil1553(w);
        if (!bus.options(options).isEmpty()) {
            throw new BusException(BusException.Kind.OPTION, "HEATER takes only faults");
        }
        double[] temperature = {20.0};
        double[] power = {0.0};
        bus.attach(1, new Terminal() {
            @Override
            public boolean receive(int sa, int[] words, boolean broadcast) {
                if (sa != 1 || words.length != 1) {
                    return false;
                }
                power[0] = words[0] / 65535.0;
                return true;
            }

            @Override
            public boolean transmit(int sa, int[] words) {
                return false;
            }
        });
        bus.attach(2, new Terminal() {
            @Override
            public boolean receive(int sa, int[] words, boolean broadcast) {
                return false;
            }

            @Override
            public boolean transmit(int sa, int[] words) {
                if (sa != 1 || words.length != 1) {
                    return false;
                }
                words[0] = (int) Math.round(temperature[0] * 256);
                return true;
            }
        });
        return () -> {
            bus.frame();
            temperature[0] += 0.02 * (5.0 * power[0] - 0.1 * (temperature[0] - 20.0));
            return true;
        };
    }
}
```

## Example

The window is at word 61440 (hexadecimal F000) of `mil1750a`. Four messages go out in each frame:
two data words to the terminal at address 5, the same words back from it, a broadcast of one word,
and the mode command transmit status word to the terminal at address 6, which does not answer in
frame 2.

```
START !COMPOOL ('J73IO');
!COMPOOL ('J73BUS');
PROGRAM MISSION;
  BEGIN
  TABLE HDR W 4;
    BEGIN
    ITEM FRAME U 16 POS(0,0);         "frame number"
    ITEM COUNT U 16 POS(0,1);         "number of blocks"
    ITEM BUSTIME U 16 POS(0,2);       "microseconds of the last frame"
    ITEM ERRS U 16 POS(0,3);          "blocks with errors"
    END
  TABLE MSG (1:4) W 38;
    BEGIN
    ITEM RTA U 5 POS(0,0);            "command word 1"
    ITEM TR B 1 POS(5,0);
    ITEM SA U 5 POS(6,0);
    ITEM WC U 5 POS(11,0);
    ITEM CMD2 U 16 POS(0,1);          "command word 2"
    ITEM RTRT B 1 POS(0,2);           "control word"
    ITEM SKIP B 1 POS(1,2);
    ITEM DONE B 1 POS(0,3);           "block status"
    ITEM NORESP B 1 POS(1,3);
    ITEM MERR B 1 POS(2,3);
    ITEM FLAG B 1 POS(3,3);
    ITEM STAT1 U 16 POS(0,4);         "status words"
    ITEM STAT2 U 16 POS(0,5);
    ITEM D1 S 15 POS(0,6);            "data words"
    ITEM D2 S 15 POS(0,7);
    END
  OVERLAY POS(61440) : HDR, MSG;
  ITEM RUNNING B 1 = TRUE;
  ITEM KK S 15 = 0;
  IF BUSOPEN('MIL1553', 'RT=5,6 FRAMES=3 FAULT=6,NORESP,2,2', LOC(HDR),
             WORDSIZE(HDR) + WORDSIZE(MSG)) <> V(NORM);
    STOP 1;
  COUNT = 4;
  RTA(1) = 5; TR(1) = FALSE; SA(1) = 3; WC(1) = 2;    "two words to RT 5"
  RTA(2) = 5; TR(2) = TRUE;  SA(2) = 3; WC(2) = 2;    "and back"
  RTA(3) = 31; TR(3) = FALSE; SA(3) = 4; WC(3) = 1;   "broadcast"
  RTA(4) = 6; TR(4) = TRUE;  SA(4) = 0; WC(4) = 2;    "transmit status word"
  WHILE RUNNING;
    BEGIN
    KK = KK + 1;
    D1(1) = KK * 100;
    D2(1) = -KK;
    BUSFRAME(: RUNNING);
    PUTI(SYSOUT, FRAME, 2);
    PUTI(SYSOUT, BUSTIME, 5);
    PUTI(SYSOUT, ERRS, 2);
    PUTI(SYSOUT, D1(2), 5);
    PUTI(SYSOUT, D2(2), 4);
    PUTX(SYSOUT, 1);
    PUTB(SYSOUT, NORESP(4), 1, 1);
    PUTI(SYSOUT, STAT1(4), 7);
    ENDREC(SYSOUT);
    END
  BUSSHUT;
  END
TERM
```

Output:

```
 1  280 0  100  -1 0  12304
 2  266 1  200  -2 1      0
 3  280 0  300  -3 0  12304
```

A frame takes 92 + 92 + 44 + 52 = 280 microseconds; in frame 2 the missing status word of the last
message takes 38 instead of 52. The status word 12304 is the address 6 (6 × 2048) with the
broadcast command received bit (16) of the broadcast before.

## A closed loop

The construct case `testdata/constructs/Tank_controller` is a PI level controller on this bus. The
J73 program sends a valve opening (`A 0,15`) to the terminal at address 2 and reads the level
(`A 3,12`, meters) from the terminal at address 1 in each frame. The tank is the device `TANK`, a
device of the tests (`TestDevices.Tank`), not of the supplied runtime; its outflow follows the
square root of the level, and the level advances by one Euler step per frame after the messages.

The run shows a setpoint change, the valve at its limit with an integrator that keeps its value
(anti-windup), and a level sensor that does not answer for ten frames (`FAULT=1,NORESP,155,164`),
during which the controller holds the last level. The expected output comes from
`scripts/tank_model.py`, which computes the same run without the J73 engines: the plant with the
same floating operations as the device, the controller with exact fixed arithmetic by the rules of
MIL-STD-1589C (`testdata/ORACLES.txt`, oracle `model`).

The largest valve opening, 32767/32768, shows a rule that is easy to miss: under `mil1750a`
MAXSIGDIGITS is 12, and digits of a real literal beyond it count as zeros (8.3.1). The literal
`0.999969482421875` would therefore give a constant one step below 32767/32768 in a type with
truncation; the program writes `0.999969482422` in a type with rounding instead:

```
CONSTANT ITEM VMAX A,R 4,27 = 0.999969482422;
```
