# Inspect new changes relative to HEAD. Historical evidence remains tied to its original commit.
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot/../..").Path

function Test-RepositoryEntry([string] $Path, [string[]] $Lines) {
    if ($Path -match '(^|/)(\.env(\..+)?|local\.properties|key\.properties|build/|\.gradle/)|\.(apk|aab|p12|keystore|jks|pem|key|pfx|class|dex)$') {
        throw "Private configuration or generated artifact: $Path"
    }
    foreach ($line in $Lines) {
        # Never include the matched value in a report.
        if ($line -match '-----BEGIN (?:[A-Z]+ )?PRIVATE KEY-----|(?:github_pat_|gh[pousr]_)[a-zA-Z0-9_]{20,}|(?i)(?:storePassword|keyPassword|api[_-]?key|password)\s*[:=]\s*["'']?[a-z0-9+/_-]{4,}') {
            throw "Potential secret in $Path"
        }
        if ($line -match '(?:[A-Z]:[\\/]+Users[\\/]+|/Users/|/home/)[\p{L}\p{N}._ -]+[\\/]') {
            throw "Personal absolute path in $Path"
        }
    }
}

function Get-GitLines([string[]] $Arguments) {
    $lines = & git -C $root -c core.quotepath=false @Arguments
    if ($LASTEXITCODE) { throw 'Git inspection failed.' }
    $lines
}

# Before the first commit there is no HEAD. Compare working files with the
# index in that case. The separate cached diff below covers every staged file.
$base = @()
git -C $root rev-parse --verify --quiet HEAD | Out-Null
if ($LASTEXITCODE -eq 0) { $base = @('HEAD') }
$changes = @(Get-GitLines (@('diff','--no-renames','--diff-filter=AM','--name-only') + $base + @('--')))
# Scan the index separately in case a staged secret was removed only in the working copy.
$staged = @(Get-GitLines @('diff','--cached','--no-renames','--diff-filter=AM','--name-only','--'))
foreach ($path in $staged) {
    $patch = @(Get-GitLines @('diff','--cached','--no-renames','--no-ext-diff','--unified=0','--',$path))
    Test-RepositoryEntry $path @($patch -match '^\+(?!\+\+ )')
}
$untracked = @(Get-GitLines @('ls-files','--others','--exclude-standard'))
foreach ($path in ($changes + $untracked)) {
    Test-RepositoryEntry $path @()
    $file = Join-Path $root $path
    if ($path -in $changes) {
        $diff = @(Get-GitLines (@('diff','--no-renames','--no-ext-diff','--unified=0') + $base + @('--',$path)))
        Test-RepositoryEntry $path @($diff -match '^\+(?!\+\+ )')
    } elseif ($path -notmatch '\.(pdf|7z|rar|png|jpg|zip|jar)$') {
        Test-RepositoryEntry $path @(Get-Content -LiteralPath $file)
    }
    if ($path -like '*.md') {
        $body = Get-Content -LiteralPath $file -Raw
        foreach ($link in [regex]::Matches($body,'\]\(([^)#\s]+)(?:#[^)]*)?\)')) {
            $target = $link.Groups[1].Value
            if ($target -match '^[a-z]+:') { continue }
            $resolved = Join-Path (Split-Path $file) ([uri]::UnescapeDataString($target))
            if (!(Test-Path -LiteralPath $resolved)) { throw "Broken link in $path to $target" }
        }
    }
}
foreach ($relative in 'scripts/test/browser/page/index.html','app/src/androidTest/assets/controlled.7z',
    'app/src/androidTest/assets/controlled.rar','app/src/androidTest/assets/qq-dl-20261209-02.pdf',
    'scripts/test/common/Ui.ps1','scripts/test/common/Device.ps1','scripts/test/browser/Test-BrowserDelivery.ps1',
    'scripts/test/sharing/Test-DirectShare.ps1','scripts/test/offline/Test-Offline.ps1') {
    if (!(Test-Path -LiteralPath (Join-Path $root $relative) -PathType Leaf)) { throw "Missing $relative" }
}
foreach ($file in Get-ChildItem "$root/scripts" -Recurse -File -Filter '*.ps1') {
    $errors = $null
    [void][System.Management.Automation.Language.Parser]::ParseFile($file.FullName,[ref]$null,[ref]$errors)
    if ($errors) { throw "PowerShell syntax error in $($file.Name) at $($errors[0].Extent.StartLineNumber)" }
}
'Repository changes, test resources and script syntax checked.'
