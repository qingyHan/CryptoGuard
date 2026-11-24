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

# 仅停止重复的 Python 实例，保留 Java 和真实数据依赖供工具回调。
$mutuallyExclusive = @("crypto-cognition-py")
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
if (-not $values.ContainsKey("POSTGRES_PASSWORD") -or [string]::IsNullOrWhiteSpace($values["POSTGRES_PASSWORD"])) {
    throw "POSTGRES_PASSWORD must be set in $envPath before starting the local cognition sidecar."
}

$python = Join-Path $repoRoot ".venv\cognition-win\Scripts\python.exe"
if (-not (Test-Path -LiteralPath $python)) {
    throw "Windows cognition environment is missing at $python. Create it with Python 3.12 and install crypto-cognition-py first."
}

# 忽略仓库 .env 的自动加载，只暴露本地阶段必需的输入。尤其不能继承模型提供商密钥，
# 防止验证过程意外调用外部 LLM。
$env:COGNITION_ENV_FILE = ""
$env:ENV = "dev"
$env:HOST = "127.0.0.1"
$env:PORT = "$Port"
$env:WORKERS = "1"
$env:PG_HOST = "127.0.0.1"
$env:PG_PORT = "15432"
$env:PG_DATABASE = "crypto_analysis"
$env:PG_USER = "postgres"
$env:PG_PASSWORD = $values["POSTGRES_PASSWORD"]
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
$env:CLICKHOUSE_DATABASE = if ($values["CLICKHOUSE_DB"]) {
    $values["CLICKHOUSE_DB"]
} elseif ($env:CLICKHOUSE_DB) {
    $env:CLICKHOUSE_DB
} else {
    "crypto_data"
}
$env:JAVA_API_BASE_URL = "http://127.0.0.1:18080"
$env:JAVA_API_INTERNAL_TOKEN = if ($values.ContainsKey("JAVA_API_INTERNAL_TOKEN")) { $values["JAVA_API_INTERNAL_TOKEN"] } else { "local-java-disabled" }
$env:COGNITION_PY_INTERNAL_TOKEN = if ($values.ContainsKey("COGNITION_PY_INTERNAL_TOKEN")) { $values["COGNITION_PY_INTERNAL_TOKEN"] } else { "local-cognition-token" }
$env:COGNITION_PY_INTERNAL_TOKEN_ROTATION = ""
# Java 网关和 Python 必须读取同一主体签名密钥。
if (-not $values.ContainsKey("COGNITION_PRINCIPAL_SIGNING_SECRET") -or $values["COGNITION_PRINCIPAL_SIGNING_SECRET"].Length -lt 32) {
    throw "COGNITION_PRINCIPAL_SIGNING_SECRET must contain at least 32 characters in .env."
}
$env:COGNITION_PRINCIPAL_SIGNING_SECRET = $values["COGNITION_PRINCIPAL_SIGNING_SECRET"]
$env:COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION = ""
$env:COGNITION_LOCAL_NO_LLM = "true"
# Pydantic 设置会将仓库 .env 作为回退来源；显式清空所有 LLM 别名，确保受限阶段不会
# 从该文件或机器环境继承模型提供商密钥。
@(
    "COGNITION_LLM_PRIMARY_BASE_URL", "COGNITION_LLM_PRIMARY_MODEL", "COGNITION_LLM_PRIMARY_KEY",
    "COGNITION_LLM_SECONDARY_BASE_URL", "COGNITION_LLM_SECONDARY_MODEL", "COGNITION_LLM_SECONDARY_KEY",
    "LLM_PRIMARY_BASE_URL", "LLM_PRIMARY_MODEL", "LLM_PRIMARY_API_KEY",
    "LLM_SECONDARY_BASE_URL", "LLM_SECONDARY_MODEL", "LLM_SECONDARY_API_KEY",
    "OPENAI_BASE_URL", "OPENAI_MODEL", "OPENAI_API_KEY"
) | ForEach-Object { Set-Item "Env:$_" -Value "" }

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
$startupDeadline = (Get-Date).AddSeconds(30)
$healthy = $false
while ((Get-Date) -lt $startupDeadline -and -not $process.HasExited) {
    try {
        $response = Invoke-WebRequest -Uri "http://127.0.0.1:$Port/health" -NoProxy -TimeoutSec 2
        if ($response.StatusCode -eq 200) { $healthy = $true; break }
    } catch {
        Start-Sleep -Milliseconds 500
    }
    $process.Refresh()
}
if (-not $healthy) {
    throw "Cognition startup did not pass the health check. Inspect $stderr and restore dependencies from crypto-cognition-py/uv.lock."
}
Write-Host "Started current cognition sidecar as process $($process.Id) on port $Port."
Write-Host "Logs: $stdout and $stderr"
