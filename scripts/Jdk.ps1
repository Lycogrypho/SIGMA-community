<#
.SYNOPSIS
    Locates a JDK that satisfies SIGMA's floor. Dot-source it; it defines
    Find-SigmaJdk and Get-JdkMajor and does nothing on its own.

.DESCRIPTION
    SIGMA's JDK floor is 17: Eclipse Milo 1.0 requires it and the Scala 3
    compiler bridge is class-file version 61. Nothing in the build enforces
    that, so until SIGMA D_0030 the choice lived in prose -- a path written into
    the agent instructions and the developer guide, which went stale the first time the
    repository was copied to another machine.

    This is the single definition of "which JDK". Anything that needs a JVM
    should dot-source this rather than repeat the search.

    Resolution order, first match wins:

      1. SIGMA_JAVA_HOME -- the explicit override. If it is set and does NOT
         satisfy the floor this throws rather than falling through: an override
         that is silently ignored is worse than no override.
      2. JAVA_HOME, when it satisfies the floor. A correctly configured machine
         and CI (actions/setup-java sets JAVA_HOME) both land here.
      3. The *lowest* qualifying JDK under $HOME/.jdks.

    JAVA_HOME before the scan, so a machine whose JAVA_HOME is already right
    gets exactly what a bare `sbt` would give it -- the wrapper only changes
    the outcome where a bare `sbt` would fail. Lowest, not highest, because "newest installed" is how this repository met
    an EXCEPTION_ACCESS_VIOLATION in the C2 compiler of OpenJDK 26.0.2 during
    `publishLocal` (2026-08-21; recorded as SIGMA D_0030). The lowest qualifying JDK is the
    nearest thing available to CI's Temurin 17, the only configuration the
    project continuously verifies. Pin another one with SIGMA_JAVA_HOME.

    Written for Windows PowerShell 5.1: no ternary, no null-coalescing.
#>

Set-StrictMode -Version Latest

<#
.SYNOPSIS
    The major version of the JDK at $JavaHome, or 0 when it is not a JDK.
#>
function Get-JdkMajor {
    param([Parameter(Mandatory = $true)][AllowEmptyString()][string]$JavaHome)

    if ([string]::IsNullOrWhiteSpace($JavaHome)) { return 0 }
    if (-not (Test-Path -LiteralPath $JavaHome)) { return 0 }

    # `release` is cheap and reliable: every JDK since 8 ships one and reading
    # it costs no process. `(?:1\.)?` handles 8's legacy `1.8.0_501` form --
    # without it a JDK 8 would read as major 1.
    $releaseFile = Join-Path $JavaHome 'release'
    if (Test-Path -LiteralPath $releaseFile) {
        $hit = Select-String -LiteralPath $releaseFile -Pattern '^JAVA_VERSION="?(?:1\.)?([0-9]+)' |
               Select-Object -First 1
        if ($hit) { return [int]$hit.Matches[0].Groups[1].Value }
    }

    # Fallback for a layout with no `release` file. `java -version` writes to
    # stderr, which Windows PowerShell 5.1 turns into ErrorRecords -- fatal
    # under a caller's $ErrorActionPreference = 'Stop'. Hence save/restore.
    $javaExe = Join-Path $JavaHome 'bin\java.exe'
    if (-not (Test-Path -LiteralPath $javaExe)) { $javaExe = Join-Path $JavaHome 'bin\java' }
    if (-not (Test-Path -LiteralPath $javaExe)) { return 0 }

    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try     { $reported = (& $javaExe -version 2>&1 | Out-String) }
    catch   { $reported = '' }
    finally { $ErrorActionPreference = $previous }

    if ($reported -match 'version "(?:1\.)?([0-9]+)') { return [int]$Matches[1] }
    return 0
}

<#
.SYNOPSIS
    The JDK SIGMA should build with: an object with Home, Major and Source.
.PARAMETER Minimum
    The floor. Defaults to 17; see the file header.
.PARAMETER JdksRoot
    Where step 3 looks. Defaults to $HOME/.jdks, IntelliJ's download location;
    a parameter so the precedence can be tested without this machine's JDKs.
#>
function Find-SigmaJdk {
    [CmdletBinding()]
    param(
        [int]$Minimum = 17,
        [string]$JdksRoot = (Join-Path $HOME '.jdks')
    )

    $rejected = New-Object System.Collections.Generic.List[string]

    # 1 -- the explicit override; an error when it does not qualify.
    if (-not [string]::IsNullOrWhiteSpace($env:SIGMA_JAVA_HOME)) {
        $major = Get-JdkMajor $env:SIGMA_JAVA_HOME
        if ($major -ge $Minimum) {
            return [pscustomobject]@{ Home = $env:SIGMA_JAVA_HOME; Major = $major; Source = 'SIGMA_JAVA_HOME' }
        }
        throw "SIGMA_JAVA_HOME is '$($env:SIGMA_JAVA_HOME)', which is not a JDK $Minimum or newer (major $major). Unset it or point it at a qualifying JDK."
    }

    # 2 -- JAVA_HOME, when it happens to qualify.
    if (-not [string]::IsNullOrWhiteSpace($env:JAVA_HOME)) {
        $major = Get-JdkMajor $env:JAVA_HOME
        if ($major -ge $Minimum) {
            return [pscustomobject]@{ Home = $env:JAVA_HOME; Major = $major; Source = 'JAVA_HOME' }
        }
        $rejected.Add("JAVA_HOME = $($env:JAVA_HOME) (JDK $major)")
    }

    # 3 -- the lowest qualifying JDK under $JdksRoot.
    if (Test-Path -LiteralPath $JdksRoot) {
        $found = @()
        foreach ($dir in (Get-ChildItem -LiteralPath $JdksRoot -Directory -ErrorAction SilentlyContinue)) {
            $major = Get-JdkMajor $dir.FullName
            if ($major -ge $Minimum) {
                $found += [pscustomobject]@{ Home = $dir.FullName; Major = $major; Source = $JdksRoot }
            } elseif ($major -gt 0) {
                $rejected.Add("$($dir.FullName) (JDK $major)")
            }
        }
        if ($found.Count -gt 0) {
            # Major, then path: the same choice on every run.
            return ($found | Sort-Object Major, Home | Select-Object -First 1)
        }
    }

    $detail = ''
    if ($rejected.Count -gt 0) { $detail = "`nBelow the floor:`n  " + ($rejected -join "`n  ") }
    throw "No JDK $Minimum or newer found. Looked at SIGMA_JAVA_HOME, JAVA_HOME and $JdksRoot.$detail"
}
