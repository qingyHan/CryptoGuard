[CmdletBinding()]
param(
    [ValidateSet("Start", "Stop", "Status")]
    [string]$Action = "Start",
    [int]$Port = 18090
)

$ErrorActionPreference = "Stop"
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$reportRoot = Join-Path $repoRoot "deploy\reports"
$pidPath = Join-Path $reportRoot "local-cognition.pid"
$latestLogPath = Join-Path $reportRoot "local-cognition-latest.log"

function Get-RecordedProcess {
    if (-not (Test-Path -LiteralPath $pidPath)) { return $null }
    $recordedPid = [int](Get-Content -LiteralPath $pidPath -Raw).Trim()
    return Get-Process -Id $recordedPid -ErrorAction SilentlyContinue
}

function Stop-RecordedProcess {
    $process = Get-RecordedProcess
    if ($null -ne $process) {
        Stop-Process -Id $process.Id
        [void]$process.WaitForExit(10000)
        Write-Host "Stopped local cognition process $($process.Id)."
    }
    if (Test-Path -LiteralPath $pidPath) { Remove-Item -LiteralPath $pidPath }
}

if ($Action -eq "Stop") {
    Stop-RecordedProcess
    exit 0
}
if ($Action -eq "Status") {
    $process = Get-RecordedProcess
    if ($null -eq $process) { Write-Host "Local cognition is not running."; exit 1 }
    Write-Host "Local cognition is running as process $($process.Id)."
    exit 0
}
if ($null -ne (Get-RecordedProcess)) {
    Write-Host "Local cognition is already running."
    exit 0
}
if (Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue) {
    throw "TCP port $Port is already in use."
}

# Cognition only needs PostgreSQL for its session ledger. Redis and ClickHouse
# remain available for cache/read paths, while Java, Kafka, MySQL, Flink and the
# Docker frontend stay stopped during this constrained stage.
$mutuallyExclusive = @(
    "crypto-cognition-py", "crypto-api", "crypto-frontend", "crypto-collector",
    "crypto-kafka", "crypto-mysql", "crypto-flink-jobmanager",
    "crypto-flink-taskmanager", "crypto-flink-taskmanager-2",
    "crypto-prometheus", "crypto-grafana"
)
$running = @(docker ps --format "{{.Names}}")
$toStop = @($mutuallyExclusive | Where-Object { $running -contains $_ })
if ($toStop.Count -gt 0) { docker stop $toStop | Out-Null }

$envPath = Join-Path $repoRoot ".env"
if (-not (Test-Path -LiteralPath $envPath)) {
    throw "Missing $envPath. Copy .env.example and provide local-only credentials first."
}
$values = @{}
Get-Content -LiteralPath $envPath | ForEach-Object {
    $line = $_.Trim()
    if (-not $line -or $line.StartsWith("#") -or -not $line.Contains("=")) { return }
    $parts = $line.Split("=", 2)
    $value = $parts[1].Trim()
    if (($value.StartsWith('"') -and $value.EndsWith('"')) -or
        ($value.StartsWith("'") -and $value.EndsWith("'"))) {
        $value = $value.Substring(1, $value.Length - 2)
    }
    $values[$parts[0].Trim()] = $value
}

$python = Join-Path $repoRoot ".venv\cognition-win\Scripts\python.exe"
if (-not (Test-Path -LiteralPath $python)) {
    throw "Windows cognition environment is missing at $python. Create it with Python 3.12 and install crypto-cognition-py first."
}

# Ignore repository .env auto-loading and expose only the inputs required by
# this local stage. In particular, no provider key is inherited, so validation
# cannot accidentally call an external LLM.
$env:COGNITION_ENV_FILE = ""
$env:ENV = "dev"
$env:HOST = "127.0.0.1"
$env:PORT = "$Port"
$env:WORKERS = "1"
$env:PG_HOST = "127.0.0.1"
$env:PG_PORT = "15432"
$env:PG_DATABASE = "crypto_analysis"
$env:PG_USER = "postgres"
$env:PG_PASSWORD = if ($values.ContainsKey("POSTGRES_PASSWORD")) { $values["POSTGRES_PASSWORD"] } else { "" }
$env:PG_SSLMODE = "disable"
$env:PG_POOL_MIN = "1"
$env:PG_POOL_MAX = "2"
$env:REDIS_HOST = "127.0.0.1"
$env:REDIS_PORT = "17379"
$env:REDIS_PASSWORD = if ($values.ContainsKey("REDIS_PASSWORD")) { $values["REDIS_PASSWORD"] } else { "" }
$env:REDIS_DB = "2"
$env:CLICKHOUSE_HOST = "127.0.0.1"
$env:CLICKHOUSE_PORT = "18123"
$env:CLICKHOUSE_USER = if ($values.ContainsKey("CLICKHOUSE_USER")) { $values["CLICKHOUSE_USER"] } else { "default" }
$env:CLICKHOUSE_PASSWORD = if ($values.ContainsKey("CLICKHOUSE_PASSWORD")) { $values["CLICKHOUSE_PASSWORD"] } else { "" }
$env:CLICKHOUSE_DATABASE = "crypto_data"
$env:JAVA_API_BASE_URL = "http://127.0.0.1:18080"
$env:JAVA_API_INTERNAL_TOKEN = if ($values.ContainsKey("JAVA_API_INTERNAL_TOKEN")) { $values["JAVA_API_INTERNAL_TOKEN"] } else { "local-java-disabled" }
$env:COGNITION_PY_INTERNAL_TOKEN = if ($values.ContainsKey("COGNITION_PY_INTERNAL_TOKEN")) { $values["COGNITION_PY_INTERNAL_TOKEN"] } else { "local-cognition-token" }
$env:COGNITION_PY_INTERNAL_TOKEN_ROTATION = ""
@(
    "COGNITION_LLM_PRIMARY_BASE_URL", "COGNITION_LLM_PRIMARY_MODEL", "COGNITION_LLM_PRIMARY_KEY",
    "COGNITION_LLM_SECONDARY_BASE_URL", "COGNITION_LLM_SECONDARY_MODEL", "COGNITION_LLM_SECONDARY_KEY",
    "LLM_PRIMARY_BASE_URL", "LLM_PRIMARY_MODEL", "LLM_PRIMARY_API_KEY",
    "LLM_SECONDARY_BASE_URL", "LLM_SECONDARY_MODEL", "LLM_SECONDARY_API_KEY",
    "OPENAI_BASE_URL", "OPENAI_MODEL", "OPENAI_API_KEY"
) | ForEach-Object { Remove-Item "Env:$_" -ErrorAction SilentlyContinue }

New-Item -ItemType Directory -Path $reportRoot -Force | Out-Null
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$stdout = Join-Path $reportRoot "cognition-windows-$stamp.out.log"
$stderr = Join-Path $reportRoot "cognition-windows-$stamp.err.log"
$process = Start-Process -FilePath $python `
    -ArgumentList @(
        "-m", "uvicorn", "crypto_cognition_sidecar.main:app",
        "--app-dir", (Join-Path $repoRoot "crypto-cognition-py\src"),
        "--host", "127.0.0.1", "--port", "$Port", "--workers", "1"
    ) `
    -WorkingDirectory $repoRoot `
    -WindowStyle Hidden `
    -RedirectStandardOutput $stdout `
    -RedirectStandardError $stderr `
    -PassThru
$process.Id | Set-Content -LiteralPath $pidPath
@($stdout, $stderr) | Set-Content -LiteralPath $latestLogPath
Write-Host "Started current cognition sidecar as process $($process.Id) on port $Port."
Write-Host "Logs: $stdout and $stderr"
