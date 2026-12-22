# T-03 / SEND-01 / SEND-02: validate grants by reading complete bytes in a separate UID.
# This is emulator evidence, not QQ/WeChat physical-device acceptance (T-06).
[CmdletBinding()]
param(
    [string] $AdbPath='adb',
    [Parameter(Mandatory)][ValidatePattern('^emulator-\d+$')][string] $Serial,
    [string] $ReceiverApkPath
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/../common/Device.ps1"
. "$PSScriptRoot/../common/Ui.ps1"
Assert-TestDevice
$sender = $QaPackage
$receiver = 'dev.filemanager.sharereceiver'
$runId = [Guid]::NewGuid().ToString('N').Substring(0, 12)
$fixtureRoot = "/sdcard/Download/FileManagerQA-share-$runId"
$sourceIdentity = "file:///storage/emulated/0/Download/FileManagerQA-share-$runId/first.pdf"
$dumpPath = "/data/local/tmp/FileManagerQA-share-$runId.xml"


if (-not $ReceiverApkPath) {
    $ReceiverApkPath = Join-Path $PSScriptRoot '../../../test-apps/share-receiver/build/outputs/apk/debug/share-receiver-debug.apk'
}
if (-not (Test-Path -LiteralPath $ReceiverApkPath -PathType Leaf)) {
    throw 'Build the standalone receiver first: gradlew.bat :test-apps:share-receiver:assembleDebug.'
}
$pdfPath = $PdfSample
if (-not (Test-Path -LiteralPath $pdfPath -PathType Leaf)) { throw 'Missing dedicated QA PDF fixture.' }
if ((Invoke-Adb @('shell','pm','list','packages',$sender)) -notcontains "package:$sender") { throw 'The file manager APK is not installed.' }
if ((Invoke-Adb @('shell','pm','list','packages',$receiver)) -contains "package:$receiver") {
    throw 'The QA receiver is already installed; refusing to replace or later remove a pre-existing installation.'
}

function Close-StaleShareSheet {
    $foreground = (Invoke-Adb @('shell','dumpsys','activity','activities')) -match 'topResumedActivity='
    if ($foreground -match 'com\.android\.intentresolver') {
        Invoke-Adb @('shell','input','keyevent','KEYCODE_BACK') | Out-Null
    }
}

function Find-SenderFile([string] $Filename) {
    # Compose merges the filename and metadata into a row's accessibility text.
    Wait-VisibleNode "//node[@package='$sender' and contains(@text,'$Filename')]" "the $Filename source row"
}

function Tap-SenderLabel([string] $Label) {
    Tap-Node (Wait-VisibleNode "//node[@package='$sender' and @text='$Label']" $Label)
}

function Read-ThroughChooser([string] $CaseName, [string[]] $Selected, [string[]] $Expected) {
    Write-Output "CASE: $CaseName"
    Hold-Node (Find-SenderFile $Selected[0])
    foreach ($filename in ($Selected | Select-Object -Skip 1)) { Tap-Node (Find-SenderFile $filename) }
    $selectionLabel = "已选 $($Selected.Count) 项"
    Wait-VisibleNode "//node[@package='$sender' and @text='$selectionLabel']" $selectionLabel | Out-Null
    # Both actions must be immediately available for one file and for multiple files.
    Wait-VisibleNode "//node[@package='$sender' and @text='暂存']" 'Add to Send Queue alongside Share' | Out-Null
    Tap-SenderLabel '分享'
    $selector = "//node[@text='File Delivery QA' and (contains(@package,'intentresolver') or @package='android')]"
    $target = (Get-VisibleUi).SelectSingleNode($selector)
    if (-not $target) {
        $handle = Wait-VisibleNode "//node[@resource-id='android:id/chooser_header']" 'the Android Sharesheet handle'
        $x, $y = Get-NodeCenter $handle
        $expandedY = [Math]::Max(100, ([int]$y - 1050))
        Invoke-Adb @('shell','input','swipe',$x,$y,$x,"$expandedY",'500') | Out-Null
        $target = Wait-VisibleNode $selector 'File Delivery QA in the expanded Android Sharesheet'
    }
    Tap-Node $target
    foreach ($proof in $Expected) {
        Wait-VisibleNode "//node[@package='$receiver' and @text='$proof']" $proof | Out-Null
        Write-Output $proof
    }
    $total = "PASS: received $($Expected.Count)"
    Wait-VisibleNode "//node[@package='$receiver' and @text='$total']" $total | Out-Null
    Write-Output $total
    Invoke-Adb @('shell','input','keyevent','KEYCODE_BACK') | Out-Null
    Close-StaleShareSheet
    if ((Get-VisibleUi).SelectSingleNode("//node[@package='$sender' and @content-desc='取消选择']")) { throw 'Share must exit selection' }
    Find-SenderFile $Selected[0] | Out-Null
    Write-Output "PASS: $CaseName, complete content hashes match and both selection actions are present."
}

$installed = $false
try {
    Close-StaleShareSheet
    Write-Output "DEVICE: $Serial"
    Write-Output ('MODEL: ' + ((Invoke-Adb @('shell','getprop','ro.product.model')) -join ''))
    Write-Output ('ANDROID: ' + ((Invoke-Adb @('shell','getprop','ro.build.version.release')) -join ''))
    Write-Output ('API: ' + ((Invoke-Adb @('shell','getprop','ro.build.version.sdk')) -join ''))
    Write-Output ('SENDER: ' + (((Invoke-Adb @('shell','dumpsys','package',$sender)) | Select-String 'versionName=') -join ''))
    Invoke-Adb @('install',$ReceiverApkPath)
    $installed = $true
    Write-Output ('RECEIVER: ' + (((Invoke-Adb @('shell','dumpsys','package',$receiver)) | Select-String 'versionName=') -join ''))
    # The test relies on the separately granted source access; it never changes notification/storage permissions.
    $pdfBytes = [IO.File]::ReadAllBytes($pdfPath)
    $encodedPdf = [Convert]::ToBase64String($pdfBytes)
    $pdfHash = (Get-FileHash -LiteralPath $pdfPath -Algorithm SHA256).Hash.ToLowerInvariant()
    $encodedPng = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+X2xQAAAAASUVORK5CYII='
    $imageBytes = [Convert]::FromBase64String($encodedPng)
    $imageHash = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($imageBytes)).ToLowerInvariant()
    if ($fixtureRoot -notmatch '^/sdcard/Download/FileManagerQA-share-[a-f0-9]{12}$') { throw 'Unexpected fixture directory.' }
    $seed = "set -eu; test ! -e '$fixtureRoot'; mkdir -p '$fixtureRoot'; printf '%s' '$encodedPdf' | base64 -d > '$fixtureRoot/first.pdf'; cp '$fixtureRoot/first.pdf' '$fixtureRoot/second.pdf'; printf '%s' '$encodedPng' | base64 -d > '$fixtureRoot/sample.png'"
    Invoke-Adb @('shell',$seed) | Out-Null
    Write-Output "FIXTURES: $fixtureRoot (dedicated samples retained for evidence)"
    Invoke-Adb @('shell','am','start','-W','-n',"$sender/dev.filemanager.downloadprobe.MainActivity",'--es','locate_id',$sourceIdentity) | Out-Null
    Find-SenderFile 'first.pdf' | Out-Null
    $first = "READ | first.pdf | $($pdfBytes.Length) | $pdfHash"
    $second = "READ | second.pdf | $($pdfBytes.Length) | $pdfHash"
    $image = "READ | sample.png | $($imageBytes.Length) | $imageHash"
    Read-ThroughChooser 'single PDF' @('first.pdf') @($first)
    Read-ThroughChooser 'two PDFs' @('first.pdf','second.pdf') @($first,$second)
    Read-ThroughChooser 'PDF and PNG' @('first.pdf','sample.png') @($first,$image)
    Write-Output 'PASS: T-03 / SEND-01 / SEND-02 emulator evidence: a separate UID without storage permissions read the intended complete bytes in all three Sharesheet cases.'
    Write-Output 'NOT VERIFIED: QQ/WeChat direct sharing or in-chat selection on physical devices (T-06).'
} finally {
    try { Close-StaleShareSheet } catch { Write-Warning "Could not dismiss the Sharesheet: $_" }
    if ($installed) { Invoke-Adb @('uninstall',$receiver) }
}
