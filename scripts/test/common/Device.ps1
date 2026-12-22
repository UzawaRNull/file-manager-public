# This machine also hosts personal devices. Never fall back to ADB's default target.
$QaPackage = 'dev.filemanager.downloadprobe.qa'
$TestNamespace = 'dev.filemanager.downloadprobe'
$TestAssets = Join-Path $PSScriptRoot '../../../app/src/androidTest/assets'
$PdfSample = Join-Path $TestAssets 'qq-dl-20261209-02.pdf'

function Invoke-Adb([string[]] $Command) {
    if ($Serial -notmatch '^emulator-\d+$') { throw 'Specify the dedicated emulator serial.' }
    $result = & $AdbPath -s $Serial @Command
    if ($LASTEXITCODE -ne 0) { throw "ADB failed: $($Command[0]) ($LASTEXITCODE) $result" }
    $result
}

function Assert-TestDevice {
    if ((Invoke-Adb @('emu','avd','name')) -notcontains 'File_Manager_API_37') {
        throw 'Expected the dedicated File_Manager_API_37 emulator.'
    }
    if ((Invoke-Adb @('shell','getprop','sys.boot_completed')) -ne '1') { throw 'Wait for Android to boot.' }
}

function Install-TestPackages([string] $BuildDir) {
    Assert-TestDevice
    foreach ($relative in 'debug/app-debug.apk','androidTest/debug/app-debug-androidTest.apk') {
        $apk = Join-Path $BuildDir "outputs/apk/$relative"
        $metadata = Get-Content (Join-Path (Split-Path $apk) 'output-metadata.json') -Raw | ConvertFrom-Json
        $expected = if ($relative.StartsWith('debug/')) { $QaPackage } else { "$QaPackage.test" }
        if ($metadata.applicationId -ne $expected) { throw "Expected isolated package $expected" }
        # A signature mismatch must never be repaired by uninstalling an existing app.
        Invoke-Adb @('install','-r',$apk)
    }
    Invoke-Adb @('shell','appops','set',$QaPackage,'MANAGE_EXTERNAL_STORAGE','allow')
    Invoke-Adb @('shell','pm','grant',$QaPackage,'android.permission.POST_NOTIFICATIONS')
}

function Assert-TestResult([string[]] $Lines) {
    $summary = $Lines -join [Environment]::NewLine
    $successes = @($Lines -match '^INSTRUMENTATION_STATUS_CODE: 0\s*$').Count
    if ($summary -match 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|INSTRUMENTATION_STATUS_CODE: -' -or
        $summary -notmatch '(?m)^INSTRUMENTATION_CODE: -1\s*$' -or
        $summary -notmatch '(?m)^OK \(([1-9]\d*) tests?\)\s*$' -or
        [int]$Matches[1] -ne $successes) {
        throw 'Incomplete, skipped or failed Android instrumentation. Inspect the test log.'
    }
    "Passed $successes device test(s)."
}

function Invoke-DeviceTests([string[]] $Classes, [string[]] $Options = @()) {
    Assert-TestDevice
    $arguments = @('shell','am','instrument','-w','-r')
    if ($Classes) {
        $names = ($Classes | ForEach-Object { "$TestNamespace.$_" }) -join ','
        $arguments += @('-e','class',$names)
    }
    $arguments += $Options + @("$QaPackage.test/androidx.test.runner.AndroidJUnitRunner")
    $lines = @(Invoke-Adb $arguments)
    $lines
    Assert-TestResult $lines
}
