param(
    [ValidateSet("auto", "clickhouse", "synthetic")]
    [string]$Source = $env:MODEL_TRAIN_SOURCE,
    [string]$Symbols = $env:MODEL_TRAIN_SYMBOLS,
    [string]$Timeframe = $env:MODEL_TRAIN_TIMEFRAME,
    [int]$LookbackDays = 30,
    [int]$HorizonMinutes = 15,
    [int]$MinSamples = 1000,
    [string]$OutputDir = $env:MODEL_TRAIN_OUTPUT_DIR,
    [string]$ReportPath = "deploy/reports/model-training-latest.json",
    [switch]$NoFallbackSynthetic,
    [switch]$DryRun
)

$ErrorActionPreference = "Stop"

function Resolve-Default {
    param(
        [string]$Value,
        [string]$Default
    )
    if ([string]::IsNullOrWhiteSpace($Value)) {
        return $Default
    }
    return $Value
}

$repoRoot = Resolve-Path (Join-Path $PSScriptRoot "../..")
$scriptPath = Join-Path $repoRoot "tools/model/train_signal_model.py"
$resolvedSource = Resolve-Default $Source "auto"
$resolvedSymbols = Resolve-Default $Symbols "BTC-USDT,ETH-USDT,BNB-USDT,SOL-USDT"
$resolvedTimeframe = Resolve-Default $Timeframe "1m"
$resolvedOutputDir = Resolve-Default $OutputDir (Join-Path $repoRoot "crypto-api-service/src/main/resources/models")
$resolvedReportPath = Join-Path $repoRoot $ReportPath
if (-not $PSBoundParameters.ContainsKey("LookbackDays") -and -not [string]::IsNullOrWhiteSpace($env:MODEL_TRAIN_LOOKBACK_DAYS)) {
    $LookbackDays = [int]$env:MODEL_TRAIN_LOOKBACK_DAYS
}
if (-not $PSBoundParameters.ContainsKey("HorizonMinutes") -and -not [string]::IsNullOrWhiteSpace($env:MODEL_TRAIN_HORIZON_MINUTES)) {
    $HorizonMinutes = [int]$env:MODEL_TRAIN_HORIZON_MINUTES
}
if (-not $PSBoundParameters.ContainsKey("MinSamples") -and -not [string]::IsNullOrWhiteSpace($env:MODEL_TRAIN_MIN_SAMPLES)) {
    $MinSamples = [int]$env:MODEL_TRAIN_MIN_SAMPLES
}

$argsList = @(
    $scriptPath,
    "--source", $resolvedSource,
    "--symbols", $resolvedSymbols,
    "--timeframe", $resolvedTimeframe,
    "--lookback-days", "$LookbackDays",
    "--horizon-minutes", "$HorizonMinutes",
    "--min-samples", "$MinSamples",
    "--output-dir", $resolvedOutputDir
)

if ($NoFallbackSynthetic) {
    $argsList += "--no-fallback-synthetic"
}

$report = [ordered]@{
    status = "DRY_RUN"
    source = $resolvedSource
    symbols = $resolvedSymbols
    timeframe = $resolvedTimeframe
    lookbackDays = $LookbackDays
    horizonMinutes = $HorizonMinutes
    minSamples = $MinSamples
    outputDir = $resolvedOutputDir
    command = "python " + (($argsList | ForEach-Object { '"' + $_ + '"' }) -join " ")
    startedAt = (Get-Date).ToUniversalTime().ToString("o")
}

if (-not $DryRun) {
    $process = Start-Process -FilePath "python" -ArgumentList $argsList -Wait -NoNewWindow -PassThru
    $report.status = if ($process.ExitCode -eq 0) { "PASS" } else { "FAIL" }
    $report.exitCode = $process.ExitCode
    if ($process.ExitCode -ne 0) {
        throw "Model training failed with exit code $($process.ExitCode)"
    }
}

$report.completedAt = (Get-Date).ToUniversalTime().ToString("o")
New-Item -ItemType Directory -Force -Path (Split-Path -Parent $resolvedReportPath) | Out-Null
$report | ConvertTo-Json -Depth 6 | Set-Content -Encoding UTF8 -Path $resolvedReportPath
Write-Host "Model training pipeline report: $resolvedReportPath"
