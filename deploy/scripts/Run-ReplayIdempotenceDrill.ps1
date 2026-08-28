param(
    [string]$ClickHouseUrl = "http://localhost:18123",
    [string]$Database = "crypto_replay_probe",
    [string]$OutputDir = "deploy/reports",
    [int]$HttpTimeoutSec = 15,
    [switch]$KeepProbeDatabase,
    [switch]$DryRun
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

if (-not (Test-Path $OutputDir)) {
    New-Item -ItemType Directory -Path $OutputDir -Force | Out-Null
}

$timestamp = Get-Date -Format "yyyyMMdd-HHmmss"
$jsonPath = Join-Path $OutputDir "replay-idempotence-result-$timestamp.json"
$mdPath = Join-Path $OutputDir "replay-idempotence-report-$timestamp.md"

function Invoke-ClickHouse {
    param([string]$Sql)
    $uri = "$ClickHouseUrl/?database=$Database"
    Invoke-RestMethod -Method Post -Uri $uri -TimeoutSec $HttpTimeoutSec -Body $Sql
}

function Invoke-ClickHouseDefault {
    param([string]$Sql)
    Invoke-RestMethod -Method Post -Uri $ClickHouseUrl -TimeoutSec $HttpTimeoutSec -Body $Sql
}

function New-ProbeDefinition {
    param(
        [string]$Name,
        [string]$CreateSql,
        [string]$OldRowSql,
        [string]$NewRowSql,
        [string]$AssertSql,
        [string]$ExpectedValue
    )
    return [ordered]@{
        name = $Name
        createSql = $CreateSql
        oldRowSql = $OldRowSql
        newRowSql = $NewRowSql
        assertSql = $AssertSql
        expectedValue = $ExpectedValue
    }
}

$probes = @(
    (New-ProbeDefinition `
        -Name "dws_kline_1m_replacing_key" `
        -CreateSql @"
CREATE TABLE IF NOT EXISTS dws_kline_1m_probe (
    std_symbol String,
    open_time DateTime,
    close_time DateTime,
    close Decimal(18, 8),
    updated_at DateTime
) ENGINE = ReplacingMergeTree(updated_at)
ORDER BY (std_symbol, open_time)
"@ `
        -OldRowSql "INSERT INTO dws_kline_1m_probe VALUES ('REPLAY-PROBE-USDT', toDateTime('2026-04-30 00:00:00'), toDateTime('2026-04-30 00:00:59'), 100.00000000, toDateTime('2026-04-30 00:01:00'))" `
        -NewRowSql "INSERT INTO dws_kline_1m_probe VALUES ('REPLAY-PROBE-USDT', toDateTime('2026-04-30 00:00:00'), toDateTime('2026-04-30 00:00:59'), 101.25000000, toDateTime('2026-04-30 00:02:00'))" `
        -AssertSql "SELECT toString(close) FROM dws_kline_1m_probe FINAL WHERE std_symbol='REPLAY-PROBE-USDT' AND open_time=toDateTime('2026-04-30 00:00:00')" `
        -ExpectedValue "101.25000000"),
    (New-ProbeDefinition `
        -Name "ads_active_signal_replacing_key" `
        -CreateSql @"
CREATE TABLE IF NOT EXISTS ads_model_signal_active_1m_probe (
    std_symbol String,
    timeframe String,
    ts DateTime,
    model_name String,
    signal String,
    updated_at DateTime
) ENGINE = ReplacingMergeTree(updated_at)
ORDER BY (std_symbol, timeframe, ts)
"@ `
        -OldRowSql "INSERT INTO ads_model_signal_active_1m_probe VALUES ('REPLAY-PROBE-USDT', '1m', toDateTime('2026-04-30 00:00:00'), 'rule-baseline', 'BUY', toDateTime('2026-04-30 00:01:00'))" `
        -NewRowSql "INSERT INTO ads_model_signal_active_1m_probe VALUES ('REPLAY-PROBE-USDT', '1m', toDateTime('2026-04-30 00:00:00'), 'linear-candidate', 'SELL', toDateTime('2026-04-30 00:02:00'))" `
        -AssertSql "SELECT concat(model_name, ':', signal) FROM ads_model_signal_active_1m_probe FINAL WHERE std_symbol='REPLAY-PROBE-USDT' AND timeframe='1m' AND ts=toDateTime('2026-04-30 00:00:00')" `
        -ExpectedValue "linear-candidate:SELL"),
    (New-ProbeDefinition `
        -Name "ads_onchain_flow_replacing_key" `
        -CreateSql @"
CREATE TABLE IF NOT EXISTS ads_onchain_exchange_flow_1h_probe (
    std_symbol String,
    window_start DateTime,
    netflow_signal String,
    confidence Decimal(6, 4),
    updated_at DateTime
) ENGINE = ReplacingMergeTree(updated_at)
ORDER BY (std_symbol, window_start)
"@ `
        -OldRowSql "INSERT INTO ads_onchain_exchange_flow_1h_probe VALUES ('REPLAY-PROBE-USDT', toDateTime('2026-04-30 00:00:00'), 'NEUTRAL', 0.5000, toDateTime('2026-04-30 00:01:00'))" `
        -NewRowSql "INSERT INTO ads_onchain_exchange_flow_1h_probe VALUES ('REPLAY-PROBE-USDT', toDateTime('2026-04-30 00:00:00'), 'EXCHANGE_OUTFLOW', 0.9200, toDateTime('2026-04-30 00:02:00'))" `
        -AssertSql "SELECT concat(netflow_signal, ':', toString(confidence)) FROM ads_onchain_exchange_flow_1h_probe FINAL WHERE std_symbol='REPLAY-PROBE-USDT' AND window_start=toDateTime('2026-04-30 00:00:00')" `
        -ExpectedValue "EXCHANGE_OUTFLOW:0.9200")
)

$results = @()
$success = $true
$errorMessage = $null

try {
    if (-not $DryRun) {
        Invoke-ClickHouseDefault -Sql "CREATE DATABASE IF NOT EXISTS $Database" | Out-Null
    }
    foreach ($probe in $probes) {
        if ($DryRun) {
            $results += [ordered]@{
                name = $probe.name
                success = $true
                dryRun = $true
                expectedValue = $probe.expectedValue
                actualValue = "<dry-run>"
            }
            continue
        }
        Invoke-ClickHouse -Sql "DROP TABLE IF EXISTS $($probe.name)" | Out-Null
        Invoke-ClickHouse -Sql $probe.createSql | Out-Null
        Invoke-ClickHouse -Sql $probe.oldRowSql | Out-Null
        Invoke-ClickHouse -Sql $probe.newRowSql | Out-Null
        $actual = "$(Invoke-ClickHouse -Sql $probe.assertSql)".Trim()
        $probeSuccess = $actual -eq $probe.expectedValue
        if (-not $probeSuccess) {
            $success = $false
        }
        $results += [ordered]@{
            name = $probe.name
            success = $probeSuccess
            dryRun = $false
            expectedValue = $probe.expectedValue
            actualValue = $actual
        }
    }
} catch {
    $success = $false
    $errorMessage = $_.Exception.Message
} finally {
    if (-not $DryRun -and -not $KeepProbeDatabase) {
        try {
            Invoke-ClickHouseDefault -Sql "DROP DATABASE IF EXISTS $Database" | Out-Null
        } catch {
            if ([string]::IsNullOrWhiteSpace($errorMessage)) {
                $errorMessage = "cleanup failed: $($_.Exception.Message)"
            }
            $success = $false
        }
    }
}

$result = [ordered]@{
    generatedAt = (Get-Date).ToString("o")
    success = $success
    dryRun = [bool]$DryRun
    clickHouseUrl = $ClickHouseUrl
    database = $Database
    error = $errorMessage
    probes = $results
}

$result | ConvertTo-Json -Depth 10 | Out-File -FilePath $jsonPath -Encoding utf8

$lines = @()
$lines += "# Replay Idempotence Drill Report ($timestamp)"
$lines += ""
$lines += "- Success: $success"
$lines += "- DryRun: $([bool]$DryRun)"
$lines += "- ClickHouse: $ClickHouseUrl"
$lines += "- Database: $Database"
if ($errorMessage) {
    $lines += "- Error: $errorMessage"
}
$lines += ""
$lines += "| Probe | Success | Expected | Actual |"
$lines += "| --- | --- | --- | --- |"
foreach ($probe in $results) {
    $lines += "| $($probe.name) | $($probe.success) | $($probe.expectedValue) | $($probe.actualValue) |"
}
$lines += ""
$lines += "## Raw Files"
$lines += "- json: $jsonPath"

$lines -join [Environment]::NewLine | Out-File -FilePath $mdPath -Encoding utf8

Write-Host "[replay] report generated:"
Write-Host "  $jsonPath"
Write-Host "  $mdPath"

if (-not $success) {
    exit 1
}
