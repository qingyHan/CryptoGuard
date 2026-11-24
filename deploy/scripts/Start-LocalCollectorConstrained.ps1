[CmdletBinding()]
param(
    [ValidateSet("Start", "Stop", "Status")]
    [string]$Action = "Start",
    [int]$Port = 18082
)

$ErrorActionPreference = "Stop"
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$reportRoot = Join-Path $repoRoot "deploy\reports"
$pidPath = Join-Path $reportRoot "local-collector.pid"
$latestLogPath = Join-Path $reportRoot "local-collector-latest.log"

function Get-RecordedProcess {
    if (-not (Test-Path -LiteralPath $pidPath)) { return $null }
    $recordedPid = [int](Get-Content -LiteralPath $pidPath -Raw).Trim()
    return Get-Process -Id $recordedPid -ErrorAction SilentlyContinue
}

if ($Action -eq "Stop") {
    $process = Get-RecordedProcess
    if ($null -ne $process) {
        Stop-Process -Id $process.Id
        [void]$process.WaitForExit(10000)
        Write-Host "Stopped local collector process $($process.Id)."
    }
    if (Test-Path -LiteralPath $pidPath) { Remove-Item -LiteralPath $pidPath }
    exit 0
}
if ($Action -eq "Status") {
    $process = Get-RecordedProcess
    if ($null -eq $process) { Write-Host "Local collector is not running."; exit 1 }
    Write-Host "Local collector is running as process $($process.Id)."
    exit 0
}
if ($null -ne (Get-RecordedProcess)) {
    Write-Host "Local collector is already running."
    exit 0
}
if (Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue) {
    throw "TCP port $Port is already in use."
}

$mutuallyExclusive = @(
    "crypto-collector", "crypto-api", "crypto-frontend", "crypto-cognition-py",
    "crypto-flink-jobmanager", "crypto-flink-taskmanager", "crypto-flink-taskmanager-2",
    "crypto-prometheus", "crypto-grafana"
)
$running = @(docker ps --format "{{.Names}}")
$toStop = @($mutuallyExclusive | Where-Object { $running -contains $_ })
if ($toStop.Count -gt 0) { docker stop $toStop | Out-Null }

$values = @{}
Get-Content -LiteralPath (Join-Path $repoRoot ".env") | ForEach-Object {
    $line = $_.Trim()
    if (-not $line -or $line.StartsWith("#") -or -not $line.Contains("=")) { return }
    $parts = $line.Split("=", 2)
    $value = $parts[1].Trim()
    if (($value.StartsWith('"') -and $value.EndsWith('"')) -or
        ($value.StartsWith("'") -and $value.EndsWith("'"))) {
        $value = $value.Substring(1, $value.Length - 2)
    }
    $values[$parts[0].Trim()] = $value
    [Environment]::SetEnvironmentVariable($parts[0].Trim(), $value, "Process")
}

$env:KAFKA_BOOTSTRAP_SERVERS = "127.0.0.1:19092"
$env:REDIS_HOST = "127.0.0.1"
$env:REDIS_PORT = "17379"
$clickHouseDatabase = if ($env:CLICKHOUSE_DB) { $env:CLICKHOUSE_DB } else { "crypto_data" }
$env:CLICKHOUSE_JDBC_URL = "jdbc:clickhouse://127.0.0.1:18123/$clickHouseDatabase"
$env:SYMBOL_MAPPING_ENABLED = "false"
$env:COLLECTOR_DEPTH_ENABLED = "false"
$env:COLLECTOR_LEADERSHIP_ENABLED = "false"
$env:LAKEHOUSE_ENABLED = "false"
$env:COLLECTOR_CORS_ALLOWED_ORIGINS = "http://localhost:5173,http://127.0.0.1:5173"
$env:BINANCE_WS_BASE_URL = "wss://stream.binance.com:9443"

$jar = Get-ChildItem (Join-Path $repoRoot "crypto-collector\target\crypto-collector-*.jar") |
    Where-Object { $_.Name -notlike "*.original" } |
    Sort-Object LastWriteTime -Descending |
    Select-Object -First 1
if ($null -eq $jar) { throw "Collector JAR is missing. Run Maven package first." }

New-Item -ItemType Directory -Path $reportRoot -Force | Out-Null
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$stdout = Join-Path $reportRoot "collector-windows-$stamp.out.log"
$stderr = Join-Path $reportRoot "collector-windows-$stamp.err.log"
$process = Start-Process -FilePath "java" `
    -ArgumentList @("-Xms128m", "-Xmx384m", "-XX:+UseG1GC", "-Dserver.port=$Port", "-jar", $jar.FullName) `
    -WorkingDirectory $repoRoot `
    -WindowStyle Hidden `
    -RedirectStandardOutput $stdout `
    -RedirectStandardError $stderr `
    -PassThru
$process.Id | Set-Content -LiteralPath $pidPath
@($stdout, $stderr) | Set-Content -LiteralPath $latestLogPath
Write-Host "Started current collector JAR as process $($process.Id) on port $Port."
