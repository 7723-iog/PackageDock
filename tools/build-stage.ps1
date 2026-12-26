param(
    [switch]$SkipTests,
    [string[]]$Tasks = @()
)

$ErrorActionPreference = 'Stop'
$projectRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$drive = $null
foreach ($letter in @('Z','Y','X','W','V','U','T','S','R','Q','P')) {
    if (-not (Test-Path -LiteralPath "${letter}:\")) {
        $drive = $letter
        break
    }
}
if (-not $drive) { throw 'No free drive letter is available for the ASCII build path mapping.' }

& subst.exe "${drive}:" "$projectRoot" | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'subst failed.' }

try {
    $env:JAVA_HOME = 'E:\melo-toolchain\jdk17\jdk-17.0.20.1+1'
    $env:ANDROID_HOME = 'E:\melo-toolchain\android-sdk'
    $env:GRADLE_USER_HOME = 'E:\melo-toolchain\gradle-home'
    $tasks = if ($Tasks.Count -gt 0) {
        @($Tasks)
    } else {
        $defaultTasks = @(':app:assembleDebug')
        if (-not $SkipTests) { $defaultTasks += ':app:testDebugUnitTest' }
        $defaultTasks
    }
    Push-Location "${drive}:\"
    try {
        & .\gradlew.bat @tasks --console=plain
        exit $LASTEXITCODE
    } finally {
        Pop-Location
    }
} finally {
    & subst.exe "${drive}:" /D | Out-Null
}
