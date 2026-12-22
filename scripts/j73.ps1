# Starts the J73 command line tool:  .\scripts\j73.ps1 run --profile j73-32 prog.jov
# Needs JDK 25 (JAVA_HOME, or java on PATH) and the jar: lib\j73-jvm.jar in an unpacked release, where
# this script is in bin, or target\j73-jvm.jar in the repository (.\mvnw.cmd -o -q package -DskipTests).
#
# Start-up uses an AOT cache, j73.aot next to the jar. When it is missing or older than the jar, a training
# run of aot-training.jov records the classes the tool loads and the cache is built from
# them; this takes a few seconds once after each build, and roughly halves the start-up time of
# later runs. $env:J73_AOT = '0' turns the cache off. The JVM ignores a cache that does not fit
# (one made with another JDK, say) and starts without it.
$here = Split-Path -Parent $PSScriptRoot
$dir = Join-Path $here 'lib'
if (-not (Test-Path (Join-Path $dir 'j73-jvm.jar'))) { $dir = Join-Path $here 'target' }
$jar = Join-Path $dir 'j73-jvm.jar'
$aot = Join-Path $dir 'j73.aot'
$conf = Join-Path $dir 'j73.aotconf'
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' } else { 'java' }
if (-not (Test-Path $jar)) {
    [Console]::Error.WriteLine("j73: $jar is missing; build it with .\mvnw.cmd -o -q package -DskipTests")
    exit 2
}
$useCache = $env:J73_AOT -ne '0'
if ($useCache -and -not ((Test-Path $aot) -and ((Get-Item $aot).LastWriteTime -gt (Get-Item $jar).LastWriteTime))) {
    [Console]::Error.WriteLine("j73: building the AOT cache $aot (once after each build)")
    & $java -XX:AOTMode=record "-XX:AOTConfiguration=$conf" -jar $jar run `
        --profile j73-32 (Join-Path $PSScriptRoot 'aot-training.jov') *> $null
    if (Test-Path $conf) {
        & $java -XX:AOTMode=create "-XX:AOTConfiguration=$conf" "-XX:AOTCache=$aot" -jar $jar *> $null
        Remove-Item -LiteralPath $conf -Force
    }
}
if ($useCache -and (Test-Path $aot)) {
    & $java "-XX:AOTCache=$aot" -jar $jar @args
} else {
    & $java -jar $jar @args
}
exit $LASTEXITCODE
