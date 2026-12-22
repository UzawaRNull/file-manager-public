function Get-VisibleUi {
    Invoke-Adb @('shell', 'uiautomator', 'dump', $dumpPath) | Out-Null
    [xml] ((Invoke-Adb @('exec-out', 'cat', $dumpPath)) -join '')
}


function Get-NodeCenter($Node) {
    $bounds = $Node.GetAttribute('bounds')
    if ($bounds -notmatch '\[(\d+),(\d+)\]\[(\d+),(\d+)\]') { throw "Bad bounds: $bounds" }
    $x = [int](([int]$Matches[1] + [int]$Matches[3]) / 2)
    $y = [int](([int]$Matches[2] + [int]$Matches[4]) / 2)
    "$x"
    "$y"
}

function Tap-Node($Node) {
    $x, $y = Get-NodeCenter $Node
    Invoke-Adb @('shell', 'input', 'tap', $x, $y) | Out-Null
}

function Hold-Node($Node) {
    $x, $y = Get-NodeCenter $Node
    Invoke-Adb @('shell', 'input', 'swipe', $x, $y, $x, $y, '850') | Out-Null
}

function Wait-VisibleNode([string] $XPath, [string] $Description) {
    $deadline = [DateTimeOffset]::UtcNow.AddSeconds(18)
    do {
        $node = (Get-VisibleUi).SelectSingleNode($XPath)
        if ($node) { return $node }
        Start-Sleep -Milliseconds 300
    } while ([DateTimeOffset]::UtcNow -lt $deadline)
    throw "The emulator did not show $Description."
}
