[CmdletBinding()]
param(
    [ValidateSet("Start", "Stop", "Status")]
    [string]$Action = "Start",
    [int]$Port = 18080
)

$ErrorActionPreference = "Stop"
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$reportRoot = Join-Path $repoRoot "deploy\reports"
$pidPath = Join-Path $reportRoot "local-api.pid"
$latestLogPath = Join-Path $reportRoot "local-api-latest.log"

function Get-RecordedProcess {
    if (-not (Test-Path -LiteralPath $pidPath)) {
        return $null
    }
    $recordedPid = [int](Get-Content -LiteralPath $pidPath -Raw).Trim()
    return Get-Process -Id $recordedPid -ErrorAction SilentlyContinue
}

function Stop-RecordedProcess {
    $process = Get-RecordedProcess
    if ($null -ne $process) {
        Stop-Process -Id $process.Id
        [void]$process.WaitForExit(10000)
        Write-Host "Stopped local API process $($process.Id)."
    }
    if (Test-Path -LiteralPath $pidPath) {
        Remove-Item -LiteralPath $pidPath
    }
}

if ($Action -eq "Stop") {
    Stop-RecordedProcess
    exit 0
}

if ($Action -eq "Status") {
    $process = Get-RecordedProcess
    if ($null -eq $process) {
        Write-Host "Local API is not running."
        exit 1
    }
    Write-Host "Local API is running as process $($process.Id)."
    exit 0
}

$existingProcess = Get-RecordedProcess
if ($null -ne $existingProcess) {
    Write-Host "Local API is already running as process $($existingProcess.Id)."
    exit 0
}

$listener = Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue
if ($null -ne $listener) {
    throw "TCP port $Port is already in use by process $($listener.OwningProcess)."
}

# Keep one frontend implementation and one backend stage active. These services
# are not needed while the API is being validated and can exceed a 4 GiB Docker
# Desktop memory budget when combined.
$mutuallyExclusiveServices = @(
    "crypto-api",
    "crypto-frontend",
    "crypto-collector",
    "crypto-cognition-py",
    "crypto-prometheus",
    "crypto-grafana",
    "crypto-flink-jobmanager",
    "crypto-flink-taskmanager"
)
$runningNames = @(docker ps --format "{{.Names}}")
$toStop = @($mutuallyExclusiveServices | Where-Object { $runningNames -contains $_ })
if ($toStop.Count -gt 0) {
    docker stop $toStop | Out-Null
}

$envPath = Join-Path $repoRoot ".env"
if (-not (Test-Path -LiteralPath $envPath)) {
    throw "Missing $envPath. Copy .env.example and provide local-only credentials first."
}

Get-Content -LiteralPath $envPath | ForEach-Object {
    $line = $_.Trim()
    if (-not $line -or $line.StartsWith("#") -or -not $line.Contains("=")) {
        return
    }
    $parts = $line.Split("=", 2)
    $name = $parts[0].Trim()
    $value = $parts[1].Trim()
    if (($value.StartsWith('"') -and $value.EndsWith('"')) -or
        ($value.StartsWith("'") -and $value.EndsWith("'"))) {
        $value = $value.Substring(1, $value.Length - 2)
    }
    [Environment]::SetEnvironmentVariable($name, $value, "Process")
}

$env:MYSQL_HOST = "127.0.0.1"
$env:MYSQL_PORT = "23307"
$env:MYSQL_USER = "crypto_app"
$env:MYSQL_PASSWORD = $env:MYSQL_APP_PASSWORD
$env:CRYPTO_MYSQL_SCHEMA_EXPECTED_MIGRATION_DEFINER = "$($env:MYSQL_MIGRATION_USER)@%"
$env:CLICKHOUSE_HOST = "127.0.0.1"
$env:CLICKHOUSE_PORT = "18123"
$env:CLICKHOUSE_HTTP_URL = "http://127.0.0.1:18123"
$env:CLICKHOUSE_JDBC_URL = "jdbc:clickhouse://127.0.0.1:18123/crypto_data?serverTimezone=UTC"
$env:REDIS_HOST = "127.0.0.1"
$env:REDIS_PORT = "17379"
$env:KAFKA_BOOTSTRAP_SERVERS = "127.0.0.1:19092"
$env:COGNITION_CASELIB_DATASOURCE_URL = "jdbc:postgresql://127.0.0.1:15432/crypto_analysis"
$env:COGNITION_CASELIB_DATASOURCE_USERNAME = "postgres"
$env:COGNITION_CASELIB_DATASOURCE_PASSWORD = ""
$env:COGNITION_PY_ENABLED = "false"
$env:CRYPTO_MODEL_TRAINING_ENABLED = "false"
$env:CORS_ALLOWED_ORIGINS = "http://localhost:5173,http://127.0.0.1:5173"

$jar = Get-ChildItem (Join-Path $repoRoot "crypto-api-service\target\crypto-api-service-*.jar") |
    Sort-Object LastWriteTime -Descending |
    Select-Object -First 1
if ($null -eq $jar) {
    throw "API JAR is missing. Run Maven package before starting the constrained runtime."
}

New-Item -ItemType Directory -Path $reportRoot -Force | Out-Null
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$stdout = Join-Path $reportRoot "api-windows-$stamp.out.log"
$stderr = Join-Path $reportRoot "api-windows-$stamp.err.log"
$arguments = @(
    "-Xms256m",
    "-Xmx640m",
    "-XX:+UseG1GC",
    "-Dserver.port=$Port",
    "-jar",
    $jar.FullName
)
$process = Start-Process -FilePath "java" `
    -ArgumentList $arguments `
    -WorkingDirectory $repoRoot `
    -WindowStyle Hidden `
    -RedirectStandardOutput $stdout `
    -RedirectStandardError $stderr `
    -PassThru
$process.Id | Set-Content -LiteralPath $pidPath
@($stdout, $stderr) | Set-Content -LiteralPath $latestLogPath

Write-Host "Started current API JAR as process $($process.Id) on port $Port."
Write-Host "Logs: $stdout and $stderr"
