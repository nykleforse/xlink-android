#Requires -Version 5.1

[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

function Invoke-NativeStep {
    param(
        [Parameter(Mandatory = $true)]
        [string]$Name,

        [Parameter(Mandatory = $true)]
        [string]$FilePath,

        [Parameter(Mandatory = $true)]
        [string[]]$Arguments
    )

    Write-Host "==> $Name"
    & $FilePath @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "$Name failed with exit code $LASTEXITCODE"
    }
}

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$gradleWrapper = if ($env:OS -eq "Windows_NT") {
    Join-Path $repoRoot "gradlew.bat"
} else {
    Join-Path $repoRoot "gradlew"
}

Push-Location $repoRoot
try {
    Invoke-NativeStep "Android unit tests, Kotlin compile, and lint" $gradleWrapper @(
        ":app:testDebugUnitTest",
        ":app:compileDebugKotlin",
        ":app:lintDebug"
    )
    Invoke-NativeStep "Install Cloud Functions test dependencies" "npm" @(
        "--prefix",
        "functions",
        "ci"
    )
    Invoke-NativeStep "Cloud Functions unit tests" "npm" @(
        "--prefix",
        "functions",
        "test"
    )
    Invoke-NativeStep "Firestore rules regression suite" "npm" @(
        "--prefix",
        "functions",
        "run",
        "test:rules"
    )
    Invoke-NativeStep "Firestore security target suite" "npm" @(
        "--prefix",
        "functions",
        "run",
        "test:rules:security-target"
    )
    Invoke-NativeStep "Auth, Functions and Firestore callable integration suite" "npm" @(
        "--prefix",
        "functions",
        "run",
        "test:callables"
    )
    Invoke-NativeStep "Cloud Functions JavaScript syntax" "npm" @(
        "--prefix",
        "functions",
        "run",
        "lint"
    )

    if ($env:GITHUB_ACTIONS -eq "true") {
        & git rev-parse --verify "HEAD^" *> $null
        if ($LASTEXITCODE -eq 0) {
            Invoke-NativeStep "Git committed-range whitespace check" "git" @(
                "diff",
                "--check",
                "HEAD^",
                "HEAD"
            )
        } else {
            Invoke-NativeStep "Git root-commit whitespace check" "git" @(
                "diff-tree",
                "--check",
                "--root",
                "--no-commit-id",
                "-r",
                "HEAD"
            )
        }
    } else {
        Invoke-NativeStep "Git working-tree whitespace check" "git" @(
            "diff",
            "--check"
        )
    }
} finally {
    Pop-Location
}
