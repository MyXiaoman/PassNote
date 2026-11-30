$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Runtime.WindowsRuntime | Out-Null

$asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and
    $_.GetParameters().Count -eq 1 -and
    $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
})[0]

function Await($WinRtTask, $ResultType) {
    $asTask = $asTaskGeneric.MakeGenericMethod($ResultType)
    $netTask = $asTask.Invoke($null, @($WinRtTask))
    $netTask.Wait(-1) | Out-Null
    $netTask.Result
}

$ucvType = [Windows.Security.Credentials.UI.UserConsentVerifier, Windows.Security.Credentials.UI, ContentType = WindowsRuntime]
$task = $ucvType::CheckAvailabilityAsync()
$result = Await $task ([Windows.Security.Credentials.UI.UserConsentVerifierAvailability])

Write-Output "=== UserConsentVerifier ==="
Write-Output ("RESULT: " + $result.ToString())
Write-Output ""

Write-Output "=== Biometric class devices ==="
Get-PnpDevice -PresentOnly -ErrorAction SilentlyContinue |
    Where-Object { $_.Class -eq 'Biometric' } |
    ForEach-Object { Write-Output ("  " + $_.Status + " | " + $_.FriendlyName) }

Write-Output ""
Write-Output "=== SoftwareDevice / ROOT devices (biometric related) ==="
Get-PnpDevice -PresentOnly -ErrorAction SilentlyContinue |
    Where-Object { $_.InstanceId -match 'WINDOWSHELLO|WinBio|Face' } |
    ForEach-Object { Write-Output ("  " + $_.Status + " | " + $_.FriendlyName + " | " + $_.InstanceId) }

Write-Output ""
Write-Output "=== Camera devices ==="
Get-PnpDevice -PresentOnly -ErrorAction SilentlyContinue |
    Where-Object { $_.Class -in @('Camera','Image') } |
    ForEach-Object { Write-Output ("  " + $_.Status + " | " + $_.FriendlyName + " | " + $_.InstanceId) }

Write-Output ""
Write-Output "=== NGC container (PIN / Hello credentials) ==="
$ngc = 'C:\Windows\ServiceProfiles\LocalService\AppData\Local\Microsoft\Ngc'
if (Test-Path $ngc) {
    $dirs = Get-ChildItem $ngc -Force -ErrorAction SilentlyContinue
    Write-Output ("  entries: " + @($dirs).Count)
    $dirs | ForEach-Object { Write-Output ("    " + $_.Name) }
} else {
    Write-Output "  NGC dir not found"
}

Write-Output ""
Write-Output "=== Winbio credential provider registry ==="
$k = 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion\Winbio\Credential Provider'
if (Test-Path $k) {
    Write-Output "  key exists"
    Get-ChildItem $k -ErrorAction SilentlyContinue | ForEach-Object { Write-Output ("    " + $_.PSChildName) }
} else {
    Write-Output "  key not found"
}
