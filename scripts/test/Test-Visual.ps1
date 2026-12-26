param([int[]]$Widths=@(360,393,412), [double[]]$Fonts=@(1,1.3), [string]$Serial='emulator-5580',[switch]$NoMotion,
    [ValidatePattern('^[a-zA-Z0-9_-]+$')][string]$RunName)
$AdbPath='adb'
$ErrorActionPreference='Stop'
. "$PSScriptRoot/common/Device.ps1"
Assert-TestDevice
$originalSize=Invoke-Adb @('shell','wm','size')
$originalDensity=Invoke-Adb @('shell','wm','density')
$fontScale=Invoke-Adb @('shell','settings','get','system','font_scale')
$animator=Invoke-Adb @('shell','settings','get','global','animator_duration_scale')
if($originalSize -match 'Override' -or $originalDensity -match 'Override'){throw 'Use a clean read-only AVD without display overrides.'}
function Restore-VisualSetting($Area,$Name,$Value){
    if($Value -eq 'null'){Invoke-Adb @('shell','settings','delete',$Area,$Name)}
    else {Invoke-Adb @('shell','settings','put',$Area,$Name,$Value)}
}
function Compare-DesignSamples([string]$Folder) {
    Add-Type -AssemblyName System.Drawing
    # Figma 16:12229, 16:12403. Sample solid fills away from text and
    # system bars. Record the real inset and font-dependent row growth.
    $fills = [ordered]@{}
    foreach($name in 'light','transition','dark','selection') {
        $image=[Drawing.Bitmap]::FromFile((Join-Path $Folder "qa-$name.png"))
        try {
            if($image.Width -ne 2*$width){throw "Unexpected window width for $name"}
            if($name -eq 'selection'){
                # RenderThread can still composite the last 1% of a ripple on
                # the row. Keep an exact toolbar check and record any row drift.
                $exact=0
                $accent=@(for($y=0;$y -lt $image.Height;$y++){
                    $p=$image.GetPixel(3,$y)
                    if($p.Name -eq 'ffdeeaff'){$exact++;$y}
                    elseif($p.A -eq 255 -and [Math]::Abs($p.R-222) -le 2 -and
                        [Math]::Abs($p.G-234) -le 2 -and [Math]::Abs($p.B-255) -le 2){$y}
                })
                if($exact -lt 112){throw 'Missing exact selection color'}
                $fills.exactDp=$exact/2
                $fills.topDp=$accent[0]/2
                $fills.highlightDp=$accent.Count/2
            } else { $fills[$name]=$image.GetPixel(16,1024).Name }
        } finally { $image.Dispose() }
    }
    $fills | ConvertTo-Json | Set-Content (Join-Path $Folder 'samples.json')
    if($fills.light -ne 'ffffffff' -or $fills.dark -ne 'ff171d27' -or $fills.highlightDp -lt 120){
        throw "Check the design samples in $Folder"
    }
    if($NoMotion -and $fills.transition -ne $fills.dark){throw 'Animation remained enabled'}
}
try {
    # Removing a null setting alone may leave a live WindowManager scale
    # cached at zero. Drive each mode explicitly and restore the initial state.
    Invoke-Adb @('shell','settings','put','global','animator_duration_scale',$(if($NoMotion){'0'}else{'1'}))
    Invoke-Adb @('shell','wm','density','320')
    foreach($width in $Widths){
        Invoke-Adb @('shell','wm','size',"$($width*2)x1600")
        foreach($font in $Fonts) {
            $base=Join-Path $PSScriptRoot "../../build/visual"
            if($RunName){$base=Join-Path $base $RunName}
            $folder=Join-Path $base "$width-$font-$NoMotion"
            $null=New-Item -Path $folder -ItemType Directory -Force
            Invoke-Adb @('shell','settings','put','system','font_scale',"$font")
            Start-Sleep -Seconds 1
            try {
                Invoke-DeviceTests -Classes @('PresentationDeviceTest') -Options @('-e','visual','true') |
                    Tee-Object -FilePath "$folder/visual.txt"
            } finally {
                $files=Invoke-Adb @('shell','run-as',$QaPackage,'ls','cache')
                foreach($file in $files){
                    if($file -notmatch '^qa-[a-z]+\.png$'){continue}
                    # Binary redirection through the process avoids PowerShell text encoding.
                    $process=Start-Process -FilePath 'adb.exe' -ArgumentList @('-s',$Serial,'exec-out','run-as',$QaPackage,'cat',"cache/$file") -WindowStyle Hidden -PassThru -Wait -RedirectStandardOutput "$folder/$file"
                    if($process.ExitCode -ne 0){throw 'Screenshot transfer failed'}
                }
            }
            Compare-DesignSamples $folder
        }
    }
} finally {
    Invoke-Adb @('shell','wm','size','reset')
    Invoke-Adb @('shell','wm','density','reset')
    Restore-VisualSetting system font_scale $fontScale
    if($animator -eq 'null'){Invoke-Adb @('shell','settings','put','global','animator_duration_scale','1')}
    Restore-VisualSetting global animator_duration_scale $animator
}
