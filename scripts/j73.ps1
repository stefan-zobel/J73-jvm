# Starts the J73 command line tool:  .\scripts\j73.ps1 run --profile testdata\profiles\j73-32.properties prog.jov
# Needs target\j73-jvm.jar (.\mvnw.cmd -o -q package -DskipTests) and JDK 25 (. .\scripts\env.ps1, or java on PATH).
#
# Start-up uses an AOT cache, target\j73.aot. When it is missing or older than the jar, a training
# run of scripts\aot-training.jov records the classes the tool loads and the cache is built from
# them; this takes a few seconds once after each build, and roughly halves the start-up time of
# later runs. $env:J73_AOT = '0' turns the cache off. The JVM ignores a cache that does not fit
# (one made with another JDK, say) and starts without it.
$here = Split-Path -Parent $PSScriptRoot
$jar = Join-Path $here 'target\j73-jvm.jar'
$aot = Join-Path $here 'target\j73.aot'
$conf = Join-Path $here 'target\j73.aotconf'
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' } else { 'java' }
if (-not (Test-Path $jar)) {
    [Console]::Error.WriteLine("j73: $jar is missing; build it with .\mvnw.cmd -o -q package -DskipTests")
    exit 2
}
$useCache = $env:J73_AOT -ne '0'
if ($useCache -and -not ((Test-Path $aot) -and ((Get-Item $aot).LastWriteTime -gt (Get-Item $jar).LastWriteTime))) {
    [Console]::Error.WriteLine("j73: building the AOT cache $aot (once after each build)")
    & $java -XX:AOTMode=record "-XX:AOTConfiguration=$conf" -jar $jar run `
        --profile (Join-Path $here 'testdata\profiles\j73-32.properties') (Join-Path $here 'scripts\aot-training.jov') *> $null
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
