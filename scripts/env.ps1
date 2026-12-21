# Dot-source this file to build with JDK 25:  . .\scripts\env.ps1
# The JDK is the one in J73_JDK, or else the one in JAVA_HOME.
if (-not $env:J73_JDK) { $env:J73_JDK = $env:JAVA_HOME }
$j73Release = if ($env:J73_JDK) { Join-Path $env:J73_JDK 'release' } else { '' }
$j73Major = 0
if ($j73Release -and (Test-Path $j73Release)) {
    $m = Select-String -Path $j73Release -Pattern '^JAVA_VERSION="(\d+)'
    if ($m) { $j73Major = [int]$m.Matches[0].Groups[1].Value }
}
if ($j73Major -lt 25) {
    Remove-Variable j73Release, j73Major
    throw "env.ps1: '$env:J73_JDK' is not a JDK 25 or later; set J73_JDK to one"
}
Remove-Variable j73Release, j73Major
$env:JAVA_HOME = $env:J73_JDK
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
