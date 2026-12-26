<#
.SYNOPSIS
    Runs sbt on a JDK that satisfies SIGMA's floor, whatever JAVA_HOME is.

.DESCRIPTION
    The supported way to run sbt on Windows. Resolves a JDK through
    scripts/Jdk.ps1 (see there for the order and the reasoning), exports it for
    sbt and every JVM sbt forks, and passes all arguments through.

    Why a wrapper rather than .sbtopts: the coursier-installed sbt.bat forwards
    .sbtopts lines to the JVM, which rejects `-java-home` with "Unrecognized
    option". The flag works only on the command line, so no committed file can
    make a bare `sbt` correct. Measured, not assumed (SIGMA D_0030).

    The chosen JDK is announced on every run, so a surprising choice is visible
    rather than inferred from a failure ten minutes later.

.PARAMETER SbtArgs
    Passed to sbt verbatim. With none, sbt starts its interactive shell.

.EXAMPLE
    .\scripts\sbt.ps1 test
.EXAMPLE
    .\scripts\sbt.ps1 -batch "testOnly *CssCoverageSpec"
.EXAMPLE
    $env:SIGMA_JAVA_HOME = 'C:\Users\me\.jdks\temurin-21'; .\scripts\sbt.ps1 test
#>
[CmdletBinding()]
param(
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$SbtArgs
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

. (Join-Path $PSScriptRoot 'Jdk.ps1')

if (-not (Get-Command sbt -ErrorAction SilentlyContinue)) {
    Write-Error 'sbt is not on PATH. Install it (https://www.scala-sbt.org) and re-run.'
    exit 127
}

$jdk = Find-SigmaJdk
Write-Host "[sigma] JDK $($jdk.Major) via $($jdk.Source): $($jdk.Home)" -ForegroundColor DarkGray

$env:JAVA_HOME = $jdk.Home
$env:PATH      = (Join-Path $jdk.Home 'bin') + [System.IO.Path]::PathSeparator + $env:PATH

if ($null -eq $SbtArgs) { $SbtArgs = @() }

# No 2>&1: in Windows PowerShell 5.1 redirecting a native command's stderr wraps
# each line in an ErrorRecord and sets $? to false even on exit 0, so a green
# build would look red. sbt's stderr reaches the console regardless.
& sbt @SbtArgs
exit $LASTEXITCODE
