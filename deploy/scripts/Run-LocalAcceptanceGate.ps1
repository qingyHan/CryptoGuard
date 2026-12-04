param(
    [switch]$SkipCollector,
    [switch]$SkipApi,
    [switch]$SkipFlink,
    [switch]$SkipFrontendUnit,
    [switch]$SkipFrontendBuild,
    [switch]$SkipFrontendE2E,
    [switch]$SkipRuntimeGate,
    [switch]$EnableRuntimeGate,
    [string]$RuntimeGateApiBaseUrl = "http://localhost:18080",
    [string]$OutputDir = "deploy/reports"
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

if (-not (Test-Path $OutputDir)) {
    New-Item -ItemType Directory -Path $OutputDir -Force | Out-Null
}

$timestamp = Get-Date -Format "yyyyMMdd-HHmmss"
$jsonPath = Join-Path $OutputDir "local-acceptance-result-$timestamp.json"
$mdPath = Join-Path $OutputDir "local-acceptance-report-$timestamp.md"
$rootDir = Resolve-Path (Join-Path $PSScriptRoot "..\..")
$frontendDir = Join-Path $rootDir "crypto-frontend"
$isWindowsVariable = Get-Variable -Name IsWindows -ErrorAction SilentlyContinue
$onWindows = if ($null -ne $isWindowsVariable) {
    [bool]$isWindowsVariable.Value
} else {
    $env:OS -eq "Windows_NT"
}
$npmExecutable = if ($onWindows) { "npm.cmd" } else { "npm" }
$pwshExecutable = if ($onWindows) { "powershell" } else { "pwsh" }
$pythonExecutable = if ($onWindows) { "python" } else { "python3" }

$steps = New-Object System.Collections.Generic.List[object]

function Invoke-AcceptanceStep {
    param(
        [string]$Name,
        [string]$WorkingDirectory,
        [string]$Executable,
        [string[]]$Arguments
    )

    Write-Host "[acceptance] START $Name"
    $startedAt = Get-Date
    $output = @()
    $success = $false
    $exitCode = -1
    $errorMessage = $null

    try {
        $stdoutPath = [System.IO.Path]::GetTempFileName()
        $stderrPath = [System.IO.Path]::GetTempFileName()
        try {
            $process = Start-Process `
                -FilePath $Executable `
                -ArgumentList $Arguments `
                -WorkingDirectory $WorkingDirectory `
                -NoNewWindow `
                -Wait `
                -PassThru `
                -RedirectStandardOutput $stdoutPath `
                -RedirectStandardError $stderrPath
            $stdoutLines = if (Test-Path $stdoutPath) { Get-Content -Path $stdoutPath } else { @() }
            $stderrLines = if (Test-Path $stderrPath) { Get-Content -Path $stderrPath } else { @() }
            $output = @($stdoutLines + $stderrLines)
            $exitCode = $process.ExitCode
            $success = ($exitCode -eq 0)
            if (-not $success) {
                $lastStdErr = @($stderrLines | Select-Object -Last 1)
                if ($lastStdErr.Count -gt 0) {
                    $errorMessage = "$($lastStdErr[0])"
                }
                if ([string]::IsNullOrWhiteSpace($errorMessage)) {
                    $lastOutput = @($output | Select-Object -Last 1)
                    if ($lastOutput.Count -gt 0) {
                        $errorMessage = "$($lastOutput[0])"
                    }
                }
            }
        } finally {
            Remove-Item -Path $stdoutPath, $stderrPath -ErrorAction SilentlyContinue
        }
    } catch {
        $exitCode = 1
        $errorMessage = $_.Exception.Message
        $success = $false
        if ($output.Count -eq 0) {
            $output = @($errorMessage)
        }
    }

    $endedAt = Get-Date
    $durationSec = [Math]::Round(($endedAt - $startedAt).TotalSeconds, 2)
    $step = [ordered]@{
        name = $Name
        workdir = $WorkingDirectory
        executable = $Executable
        arguments = $Arguments
        startedAt = $startedAt.ToString("o")
        endedAt = $endedAt.ToString("o")
        durationSec = $durationSec
        success = $success
        exitCode = $exitCode
        error = $errorMessage
        outputTail = @($output | Select-Object -Last 20 | ForEach-Object { "$_" })
    }
    $steps.Add($step) | Out-Null

    if ($success) {
        Write-Host "[acceptance] PASS  $Name (${durationSec}s)"
    } else {
        Write-Host "[acceptance] FAIL  $Name (${durationSec}s)"
    }
}

if (-not $SkipCollector) {
    Invoke-AcceptanceStep `
        -Name "collector-tests" `
        -WorkingDirectory $rootDir `
        -Executable "mvn" `
        -Arguments @("-pl", "crypto-collector", "-am", "test", "-DskipITs")
}

if (-not $SkipApi) {
    Invoke-AcceptanceStep `
        -Name "api-mybatis-backport" `
        -WorkingDirectory $rootDir `
        -Executable $pythonExecutable `
        -Arguments @("tools/quality/bootstrap_mybatis_backport.py")
    if ($steps[$steps.Count - 1].success) {
        Invoke-AcceptanceStep `
            -Name "api-tests" `
            -WorkingDirectory $rootDir `
            -Executable "mvn" `
            -Arguments @("-pl", "crypto-api-service", "-am", "test", "-DskipITs")
    }
}

if (-not $SkipFlink) {
    Invoke-AcceptanceStep `
        -Name "flink-tests" `
        -WorkingDirectory $rootDir `
        -Executable "mvn" `
        -Arguments @("-pl", "crypto-flink-jobs", "-am", "test", "-DskipITs")
}

if (-not $SkipFrontendUnit) {
    Invoke-AcceptanceStep `
        -Name "frontend-unit" `
        -WorkingDirectory $frontendDir `
        -Executable $npmExecutable `
        -Arguments @("run", "test:unit")
}

if (-not $SkipFrontendBuild) {
    Invoke-AcceptanceStep `
        -Name "frontend-build" `
        -WorkingDirectory $frontendDir `
        -Executable $npmExecutable `
        -Arguments @("run", "build")
}

$runRuntimeGate = $true
if ($PSBoundParameters.ContainsKey("EnableRuntimeGate")) {
    $runRuntimeGate = $EnableRuntimeGate.IsPresent
}
if ($SkipRuntimeGate) {
    $runRuntimeGate = $false
}

if ($runRuntimeGate) {
    Invoke-AcceptanceStep `
        -Name "runtime-release-gate" `
        -WorkingDirectory $rootDir `
        -Executable $pwshExecutable `
        -Arguments @(
            "-NoProfile",
            "-ExecutionPolicy", "Bypass",
            "-File", (Join-Path $rootDir "deploy\scripts\Run-LocalRuntimeGate.ps1"),
            "-ApiBaseUrl", $RuntimeGateApiBaseUrl,
            "-OutputDir", $OutputDir
        )
}

if (-not $SkipFrontendE2E) {
    Invoke-AcceptanceStep `
        -Name "frontend-e2e-core" `
        -WorkingDirectory $frontendDir `
        -Executable $npmExecutable `
        -Arguments @("run", "test:e2e:core")
}

$successCount = @($steps | Where-Object { $_.success }).Count
$failedSteps = @($steps | Where-Object { -not $_.success })
$report = [ordered]@{
    generatedAt = (Get-Date).ToString("o")
    rootDir = "$rootDir"
    success = ($failedSteps.Count -eq 0)
    successCount = $successCount
    totalSteps = $steps.Count
    steps = $steps
}

$report | ConvertTo-Json -Depth 6 | Out-File -FilePath $jsonPath -Encoding utf8

$lines = @()
$lines += "# Local Acceptance Gate Report ($timestamp)"
$lines += ""
$lines += "- Root: $rootDir"
$lines += "- Success: $($report.success)"
$lines += "- Passed: $successCount / $($steps.Count)"
$lines += ""
$lines += "| Step | Status | Duration (s) | Exit Code |"
$lines += "| --- | --- | --- | --- |"
foreach ($step in $steps) {
    $status = if ($step.success) { "PASS" } else { "FAIL" }
    $lines += "| $($step.name) | $status | $($step.durationSec) | $($step.exitCode) |"
}
$lines += ""
$lines += "## Step Details"
foreach ($step in $steps) {
    $status = if ($step.success) { "PASS" } else { "FAIL" }
    $lines += ""
    $lines += "### $($step.name)"
    $lines += "- status: $status"
    $lines += "- workdir: $($step.workdir)"
    $lines += "- command: $($step.executable) $([string]::Join(' ', $step.arguments))"
    $lines += "- durationSec: $($step.durationSec)"
    if ($step.error) {
        $lines += "- error: $($step.error)"
    }
    $lines += "- outputTail:"
    foreach ($line in $step.outputTail) {
        $lines += "  - $line"
    }
}
$lines += ""
$lines += "## Raw Files"
$lines += "- json: $jsonPath"

$lines -join [Environment]::NewLine | Out-File -FilePath $mdPath -Encoding utf8

Write-Host ""
Write-Host "[acceptance] report generated:"
Write-Host "  $jsonPath"
Write-Host "  $mdPath"

if ($failedSteps.Count -gt 0) {
    exit 1
}
