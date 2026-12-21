#!/bin/sh
# Rebuilds the parts of the test corpus that are extracted from the transcribed documents.
# Usage:  scripts/extract.sh [--check]
set -e
cd "$(dirname "$0")/.."
. scripts/env.sh
./mvnw -q -B test-compile
SEP=:
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) SEP=';' ;; esac
exec java -cp "target/test-classes${SEP}target/classes" org.j73.corpus.Extract "$@" testdata ..
