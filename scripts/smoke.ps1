<#
.SYNOPSIS
    Manual smoke test for the sigma.jar fat-JAR.

.DESCRIPTION
    Builds (if needed) and exercises the assembled CLI fat-JAR.
    Requires: sbt on PATH and a JDK 17+ that scripts/Jdk.ps1 can find
    (SIGMA_JAVA_HOME, a qualifying JAVA_HOME, or one under ~/.jdks).
    Written for Windows PowerShell 5.1.

.PARAMETER SkipBuild
    Skip `sbt cli/assembly` and use an existing sigma.jar.

.EXAMPLE
    .\scripts\smoke.ps1
    .\scripts\smoke.ps1 -SkipBuild
#>
[CmdletBinding()]
param(
    [switch]$SkipBuild
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

. (Join-Path $PSScriptRoot 'Jdk.ps1')

$RootDir  = Split-Path -Parent $PSScriptRoot
# Version-independent since SIGMA F_0038: build.sbt sets cli's assemblyOutputPath.
$JarPath  = Join-Path $RootDir "cli\target\sigma.jar"
# The same resolver sbt.ps1 uses, so the JAR runs on the JDK that built it. This
# used to trust JAVA_HOME blindly, and `java` on PATH is not a safe fallback on
# Windows: Oracle's java8path stub sits first on PATH on many machines (SIGMA D_0030).
$Jdk      = Find-SigmaJdk
$JavaExe  = Join-Path $Jdk.Home "bin\java.exe"

# Every check reads an empty stdin, so a command that turns interactive gets EOF
# instead of waiting forever for a console that is not there.
$NoInput = New-TemporaryFile

function Run-Jar {
    # Not `$Args`: that name is PowerShell's automatic variable, and a parameter
    # called that arrives empty. Every check used to run the JAR with *no*
    # arguments, which starts the interactive REPL — so the first check hung, the
    # day this script first parsed (SIGMA F_0023, 2026-10-03).
    param([string[]]$JarArgs)
    $proc = Start-Process -FilePath $JavaExe `
        -ArgumentList (@("-jar", "`"$JarPath`"") + $JarArgs) `
        -RedirectStandardInput $NoInput.FullName `
        -NoNewWindow -PassThru -Wait
    return $proc.ExitCode
}

# ── Build step ────────────────────────────────────────────────────────────────
if (-not $SkipBuild) {
    Write-Host "Building sigma.jar (sbt cli/assembly)..." -ForegroundColor Cyan
    Push-Location $RootDir
    try {
        & (Join-Path $PSScriptRoot 'sbt.ps1') --no-server "cli/assembly"
        if ($LASTEXITCODE -ne 0) { throw "sbt cli/assembly failed (exit $LASTEXITCODE)" }
    } finally {
        Pop-Location
    }
}

if (-not (Test-Path $JarPath)) {
    Write-Error "sigma.jar not found at $JarPath. Run without -SkipBuild or run: sbt cli/assembly"
    exit 1
}

Write-Host "JAR: $JarPath ($('{0:N0}' -f (Get-Item $JarPath).Length) bytes)" -ForegroundColor Green
Write-Host "JVM: $JavaExe (JDK $($Jdk.Major) via $($Jdk.Source))" -ForegroundColor Green
Write-Host ""

# ── Smoke tests ───────────────────────────────────────────────────────────────
$pass  = 0
$fail  = 0

function Check {
    param([string]$Label, [string[]]$JarArgs, [int]$ExpectExit = 0)
    Write-Host "  [$Label] " -NoNewline
    $rc = Run-Jar -JarArgs $JarArgs
    if ($rc -eq $ExpectExit) {
        Write-Host "PASS (exit $rc)" -ForegroundColor Green
        $script:pass++
    } else {
        Write-Host "FAIL (exit $rc, expected $ExpectExit)" -ForegroundColor Red
        $script:fail++
    }
}

Check "help"                @("help")
Check "generate --help"     @("generate", "--help")
Check "smoke-check --help"  @("smoke-check", "--help")
Check "unknown command"     @("no-such-command") -ExpectExit 1

Write-Host ""
# No ternary: `?:` is PowerShell 7 syntax and made this whole file unparseable on
# Windows PowerShell 5.1, so not one statement ever ran there (SIGMA F_0031).
$resultColour = 'Green'
if ($fail -gt 0) { $resultColour = 'Red' }
Write-Host "Results: $pass passed, $fail failed" -ForegroundColor $resultColour
Remove-Item -LiteralPath $NoInput.FullName -ErrorAction SilentlyContinue
if ($fail -gt 0) { exit 1 }
