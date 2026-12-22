# T-09. The radio settings belong to the dedicated emulator only.
[CmdletBinding()]
param([Parameter(Mandatory)][string] $Serial, [string] $AdbPath = 'adb')
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/../common/Device.ps1"
Assert-TestDevice

function Get-RadioState([string] $Key) {
    (Invoke-Adb @('shell','settings','get','global',$Key) | Out-String).Trim()
}
function Wait-RadioState([hashtable] $Expected) {
    foreach ($key in $Expected.Keys) {
        for ($i=0; $i -lt 20 -and (Get-RadioState $key) -ne $Expected[$key]; $i++) {
            Start-Sleep -Milliseconds 250
        }
        if ((Get-RadioState $key) -ne $Expected[$key]) { throw "Unexpected $key state" }
    }
}
$original = @{}
foreach ($key in 'wifi_on','mobile_data','airplane_mode_on') {
    $original[$key] = Get-RadioState $key
    if ($original[$key] -notin '0','1') { throw "Unstable $key state" }
}
$original | ConvertTo-Json -Compress
try {
    Invoke-Adb @('shell','cmd','connectivity','airplane-mode','enable')
    Invoke-Adb @('shell','svc','wifi','disable')
    Invoke-Adb @('shell','svc','data','disable')
    Wait-RadioState @{wifi_on='0';mobile_data='0';airplane_mode_on='1'}
    Invoke-DeviceTests @('V1UiDeviceTest','BackgroundTaskDeviceTest')
} finally {
    $actions = @('disable','enable')
    Invoke-Adb @('shell','cmd','connectivity','airplane-mode',$actions[[int]$original.airplane_mode_on])
    Invoke-Adb @('shell','svc','wifi',$actions[[int]$original.wifi_on])
    Invoke-Adb @('shell','svc','data',$actions[[int]$original.mobile_data])
    Wait-RadioState $original
    'Verified original radio settings.'
}
