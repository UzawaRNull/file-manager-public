#requires -Version 7.2
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-\d+$')][string] $Serial,
    [ValidateSet(360,393,412)][int[]] $Widths = @(360,393,412),
    [ValidateSet('1','1.3')][string[]] $Fonts = @('1','1.3'),
    [string] $AdbPath = 'adb'
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/common/Device.ps1"
Assert-TestDevice
foreach ($key in 'size','density') {
    if ((Invoke-Adb @('shell','wm',$key)) -match 'Override') { throw 'Start with the default AVD display.' }
}
$fontScale = Invoke-Adb @('shell','settings','get','system','font_scale')
$animator = Invoke-Adb @('shell','settings','get','global','animator_duration_scale')
$run = (Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + [guid]::NewGuid().ToString('N').Substring(0,8)
$reports = Join-Path $PSScriptRoot "../../logs/build/checks/tabs-$run"
$navigation = @(
    'NavDeviceTest#pickerDrawerAndSystemBackKeepSeparateHistoriesEvenAtTheSameRoot',
    'NavDeviceTest#appendAlwaysRevealsTheLastTabAndKeepsHomePinned',
    'NavDeviceTest#tabsFollowThePointerAndYieldBeforeUpInBothDirections',
    'NavDeviceTest#reverseCancelAndDragAcrossMoreThanOneTab'
)
$menus = @(
    'WorkspaceUiDeviceTest#directorySelectAllCopiesTwiceAndKeepsClipboardAfterClosingMenus',
    'WorkspaceUiDeviceTest#sixCopiesWaitForTheWorkspaceMenuInDarkTheme',
    'WorkspaceUiDeviceTest#newCopyReplacesOldSelectionAndFirstPasteRequiresConsent',
    'NavDeviceTest#recentPageAndTwoRowMenusAreIndependent',
    'PresentationDeviceTest#tourAndAccessRemainUsable'
)
function Save-TabEvidence([string] $File, [string] $Directory) {
    # Preserve binary PixelCopy data when running on PowerShell versions before 7.4.
    $process = Start-Process -FilePath $AdbPath -WindowStyle Hidden -Wait -PassThru -ArgumentList @(
        '-s',$Serial,'exec-out','run-as',$QaPackage,'cat',"cache/$File"
    ) -RedirectStandardOutput (Join-Path $Directory $File)
    if ($process.ExitCode -or !(Get-Item (Join-Path $Directory $File)).Length) { throw "Missing $File" }
}
function Restore-TabSetting($Area, $Name, $Value) {
    if ($Value -eq 'null') { Invoke-Adb @('shell','settings','delete',$Area,$Name) }
    else { Invoke-Adb @('shell','settings','put',$Area,$Name,$Value) }
}
try {
    Invoke-Adb @('shell','settings','put','global','animator_duration_scale','1')
    Invoke-Adb @('shell','wm','density','320')
    foreach ($width in $Widths) {
        Invoke-Adb @('shell','wm','size',"$($width*2)x1600")
        foreach ($font in $Fonts) {
            $folder = (New-Item -ItemType Directory -Path "$reports/$width-$font").FullName
            Write-Host "Testing $folder"
            Invoke-Adb @('shell','settings','put','system','font_scale',$font)
            Start-Sleep -Seconds 1
            $classes = $navigation
            $includeMenus = $width -eq 360 -and $font -eq '1'
            if ($includeMenus) { $classes = $classes + $menus }
            Invoke-DeviceTests $classes @('-e','tabsVisual','true','-e','workspaceVisual','true','-e','visual','true') |
                Tee-Object -FilePath "$folder/tests.txt" | Select-Object -Last 1
            Save-TabEvidence 'qa-tabs-motion.csv' $folder
            foreach ($mode in 1,2) {
                foreach ($stage in 'start','follow','yield','held','settling','end') {
                    Save-TabEvidence "qa-tabs-move-$mode-$stage.png" $folder
                }
                Save-TabEvidence "qa-tabs-picker-$mode.png" $folder
                Save-TabEvidence "qa-tabs-drawer-$mode.png" $folder
            }
            foreach ($name in 'duplicate','retained','append-0','append-1','append-4','append-5') {
                Save-TabEvidence "qa-tabs-$name.png" $folder
            }
            if ($includeMenus) {
                foreach ($name in 'wspaste','wspaste-disabled','wssix-pending','wssix-menu','wssix-result','menupaste') {
                    Save-TabEvidence "qa-$name.png" $folder
                }
            }
        }
    }
} finally {
    Invoke-Adb @('shell','wm','size','reset')
    Invoke-Adb @('shell','wm','density','reset')
    Restore-TabSetting system font_scale $fontScale
    if ($animator -eq 'null') { Invoke-Adb @('shell','settings','put','global','animator_duration_scale','1') }
    Restore-TabSetting global animator_duration_scale $animator
}
