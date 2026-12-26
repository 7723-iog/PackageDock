param(
    [switch]$Commit
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$ciDoc = Join-Path $root 'docs/CI.md'
$workflowDir = Join-Path $root '.github/workflows'
$workflowFile = Join-Path $workflowDir 'android.yml'

if (-not (Test-Path -LiteralPath $ciDoc)) {
    throw "docs/CI.md was not found."
}

$doc = Get-Content -LiteralPath $ciDoc -Raw
$match = [regex]::Match($doc, '(?s)```yaml\s*(.*?)\r?\n```')
if (-not $match.Success) {
    throw "Could not find a YAML code block in docs/CI.md."
}
$workflow = $match.Groups[1].Value.TrimEnd()

New-Item -ItemType Directory -Force -Path $workflowDir | Out-Null
[System.IO.File]::WriteAllText($workflowFile, $workflow + [Environment]::NewLine, [System.Text.UTF8Encoding]::new($false))
Write-Output "Wrote $workflowFile"

if ($Commit) {
    Push-Location $root
    try {
        git add .github/workflows/android.yml
        git commit -m "ci: enable GitHub Actions"
        git push origin master
    } finally {
        Pop-Location
    }
}