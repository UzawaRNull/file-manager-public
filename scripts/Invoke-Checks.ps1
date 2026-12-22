#requires -Version 7.2
[CmdletBinding()]
param(
    [ValidateSet('Quick','Standard','Device','Full','Release')][string] $Level = 'Standard',
    [string] $Serial,
    [string] $AdbPath = 'adb',
    [string] $PythonPath,
    [string] $BuildDir,
    [switch] $Offline
)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
$run = (Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + [guid]::NewGuid().ToString('N').Substring(0,8)
$reports = Join-Path $root "logs/build/checks/$run"
$null = New-Item -ItemType Directory -Path $reports
$device = $Level -in 'Device','Full'
$standard = $Level -in 'Standard','Full','Release'
if (!$BuildDir) {
    # Avoid the Windows Java worker's non-ASCII argument-file issue. Keep output variants apart.
    $variant = if ($device) { 'isolated' } else { 'standard' }
    $BuildDir = Join-Path ([IO.Path]::GetTempPath()) "fm-checks/$variant/app"
}
$BuildDir = [IO.Path]::GetFullPath($BuildDir)
$results = [ordered]@{}
$clock = [Diagnostics.Stopwatch]::StartNew()
. "$PSScriptRoot/test/common/Device.ps1"

function Invoke-Check([string] $Name, [scriptblock] $Action) {
    Write-Host "Running $Name"
    $log = Join-Path $reports "$Name.txt"
    try {
        & $Action 2>&1 | Tee-Object -FilePath $log | Out-Host
        $results[$Name] = 'PASS'
    } catch {
        $results[$Name] = 'FAIL'
        $_.ToString() | Add-Content -LiteralPath $log
        throw
    }
}

function Invoke-ProjectGradle([string[]] $Tasks) {
    $options = @('--console=plain',"-PandroidBuildDir=$BuildDir")
    if ($Offline) { $options += '--offline' }
    if ($device) { $options += '-PisolatedQa' }
    & "$root/gradlew.bat" -p $root @options @Tasks
    if ($LASTEXITCODE) { throw "Gradle exit code $LASTEXITCODE" }
}

function Test-ReleasePackage {
    $folder = Join-Path $BuildDir 'outputs/apk/release'
    $meta = Get-Content "$folder/output-metadata.json" -Raw | ConvertFrom-Json
    $apk = Join-Path $folder $meta.elements[0].outputFile
    $tools = Join-Path $env:ANDROID_HOME 'build-tools/36.1.0'
    $manifest = & "$tools/aapt.exe" dump badging $apk
    if ($LASTEXITCODE -or !($manifest -match "^package: name='dev.filemanager.downloadprobe' ") -or
        !($manifest -match "^sdkVersion:'31'") -or !($manifest -match "^targetSdkVersion:'36'") -or
        ($manifest -match 'android.permission.INTERNET')) { throw 'Unexpected release identity, SDK or permissions.' }
    $manifest | Select-String "^package:|^sdkVersion:|^targetSdkVersion:"
    if ($apk -like '*-unsigned.apk') {
        $results.Signature = 'BLOCKED'
        'Unsigned artifact. Personal signing and upgrade verification outstanding.'
    } else {
        $results.Signature = 'FAIL'
        & "$tools/apksigner.bat" verify --verbose --print-certs $apk
        if ($LASTEXITCODE) { throw 'APK signature validation failed.' }
        $results.Signature = 'PASS'
    }
}

$revision = git -C $root rev-parse --verify --quiet HEAD
if ($LASTEXITCODE) { $revision = 'Initial change' }
$dirty = [bool](git -C $root status --porcelain)
foreach ($name in 'Repository','Build','Unit','Install','Instrumentation','Browser','Multiple','Sharing','Offline','Release','Signature','Physical','Upgrade') {
    $results[$name] = 'NOT RUN'
}
try {
    Invoke-Check Repository { & "$PSScriptRoot/checks/Test-RepoHygiene.ps1" }
    if ($device) { Invoke-Check DeviceIdentity { Assert-TestDevice } }
    $tasks = @()
    if ($standard -or $device) {
        $tasks += @(':app:assembleDebug',':app:assembleDebugAndroidTest',':test-apps:share-receiver:assembleDebug')
    }
    if ($standard) { $tasks += @(':app:lintDebug',':test-apps:share-receiver:lintDebug') }
    if ($Level -eq 'Release') { $tasks += ':app:assembleRelease' }
    if ($tasks) { Invoke-Check Build { Invoke-ProjectGradle $tasks } }
    if ($Level -ne 'Device') {
        Invoke-Check Unit {
            Invoke-ProjectGradle @(':app:testDebugUnitTest')
            $count = 0
            foreach ($xml in Get-ChildItem "$BuildDir/test-results/testDebugUnitTest" -Filter 'TEST-*.xml') {
                $suite = ([xml](Get-Content $xml -Raw)).testsuite
                if ([int]$suite.skipped -or [int]$suite.failures -or [int]$suite.errors) { throw "Incomplete $($suite.name)" }
                $count += [int]$suite.tests
            }
            if (!$count) { throw 'No JVM tests discovered.' }
            "Passed $count JVM tests."
        }
    }
    if ($device) {
        Invoke-Check Install { Install-TestPackages $BuildDir }
        Invoke-Check Instrumentation {
            # Run the entire APK so adding a class never requires editing a class list here.
            Invoke-DeviceTests
        }
    }
    if ($Level -eq 'Full') {
        if (!$PythonPath) {
            $PythonPath = if (Get-Command py -ErrorAction SilentlyContinue) { py -3 -c 'import sys;print(sys.executable)' }
                          else { (Get-Command python).Source }
        }
        $params = @{ Serial=$Serial; AdbPath=$AdbPath }
        Invoke-Check Browser { & "$PSScriptRoot/test/browser/Test-BrowserDelivery.ps1" @params -PythonPath $PythonPath }
        Invoke-Check Multiple { & "$PSScriptRoot/test/browser/Test-BrowserDelivery.ps1" @params -PythonPath $PythonPath -Multiple }
        Invoke-Check Sharing { & "$PSScriptRoot/test/sharing/Test-DirectShare.ps1" @params }
        Invoke-Check Offline { & "$PSScriptRoot/test/offline/Test-Offline.ps1" @params }
    }
    if ($Level -eq 'Release') {
        Invoke-Check Release { Test-ReleasePackage }
        if ($results.Signature -ne 'PASS') { throw 'Release blocked by missing signature.' }
    }
} finally {
    $summary = [ordered]@{
        revision=$revision; dirty=$dirty; level=$Level; seconds=[math]::Round($clock.Elapsed.TotalSeconds,1)
        counts=@{
            passed=@($results.Values -eq 'PASS').Count
            failed=@($results.Values -eq 'FAIL').Count
            blocked=@($results.Values -eq 'BLOCKED').Count
            notRun=@($results.Values -eq 'NOT RUN').Count
        }
        checks=$results; acceptance='INCOMPLETE'; run=$run
    }
    $summary | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath "$reports/summary.json"
    $results | Format-Table -AutoSize | Out-Host
    Write-Host "Reports: $reports | Product acceptance incomplete"
}
