param([string]$Serial='emulator-5580')
# Dedicated ephemeral AVD only. The generated folder is deliberately retained
# for inspection until the read-only instance exits, as in the browser tests.
$ErrorActionPreference='Stop'
$AdbPath='adb'
. "$PSScriptRoot/common/Device.ps1"
Assert-TestDevice
$qa=$QaPackage
if(!(Invoke-Adb @('shell','pm','path',$qa))){throw 'Install the isolated QA package first.'}
if((Invoke-Adb @('shell','wm','size')) -notcontains 'Physical size: 1080x2400'){throw 'The swipe coordinates require the default 1080x2400 display.'}
$dir="UiProfile-"+[guid]::NewGuid().ToString('N').Substring(0,8)
$root="/sdcard/Download/$dir"
$dest=Join-Path $PSScriptRoot '../../build/visual/profile'
$null=New-Item -Path $dest -ItemType Directory -Force
Invoke-Adb @('shell',"mkdir '$root' && cd '$root' && for i in `$(seq 1 300); do echo profile > sample-`$i.txt; done")
$starts=foreach($n in 1..3) {
    Invoke-Adb @('shell','am','start','-W','-S','-n',"$qa/dev.filemanager.downloadprobe.MainActivity",'--es','locate_id',"file:///storage/emulated/0/Download/$dir/sample-1.txt")
    Start-Sleep -Seconds 5
}
$starts | Tee-Object "$dest/start.txt"
if(@($starts -match 'LaunchState: COLD').Count -ne 3){throw 'Expected three cold starts'}
Invoke-Adb @('shell','dumpsys','meminfo',$qa) | Tee-Object "$dest/before.txt" | Select-String 'TOTAL PSS|TOTAL RSS'
$dir | Set-Content "$dest/fixture.txt"
Invoke-Adb @('shell','dumpsys','gfxinfo',$qa,'reset') | Out-Null
for($i=0;$i -lt 8;$i++){
    Invoke-Adb @('shell','input','swipe','460','1810','460','670','405')
    Start-Sleep -Milliseconds 350
}
Invoke-Adb @('shell','dumpsys','gfxinfo',$qa) | Tee-Object "$dest/gfx.txt" | Select-String 'Total frames|Janky frames|percentile'
Invoke-Adb @('shell','dumpsys','meminfo',$qa) | Tee-Object "$dest/mem.txt" | Select-String 'TOTAL PSS|TOTAL RSS'
Invoke-Adb @('shell','dumpsys','cpuinfo') | Select-String 'downloadprobe.qa' | Tee-Object "$dest/cpu.txt"
Start-Process -FilePath 'adb.exe' -ArgumentList @('-s',$Serial,'exec-out','screencap','-p') -WindowStyle Hidden -Wait -RedirectStandardOutput "$dest/scrolled.png"

Start-Sleep -Seconds 8
Invoke-Adb @('shell','dumpsys','meminfo',$qa) | Tee-Object "$dest/after.txt" | Select-String 'TOTAL PSS|TOTAL RSS'
