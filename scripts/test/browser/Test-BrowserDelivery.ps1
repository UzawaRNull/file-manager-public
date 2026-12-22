# T-04/T-05. Seed immediately before the picker so staging cannot depend on an earlier test.
[CmdletBinding()]
param([Parameter(Mandatory)][string] $Serial, [string] $AdbPath='adb',
      [string] $PythonPath='python', [switch] $Multiple)

$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/../common/Device.ps1"
. "$PSScriptRoot/../common/Ui.ps1"
Assert-TestDevice
$runId = [Guid]::NewGuid().ToString('N').Substring(0, 8)
$dumpPath = "/data/local/tmp/browser-$runId.xml"
$filename = "a-$runId.pdf"
$QueueFiles = @($filename,"b-$runId.pdf")
$rootTitle = if ($Multiple) { '文件暂存区' } else { '最近文件' }
$port = 19897
$baseUrl = "http://127.0.0.1:$port"
$existingReverse = Invoke-Adb @('reverse', '--list')
if ($existingReverse -match "tcp:$port\b") { throw 'The browser test port already has an ADB reverse mapping.' }
$existingListener = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
if ($existingListener | Where-Object Port -eq $port) { throw 'The local browser test port is occupied.' }

$expectedHash = (Get-FileHash -LiteralPath $PdfSample -Algorithm SHA256).Hash.ToLowerInvariant()
$server = $null
$reverseAdded = $false
try {
    $serverOptions = @{
        FilePath = $PythonPath
        WindowStyle = 'Hidden'
        PassThru = $true
        ArgumentList = @('-m','http.server',"$port",'--bind','127.0.0.1')
        WorkingDirectory = Join-Path $PSScriptRoot 'page'
    }
    $server = Start-Process @serverOptions
    $response = $null
    for ($attempt = 0; $attempt -lt 10; $attempt++) {
        try {
            $response = Invoke-WebRequest -Uri $baseUrl -TimeoutSec 2
            break
        } catch {
            if ($server.HasExited) { throw 'The loopback test server exited.' }
            Start-Sleep -Milliseconds 250
        }
    }
    if (-not $response -or $response.StatusCode -ne 200) { throw 'The loopback test page did not respond.' }

    Invoke-Adb @('reverse', "tcp:$port", "tcp:$port") | Out-Null
    $reverseAdded = $true
    Invoke-DeviceTests @('V1DeliveryFixtureTest') @('-e','sampleId',$runId)
    $query = if ($Multiple) { '?multiple=1' } else { '' }
    Invoke-Adb @('shell', "am start -W -a android.intent.action.VIEW -d $baseUrl/index.html$query -p com.android.chrome")
    Start-Sleep -Milliseconds 700
    # Skip optional setup screens in the dedicated unsigned-in browser profile.
    for ($step = 0; $step -lt 5; $step++) {
        $ui = Get-VisibleUi
        $skip = $ui.SelectSingleNode("//node[@package='com.android.chrome' and (contains(@resource-id,'signin_fre_dismiss_button') or contains(@resource-id,'opt_in_negative_button') or @text='Use without an account' or @text='Stay signed out' or @text='No thanks' or @text='Keep Google')]")
        if (-not $skip) { break }
        Tap-Node $skip
        Start-Sleep -Milliseconds 900
    }
    $choose = Wait-VisibleNode "//node[contains(@text,'Choose File') or contains(@text,'Choose file') or contains(@content-desc,'Choose File') or @resource-id='pdf']" 'the Chrome file input'
    Tap-Node $choose
    Start-Sleep -Milliseconds 500
    $ui = Get-VisibleUi
    $filesOption = $ui.SelectSingleNode("//node[@text='Files' and not(contains(@package,'documentsui'))]")
    if ($filesOption) { Tap-Node $filesOption }
    # Android may reopen the file picker in the exact root used on the previous selection.
    $rootBreadcrumb = "//node[contains(@resource-id,':id/breadcrumb_text') and @text='$rootTitle']"
    if (-not (Get-VisibleUi).SelectSingleNode($rootBreadcrumb)) {
        $drawer = Wait-VisibleNode "//node[@content-desc='Show roots' or @content-desc='显示根目录']" 'the Android file picker drawer'
        Tap-Node $drawer
        $root = Wait-VisibleNode "//node[contains(@resource-id,':id/roots_list')]//node[@text='$rootTitle']" 'the requested file manager root'
        Tap-Node $root
        Wait-VisibleNode $rootBreadcrumb "the $rootTitle breadcrumb" | Out-Null
    }
    # Both roots can reopen in grid mode with only the first few entries visible.
    $gridToggle=(Get-VisibleUi).SelectSingleNode("//node[@content-desc='List view' or @content-desc='列表视图']")
    if ($gridToggle) { Tap-Node $gridToggle; Start-Sleep -Milliseconds 600 }
    if ($Multiple) {
        $first = $QueueFiles[0]
        $row = Wait-VisibleNode "//node[@text='$first' and contains(@package,'documentsui')]" 'the first queued PDF'
        Hold-Node $row
        foreach ($selectedFile in ($QueueFiles | Select-Object -Skip 1)) {
            Tap-Node (Wait-VisibleNode "//node[@text='$selectedFile' and contains(@package,'documentsui')]" $selectedFile)
        }
        $confirm = Wait-VisibleNode "//node[contains(@package,'documentsui') and (@text='Select' or @text='Open' or @text='选择' or contains(@resource-id,':id/action_menu_select'))]" 'the multi-file confirmation button'
        Tap-Node $confirm
        $result = Wait-VisibleNode "//node[contains(@text,'PASS | $($QueueFiles.Count) files') and contains(@text,'$expectedHash')]" 'Chrome reading each queued PDF'
        $readback = $result.GetAttribute('text')
        foreach ($selectedFile in $QueueFiles) {
            if (-not $readback.Contains($selectedFile)) { throw "The page did not read $selectedFile." }
        }
        Write-Output $readback
        Write-Output 'PASS: T-05, Chrome received all selected staged PDFs and verified each SHA-256.'
    } else {
        # DocumentsUI may apply its own alphabetical sort, independent of the provider order.
        for ($page = 0; $page -lt 60; $page++) {
            $current = Get-VisibleUi
            if ($current.SelectSingleNode("//node[@text='$filename' and contains(@package,'documentsui')]")) { break }
            $list = $current.SelectSingleNode("//node[@scrollable='true' and contains(@package,'documentsui')]")
            if (!$list) { break }
            $bounds = [regex]::Matches($list.bounds,'\d+') | ForEach-Object { [int]$_.Value }
            $x = [int](($bounds[0]+$bounds[2])/2)
            $start = $bounds[3] - 90
            $end = $bounds[1] + 140
            Invoke-Adb @('shell','input','swipe',"$x","$start","$x","$end",'550') | Out-Null
        }
        $sample = Wait-VisibleNode "//node[@text='$filename' and contains(@package,'documentsui')]" 'the completed PDF'

        Write-Output "PASS: system picker opened 最近文件 and showed $filename (dedicated QA source)."
        $y=[int](Get-NodeCenter $sample)[1]
        if ($y -lt 390) {
            Invoke-Adb @('shell','input','swipe','540','550','540','1080','600') | Out-Null
            $sample=Wait-VisibleNode "//node[@text='$filename' and contains(@package,'documentsui')]" 'the fully visible PDF'
        }
        Tap-Node $sample
        $result = Wait-VisibleNode "//node[contains(@text,'PASS | $filename') and contains(@text,'$expectedHash')]" 'Chrome reading the expected PDF bytes'
        Write-Output $result.GetAttribute('text')
        $version = (Invoke-Adb @('shell','dumpsys package com.android.chrome')) -match 'versionName='
        Write-Output ("Chrome " + $version[0].Trim().Replace('versionName=', ''))
        Write-Output 'PASS: T-04, DL-03 and SEND-03 through Chrome and the system file picker with the synthetic fixture.'
    }
} finally {
    try {
        if ($reverseAdded) { Invoke-Adb @('reverse', '--remove', "tcp:$port") | Out-Null }
    } finally {
        if ($server -and -not $server.HasExited) { Stop-Process -InputObject $server }
    }
}
