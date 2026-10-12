param(
    [ValidateSet("auto", "clickhouse", "synthetic")]
    [string]$Source = $env:MODEL_TRAIN_SOURCE,
    [string]$Symbols = $env:MODEL_TRAIN_SYMBOLS,
    [string]$Timeframe = $env:MODEL_TRAIN_TIMEFRAME,
    [int]$LookbackDays = 30,
    [int]$HorizonMinutes = 30,
    [int]$MinSamples = 1000,
    [string]$OutputDir = $env:MODEL_TRAIN_OUTPUT_DIR,
    [string]$ReportPath = "deploy/reports/model-training-latest.json",
    [switch]$NoFallbackSynthetic,
    [switch]$DryRun,
    # 训练完成后自动跑产物三件套校验，FAIL 时整个管线 FAIL
    [switch]$SkipVerify,
    # bootstrap 模式: 当 Python ML 依赖不可用时，回退到 generate_signal_model.py
    [switch]$BootstrapOnly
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
$trainScript = Join-Path $repoRoot "tools/model/train_signal_model.py"
$bootstrapScript = Join-Path $repoRoot "tools/model/generate_signal_model.py"
$verifyScript = Join-Path $repoRoot "tools/model/verify_signal_model.py"
$resolvedSource = Resolve-Default $Source "clickhouse"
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
if ($HorizonMinutes -ne 30) {
    throw "The initial signal model contract requires a 30-minute horizon. Use -HorizonMinutes 30."
}

if ($BootstrapOnly) {
    # bootstrap 路径只调用 generate_signal_model.py（仅依赖 Python 标准库）
    $argsList = @($bootstrapScript, "--output-dir", $resolvedOutputDir)
} else {
    $argsList = @(
        $trainScript,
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
}

$report = [ordered]@{
    status = "DRY_RUN"
    mode = if ($BootstrapOnly) { "BOOTSTRAP" } else { "TRAIN" }
    source = $resolvedSource
    symbols = $resolvedSymbols
    timeframe = $resolvedTimeframe
    lookbackDays = $LookbackDays
    horizonMinutes = $HorizonMinutes
    minSamples = $MinSamples
    outputDir = $resolvedOutputDir
    command = "python " + (($argsList | ForEach-Object { '"' + $_ + '"' }) -join " ")
    startedAt = (Get-Date).ToUniversalTime().ToString("o")
    verify = [ordered]@{
        skipped = [bool]$SkipVerify
        status = "NOT_RUN"
    }
}

if (-not $DryRun) {
    $process = Start-Process -FilePath "python" -ArgumentList $argsList -Wait -NoNewWindow -PassThru
    $report.status = if ($process.ExitCode -eq 0) { "PASS" } else { "FAIL" }
    $report.exitCode = $process.ExitCode
    if ($process.ExitCode -ne 0) {
        $report.completedAt = (Get-Date).ToUniversalTime().ToString("o")
        New-Item -ItemType Directory -Force -Path (Split-Path -Parent $resolvedReportPath) | Out-Null
        $report | ConvertTo-Json -Depth 6 | Set-Content -Encoding UTF8 -Path $resolvedReportPath
        throw "Model training failed with exit code $($process.ExitCode)"
    }

    # 训练成功后自动跑产物校验
    if (-not $SkipVerify) {
        Write-Host "`nVerifying model artifacts..."
        $verifyArgs = @($verifyScript, "--models-dir", $resolvedOutputDir)
        $verifyProcess = Start-Process -FilePath "python" -ArgumentList $verifyArgs -Wait -NoNewWindow -PassThru
        $report.verify.status = if ($verifyProcess.ExitCode -eq 0) { "PASS" } else { "FAIL" }
        $report.verify.exitCode = $verifyProcess.ExitCode
        if ($verifyProcess.ExitCode -ne 0) {
            $report.status = "FAIL"
            $report.completedAt = (Get-Date).ToUniversalTime().ToString("o")
            New-Item -ItemType Directory -Force -Path (Split-Path -Parent $resolvedReportPath) | Out-Null
            $report | ConvertTo-Json -Depth 6 | Set-Content -Encoding UTF8 -Path $resolvedReportPath
            throw "Model artifact verification failed (exit code $($verifyProcess.ExitCode))"
        }
    }
}

$report.completedAt = (Get-Date).ToUniversalTime().ToString("o")
New-Item -ItemType Directory -Force -Path (Split-Path -Parent $resolvedReportPath) | Out-Null
$report | ConvertTo-Json -Depth 6 | Set-Content -Encoding UTF8 -Path $resolvedReportPath
Write-Host "Model training pipeline report: $resolvedReportPath"
