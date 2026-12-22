J73-jvm @VERSION@

An implementation of JOVIAL (J73), as defined by MIL-STD-1589C, on the JVM: a compiler to JVM
bytecode and an interpreter. It needs JDK 25 (JAVA_HOME, or java on the PATH).

  bin/j73 run --profile j73-32 examples/cli/hello.jov          (Linux, macOS, Git Bash)
  bin\j73 run --profile j73-32 examples\cli\hello.jov          (Windows)

or without the scripts

  java -jar lib/j73-jvm.jar run --profile j73-32 examples/cli/hello.jov

The profile names the target machine: j73-32 (32-bit words, IEEE 754) or mil1750a (16-bit words,
MIL-STD-1750A formats). The first start with a script builds a cache in lib, which makes the later
starts faster.

  bin/                the start scripts
  lib/j73-jvm.jar     the tool, and the run-time library of compiled programs
  j73-jvm-guide.pdf   the User's Guide and Reference
  examples/           the programs of the guide, by chapter
  profiles/           the supplied profiles, as patterns for profiles of your own; the tool has
                      its own copies
  LICENSE             the Apache License 2.0, for J73-jvm; the guide and its examples are dedicated
                      to the public domain under CC0 1.0
