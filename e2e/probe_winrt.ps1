$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Runtime.WindowsRuntime | Out-Null

$ucv = [Windows.Security.Credentials.UI.UserConsentVerifier, Windows.Security.Credentials.UI, ContentType = WindowsRuntime]

Write-Output "=== CheckAvailabilityAsync 返回对象 ==="
$op = $ucv::CheckAvailabilityAsync()
Write-Output ("类型: " + $op.GetType().FullName)
Write-Output "成员:"
$op | Get-Member | Select-Object -First 20 | ForEach-Object { Write-Output ("  " + $_.MemberType + " " + $_.Name) }

Write-Output ""
Write-Output "=== Status 属性直接读 ==="
try { Write-Output ("Status = " + $op.Status) } catch { Write-Output ("读 Status 失败: " + $_.Exception.Message) }

Write-Output ""
Write-Output "=== 试 AsTask 方式 ==="
$asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and
    $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
})[0]
try {
    $asTask = $asTaskGeneric.MakeGenericMethod([Windows.Security.Credentials.UI.UserConsentVerifierAvailability])
    $netTask = $asTask.Invoke($null, @($op))
    $netTask.Wait(5000) | Out-Null
    Write-Output ("AsTask 结果: " + $netTask.Result)
} catch {
    Write-Output ("AsTask 失败: " + $_.Exception.GetType().Name + ": " + $_.Exception.Message)
    if ($_.Exception.InnerException) {
        Write-Output ("  内部: " + $_.Exception.InnerException.Message)
    }
}
