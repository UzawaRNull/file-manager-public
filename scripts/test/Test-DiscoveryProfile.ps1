param([string]$Serial='emulator-5580', [int[]]$Sizes=@(100,1000,10000))
# Each pair uses a fresh UUID and two instrumented app processes. Never target real files.
$ErrorActionPreference = 'Stop'
$AdbPath = 'adb'
. "$PSScriptRoot/common/Device.ps1"
Assert-TestDevice
$folder = Join-Path $PSScriptRoot "../../logs/build/checks/discovery-$(Get-Date -Format yyyyMMdd-HHmmss)"
$null = New-Item -ItemType Directory -Path $folder
foreach ($n in $Sizes) {
    if ($n -notin 100,1000,10000,20000) { throw 'Unsupported fixture size' }
    $fixture = [guid]::NewGuid().ToString()
    foreach ($phase in 'build','restart') {
        # Revoking broad access invalidates only derived rows. Leave all user data intact.
        if ($phase -eq 'build') {
            $mode = Invoke-Adb @('shell','appops','get',$QaPackage,'MANAGE_EXTERNAL_STORAGE')
            if (($mode -join ' ') -notmatch 'MANAGE_EXTERNAL_STORAGE: allow') { throw 'Run Full first.' }
            try {
                Invoke-Adb @('shell','appops','set',$QaPackage,'MANAGE_EXTERNAL_STORAGE','deny')
                Invoke-Adb @('shell','am','start','-W','-S','-n',"$QaPackage/$TestNamespace.MainActivity")
                $process = Invoke-Adb @('shell','pidof',$QaPackage)
                $deadline = (Get-Date).AddSeconds(30)
                do {
                    $lines = Invoke-Adb @('logcat', "--pid=$process", '-d','-s','FmIndex:I')
                    if ((Get-Date) -gt $deadline) { throw 'Missing scoped empty snapshot.' }
                    Start-Sleep -Milliseconds 250
                } until ($lines -match 'rows=0$')
                $lines | Set-Content "$folder/$n-denied.txt"
            } finally {
                Invoke-Adb @('shell','am','force-stop',$QaPackage)
                Invoke-Adb @('shell','appops','set',$QaPackage,'MANAGE_EXTERNAL_STORAGE','allow')
            }
        }
        $result = Invoke-DeviceTests -Classes @('DiscoveryProfileDeviceTest') -Options @(
            '-e','size',"$n",'-e','phase',$phase,'-e','fixture',$fixture
        ) | Tee-Object "$folder/$n-$phase.txt"
        $result | Select-String 'measurement|Passed|FAIL|Exception'
        if ($phase -eq 'build' -and ($result -join ' ') -match ' pid=(\d+) ') {
            Invoke-Adb @('logcat',"--pid=$($Matches[1])",'-d','-s','FmIndex:I','FmProfile:I') |
                Set-Content "$folder/$n-index.txt"
        }
    }
}
"Reports $folder"
