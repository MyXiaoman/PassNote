# Windows Hello verification (PowerShell)
#
# Why PowerShell instead of JNA calling COM directly:
#   1. Windows Hello API is WinRT, not Win32.
#   2. Compiling C# needs .NET 4.5+ reference assemblies; this machine only has v3.0/v3.5.
#   3. PowerShell 5.1 supports WinRT projection natively.
#
# IMPORTANT: keep this file pure ASCII, UTF-8 with BOM. PowerShell 5.1 reads
# UTF-8-without-BOM as ANSI and breaks on non-ASCII bytes.
#
# Implementation notes (learned the hard way):
#   - The async result is a bare System.__ComObject. PowerShell reflection
#     cannot see its Status property, so polling .Status does NOT work
#     (it always reads empty). Must use the AsTask projection.
#   - Use $task.Wait(milliseconds), NOT Wait(-1). The -1 form has thrown
#     MethodInvocationException in this environment.
#
# Exit codes:
#   0 = verified
#   1 = cancelled / failed
#   2 = Hello not available
#   3 = other error

$ErrorActionPreference = 'Stop'

try {
    Add-Type -AssemblyName System.Runtime.WindowsRuntime | Out-Null

    # Locate the generic AsTask extension used to project WinRT async to .NET Task
    $asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
        $_.Name -eq 'AsTask' -and
        $_.GetParameters().Count -eq 1 -and
        $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
    })[0]

    function Await-WinRt($WinRtOp, $ResultType, $timeoutMs) {
        $asTask = $asTaskGeneric.MakeGenericMethod($ResultType)
        $netTask = $asTask.Invoke($null, @($WinRtOp))
        if (-not $netTask.Wait($timeoutMs)) {
            throw "WinRT operation timed out after $timeoutMs ms"
        }
        return $netTask.Result
    }

    $ucv = [Windows.Security.Credentials.UI.UserConsentVerifier, Windows.Security.Credentials.UI, ContentType = WindowsRuntime]

    # 1. Availability
    $avail = Await-WinRt ($ucv::CheckAvailabilityAsync()) ([Windows.Security.Credentials.UI.UserConsentVerifierAvailability]) 10000
    Write-Output ("AVAIL:" + $avail.ToString())

    if ($avail.ToString() -ne 'Available') {
        exit 2
    }

    if ($args.Count -gt 0 -and $args[0] -eq '--check-only') {
        exit 0
    }

    # 2. System verification dialog (blocks up to 120s waiting for the user)
    $result = Await-WinRt ($ucv::RequestVerificationAsync("Verify identity to unlock the vault")) ([Windows.Security.Credentials.UI.UserConsentVerificationResult]) 120000
    Write-Output ("RESULT:" + $result.ToString())

    if ($result.ToString() -eq 'Verified') {
        exit 0
    } else {
        exit 1
    }
}
catch {
    $msg = $_.Exception.Message
    if ($null -eq $msg -or $msg -eq '') { $msg = 'unknown' }
    # Report inner exception too -- the useful message is often nested
    $inner = $_.Exception.InnerException
    if ($inner) { $msg = $msg + " | inner: " + $inner.Message }
    Write-Output ("ERROR:" + $_.Exception.GetType().Name + ":" + $msg)
    exit 3
}
