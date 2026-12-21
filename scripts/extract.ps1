# Rebuilds the parts of the test corpus that are extracted from the transcribed documents.
# Usage:  .\scripts\extract.ps1 [--check]
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\env.ps1"
Push-Location "$PSScriptRoot\.."
try {
    & .\mvnw.cmd -q -B test-compile
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    & java -cp "target\test-classes;target\classes" org.j73.corpus.Extract @args testdata ..
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
