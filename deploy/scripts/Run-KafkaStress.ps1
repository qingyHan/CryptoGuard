param(
    [int[]]$Rates = @(5000, 20000),
    [int]$DurationSec = 20,
    [string]$Topic = "crypto-trades-stress",
    [int]$RecordSize = 128,
    [string]$OutputDir = "deploy/reports",
    [double]$TimeoutFactor = 3.0,
    [string]$ApiBaseUrl = "http://localhost:18080",
    [string]$AuthToken = $env:KAFKA_STRESS_AUTH_TOKEN
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

if ([string]::IsNullOrWhiteSpace($AuthToken)) {
    throw "Kafka stress monitoring requires -AuthToken or KAFKA_STRESS_AUTH_TOKEN. Refusing to produce an unauthenticated report."
}

$script:KafkaStressHeaders = @{ Authorization = "Bearer $AuthToken" }

if (-not (Test-Path $OutputDir)) {
    New-Item -ItemType Directory -Path $OutputDir -Force | Out-Null
}

if ($Topic -eq "crypto-trades") {
    Write-Warning "Using production topic 'crypto-trades' will inject non-JSON payload and may disturb Flink jobs."
}

$timestamp = Get-Date -Format "yyyyMMdd-HHmmss"
$jsonPath = Join-Path $OutputDir "stress-test-result-$timestamp.json"
$mdPath = Join-Path $OutputDir "stress-test-report-$timestamp.md"

function Invoke-ApiData {
    param([string]$Path)
    $url = "$ApiBaseUrl$Path"
    try {
        $resp = Invoke-RestMethod -Uri $url -TimeoutSec 20 -Headers $script:KafkaStressHeaders
        if ($null -eq $resp -or $null -eq $resp.PSObject.Properties["data"]) {
            throw "API response is missing the data envelope"
        }
        return $resp.data
    } catch {
        throw "Monitoring request failed: $url :: $($_.Exception.Message)"
    }
}

function Get-Snapshot {
    return @{
        time = (Get-Date).ToString("o")
        latency = Invoke-ApiData -Path "/api/monitor/latency"
        dq = Invoke-ApiData -Path "/api/monitor/dq"
        pipeline = Invoke-ApiData -Path "/api/monitor/pipeline"
    }
}

function Get-DockerStatsSnapshot {
    $containers = @(
        "crypto-kafka",
        "crypto-api",
        "crypto-collector",
        "crypto-flink-jobmanager",
        "crypto-flink-taskmanager"
    )
    $format = "{{.Container}}|{{.CPUPerc}}|{{.MemUsage}}|{{.NetIO}}|{{.BlockIO}}"
    $lines = & docker stats --no-stream --format $format @containers
    $stats = @()
    foreach ($line in $lines) {
        $parts = $line -split "\|"
        if ($parts.Length -lt 5) {
            continue
        }
        $stats += @{
            container = $parts[0]
            cpu = $parts[1]
            memory = $parts[2]
            netIo = $parts[3]
            blockIo = $parts[4]
        }
    }
    return $stats
}

function Parse-PerfLine {
    param([string]$Line)
    $fullPattern = '(?<sent>\d+)\s+records sent,\s+(?<rps>[\d.]+)\s+records/sec\s+\((?<mbps>[\d.]+)\s+MB/sec\),\s+(?<latAvg>[\d.NaN]+)\s+ms avg latency,\s+(?<latMax>[\d.]+)\s+ms max latency,\s+(?<p50>[\d.]+)\s+ms 50th,\s+(?<p95>[\d.]+)\s+ms 95th,\s+(?<p99>[\d.]+)\s+ms 99th,\s+(?<p999>[\d.]+)\s+ms 99.9th\.?'
    $briefPattern = '(?<sent>\d+)\s+records sent,\s+(?<rps>[\d.]+)\s+records/sec\s+\((?<mbps>[\d.]+)\s+MB/sec\),\s+(?<latAvg>[\d.NaN]+)\s+ms avg latency,\s+(?<latMax>[\d.]+)\s+ms max latency\.?'

    $match = [regex]::Match($Line, $fullPattern)
    if ($match.Success) {
        return @{
            sent = [long]$match.Groups["sent"].Value
            recordsPerSec = [double]$match.Groups["rps"].Value
            mbPerSec = [double]$match.Groups["mbps"].Value
            latencyAvgMs = [double]$match.Groups["latAvg"].Value
            latencyMaxMs = [double]$match.Groups["latMax"].Value
            latencyP50Ms = [double]$match.Groups["p50"].Value
            latencyP95Ms = [double]$match.Groups["p95"].Value
            latencyP99Ms = [double]$match.Groups["p99"].Value
            latencyP999Ms = [double]$match.Groups["p999"].Value
        }
    }

    $match = [regex]::Match($Line, $briefPattern)
    if (-not $match.Success) {
        return $null
    }
    return @{
        sent = [long]$match.Groups["sent"].Value
        recordsPerSec = [double]$match.Groups["rps"].Value
        mbPerSec = [double]$match.Groups["mbps"].Value
        latencyAvgMs = [double]$match.Groups["latAvg"].Value
        latencyMaxMs = [double]$match.Groups["latMax"].Value
        latencyP50Ms = $null
        latencyP95Ms = $null
        latencyP99Ms = $null
        latencyP999Ms = $null
    }
}

function Format-NullableNumber {
    param(
        [AllowNull()]$Value,
        [int]$Digits = 2
    )
    if ($null -eq $Value) {
        return "-"
    }
    return [Math]::Round([double]$Value, $Digits)
}

function Get-NestedValue {
    param(
        [AllowNull()]$Object,
        [string[]]$Path
    )
    $current = $Object
    foreach ($segment in $Path) {
        if ($null -eq $current) {
            return $null
        }
        if ($current -is [System.Collections.IDictionary]) {
            if (-not $current.Contains($segment)) {
                return $null
            }
            $current = $current[$segment]
            continue
        }
        try {
            $prop = $current.PSObject.Properties[$segment]
            if ($null -eq $prop) {
                return $null
            }
            $current = $prop.Value
        } catch {
            return $null
        }
    }
    return $current
}

function To-NullableDouble {
    param([AllowNull()]$Value)
    if ($null -eq $Value) {
        return $null
    }
    try {
        return [double]$Value
    } catch {
        return $null
    }
}

$results = @()

foreach ($rate in $Rates) {
    $expectedRecords = [long]([Math]::Max($rate * $DurationSec, 1))
    $numRecords = [Math]::Max($expectedRecords, 10000)
    $timeoutSec = [Math]::Max([int][Math]::Ceiling($DurationSec * $TimeoutFactor), 30)
    $pre = Get-Snapshot
    $startedAt = Get-Date

    $perfInner = @(
        "kafka-producer-perf-test"
        "--topic", $Topic
        "--num-records", $numRecords
        "--record-size", $RecordSize
        "--throughput", $rate
        "--producer-props",
        "bootstrap.servers=kafka:29092",
        "acks=1",
        "linger.ms=0",
        "batch.size=32768",
        "request.timeout.ms=30000",
        "delivery.timeout.ms=120000"
    ) -join " "
    $perfCmd = "timeout ${timeoutSec}s $perfInner || true"

    Write-Host "[stress] running rate=$rate duration=${DurationSec}s timeout=${timeoutSec}s records=$numRecords"
    $prevErrorActionPreference = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $perfOutput = & docker exec crypto-kafka bash -lc $perfCmd 2>&1
    $ErrorActionPreference = $prevErrorActionPreference

    $endedAt = Get-Date
    $post = Get-Snapshot
    $dockerStats = Get-DockerStatsSnapshot

    $perfLine = ($perfOutput | Select-String -Pattern "records sent" | Select-Object -Last 1).Line
    $parsed = Parse-PerfLine -Line $perfLine
    $actualSent = if ($null -ne $parsed) { [long]$parsed.sent } else { 0L }
    $lossRate = if ($expectedRecords -gt 0) {
        [Math]::Max(($expectedRecords - $actualSent) / [double]$expectedRecords, 0.0)
    } else {
        0.0
    }
    $achievePercent = if ($rate -gt 0 -and $null -ne $parsed) {
        ($parsed.recordsPerSec / [double]$rate) * 100.0
    } else {
        0.0
    }
    $lagBefore = To-NullableDouble -Value (Get-NestedValue -Object $pre -Path @("pipeline", "kafka", "lag"))
    $lagAfter = To-NullableDouble -Value (Get-NestedValue -Object $post -Path @("pipeline", "kafka", "lag"))
    $lagDelta = if ($null -ne $lagBefore -and $null -ne $lagAfter) { $lagAfter - $lagBefore } else { $null }

    $result = @{
        targetRate = $rate
        durationSec = $DurationSec
        numRecords = $numRecords
        expectedRecords = $expectedRecords
        startedAt = $startedAt.ToString("o")
        endedAt = $endedAt.ToString("o")
        elapsedSec = [Math]::Round(($endedAt - $startedAt).TotalSeconds, 2)
        perfLine = $perfLine
        perf = $parsed
        lossRate = [Math]::Round($lossRate, 6)
        achievePercent = [Math]::Round($achievePercent, 2)
        lagBefore = $lagBefore
        lagAfter = $lagAfter
        lagDelta = $lagDelta
        preSnapshot = $pre
        postSnapshot = $post
        dockerStats = $dockerStats
        outputTail = ($perfOutput | Select-Object -Last 5)
    }
    $results += $result

    Start-Sleep -Seconds 5
}

$report = @{
    generatedAt = (Get-Date).ToString("o")
    host = $env:COMPUTERNAME
    topic = $Topic
    recordSize = $RecordSize
    rates = $Rates
    results = $results
}

$report | ConvertTo-Json -Depth 20 | Out-File -FilePath $jsonPath -Encoding utf8

$lines = @()
$lines += "# Kafka Stress Test Report ($timestamp)"
$lines += ""
$lines += "- Topic: $Topic"
$lines += "- Record size: $RecordSize bytes"
$lines += "- Duration per scenario: $DurationSec sec"
$lines += ""
$lines += "| Target RPS | Actual RPS | Achieve % | Loss % | Lag Delta | MB/s | P95 (ms) | P99 (ms) | Max (ms) |"
$lines += "| --- | --- | --- | --- | --- | --- | --- | --- | --- |"
foreach ($item in $results) {
    if ($null -eq $item.perf) {
        $lines += "| $($item.targetRate) | parse-failed | - | - | - | - | - | - | - |"
        continue
    }
    $lossPct = [Math]::Round(([double]$item.lossRate) * 100.0, 3)
    $lines += "| $($item.targetRate) | $(Format-NullableNumber -Value $item.perf.recordsPerSec) | $(Format-NullableNumber -Value $item.achievePercent) | $lossPct | $(Format-NullableNumber -Value $item.lagDelta) | $(Format-NullableNumber -Value $item.perf.mbPerSec) | $(Format-NullableNumber -Value $item.perf.latencyP95Ms) | $(Format-NullableNumber -Value $item.perf.latencyP99Ms) | $(Format-NullableNumber -Value $item.perf.latencyMaxMs) |"
}
$lines += ""
$lines += "## Snapshots"
foreach ($item in $results) {
    $lines += ""
    $lines += "### Scenario $($item.targetRate) rps"
    $lines += "- elapsed: $($item.elapsedSec)s"
    $lines += "- perf: $($item.perfLine)"
    $lines += "- expectedRecords: $($item.expectedRecords), sent: $($item.perf.sent), lossRate: $([Math]::Round(([double]$item.lossRate)*100.0,3))%"
    $lines += "- lag before/after/delta: $($item.lagBefore) / $($item.lagAfter) / $($item.lagDelta)"
    $lines += "- pre pipeline status: $($item.preSnapshot.pipeline.status)"
    $lines += "- post pipeline status: $($item.postSnapshot.pipeline.status)"
}
$lines += ""
$lines += "## Raw Files"
$lines += "- json: $jsonPath"

$lines -join [Environment]::NewLine | Out-File -FilePath $mdPath -Encoding utf8

Write-Host "[stress] report generated:"
Write-Host "  $jsonPath"
Write-Host "  $mdPath"
