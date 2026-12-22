#!/usr/bin/env python3
"""Reference model of the construct case Tank_controller: writes its expected standard output.

Usage:  tank_model.py > testdata/constructs/Tank_controller/stdout.txt

The case is a closed loop on the simulated MIL-STD-1553B bus (docs/bus-mil1553.md): the J73
program is the bus controller and a PI controller with fixed types; the test device TANK
(TestDevices.Tank in src/test/java/org/j73/bus/TestDevices.java) holds a tank whose outflow
follows the square root of the level. This model computes the same run independently of the J73
engines:

- The plant in IEEE 754 double arithmetic with the same operations in the same order as the
  device, so that both give the same bits (Python floats are binary64 and math.sqrt is correctly
  rounded, as Math.sqrt in Java).
- The bus as the device sees it: in each frame the valve command goes to the terminal at address 2
  and the level comes from the terminal at address 1, which does not answer in the frames of the
  fault; the plant advances after the frame, so the program reads the level before the step.
- The controller with exact rational arithmetic and the rules of MIL-STD-1589C for fixed values:
  a real literal keeps at most MAXSIGDIGITS significant digits, later digits count as zeros, and
  is then rounded or truncated to the fixed type of its context (8.3.1); formulas are exact
  (5.1.3); a fixed conversion truncates or rounds with respect to the
  implemented precision of its type (7.0, 2.1.1.3), and without a round-or-truncate attribute it
  truncates toward minus infinity (docs/interpretations.md, "Truncation without attribute"); every
  value must lie between MINFIXED and MAXFIXED of its type (5.1.3, constraints).
- The output of PUTF and PUTI of J73IO (docs/runtime-io.md): decimal digits rounded half away
  from zero, right-justified in the field.
"""
import math
import sys
from decimal import ROUND_HALF_UP, Decimal, localcontext
from fractions import Fraction

# The plant; the same constants as TestDevices.Tank.
AREA = 1.0        # square meters
QMAX = 0.05       # cubic meters per second with the valve fully open
K = 0.02          # outflow coefficient: K * sqrt(level) cubic meters per second
HMAX = 4.0        # meters; the tank overflows above
DT = 1.0          # seconds per frame
H0 = 0.5          # meters at the start

# The run; the same values as src.jov of the case.
FRAMES = 300
STEP_FRAME = 120                  # the setpoint changes from 1 to 2 meters after this frame's input
FAULT_FIRST, FAULT_LAST = 155, 164  # the level sensor does not answer in these frames

# mil1750a: IMPLFIXEDPRECISION=15,31 and MAXSIGDIGITS=12 (testdata/profiles/mil1750a.properties)
IMPL = (15, 31)
MAXSIGDIGITS = 12


def implemented(scale, fraction):
    """The implemented precision of a fixed type: the smallest one that holds scale + fraction."""
    return next(p for p in IMPL if p >= scale + fraction)


def check(value, scale, fraction):
    """The value, which must lie in the range of the type (MINFIXED to MAXFIXED)."""
    f = implemented(scale, fraction) - scale
    low = -Fraction(2) ** scale
    high = Fraction(2) ** scale - Fraction(1, 2 ** f)
    if not low <= value <= high:
        raise ValueError(f"{value} is outside A {scale},{fraction}")
    return value


def convert(value, scale, fraction, rounded=False):
    """The fixed conversion (* A scale,fraction *): truncation toward minus infinity, or with
    rounded=True (attribute R) to the nearest value, halves away from zero."""
    f = implemented(scale, fraction) - scale
    scaled = value * 2 ** f
    if rounded:
        whole = math.floor(abs(scaled) + Fraction(1, 2))
        whole = whole if scaled >= 0 else -whole
    else:
        whole = math.floor(scaled)
    return check(Fraction(whole, 2 ** f), scale, fraction)


def literal(text, scale, fraction, rounded=False):
    """A real literal without exponent in the context of a fixed type (8.3.1)."""
    digits = []
    significant = 0
    for c in text:
        if c.isdigit():
            if c != "0" or significant:
                significant += 1
            digits.append(c if significant <= MAXSIGDIGITS else "0")
        else:
            digits.append(c)
    return convert(Fraction("".join(digits)), scale, fraction, rounded)


# The types of src.jov.
METERS = (3, 12)    # level, setpoint, error
GAIN = (4, 11)      # KP, KI
CTRL = (4, 27)      # integrator and controller output
VALVE = (0, 15)     # the data word of the valve command

KP = literal("2.0", *GAIN)
KI = literal("0.0625", *GAIN)
VMAX = literal("0.999969482422", *CTRL, rounded=True)    # A,R 4,27


def putf(value, width, digits):
    """PUTF of a value that is exact in binary: rounded half away from zero, right-justified."""
    with localcontext() as ctx:
        ctx.prec = 80
        d = (Decimal(value.numerator) / Decimal(value.denominator)).quantize(
            Decimal(1).scaleb(-digits), rounding=ROUND_HALF_UP)
    text = f"{abs(d):.{digits}f}"
    if d < 0 and any(c not in "0." for c in text):
        text = "-" + text
    return text.rjust(width) if len(text) <= width else "*" * width


def puti(value, width):
    text = str(value)
    return text.rjust(width) if len(text) <= width else "*" * width


def main():
    out = []
    h = H0
    valve = Fraction(0)       # VALVE(1), sent in the next frame
    level = Fraction(0)
    setpoint = literal("1.0", *METERS)
    integral = Fraction(0)
    failures = 0
    failed = False
    for frame in range(1, FRAMES + 1):
        # The bus: block 1 to the valve, block 2 from the sensor; then the plant advances.
        u = int(valve * 32768) / 32768.0
        noresp = FAULT_FIRST <= frame <= FAULT_LAST
        word = None if noresp else math.floor(h * 4096 + 0.5)
        h = h + DT * (QMAX * u - K * math.sqrt(h)) / AREA
        if h < 0.0:
            h = 0.0
        if h > HMAX:
            h = HMAX
        # The controller.
        if frame == STEP_FRAME:
            setpoint = literal("2.0", *METERS)
        if noresp:
            failures += 1
        else:
            level = check(Fraction(word, 4096), *METERS)
        error = check(setpoint - level, *METERS)
        # Anti-windup: the integrator keeps its value while the sensor fails and while the
        # command it would give is outside the range of the valve.
        trial = integral
        if not noresp:
            trial = check(integral + convert(KI * error, *CTRL), *CTRL)
        command = check(trial + convert(KP * error, *CTRL), *CTRL)
        if command > VMAX:
            command = VMAX
        elif command < 0:
            command = Fraction(0)
        else:
            integral = trial
        valve = convert(command, *VALVE)
        if frame == 1 or frame % 10 == 0 or noresp != failed:
            out.append(puti(frame, 4) + putf(setpoint, 7, 3) + putf(level, 8, 4)
                       + putf(valve, 8, 4) + putf(integral, 8, 4) + puti(int(noresp), 2))
        failed = noresp
    out.append("sensor failures:" + puti(failures, 3))
    sys.stdout.buffer.write(("\n".join(out) + "\n").encode("ascii"))


if __name__ == "__main__":
    main()
