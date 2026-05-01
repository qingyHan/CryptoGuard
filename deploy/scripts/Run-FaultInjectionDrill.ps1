param(
    [string]$ApiBaseUrl = "http://localhost:18080",
    [string]$OutputDir = "document/other",
    [string[]]$Scenarios = @("KafkaBrokerRestart", "ClickHouseWriteJitterPause", "RedisDisconnectRestart"),
    [int]$FaultDurationSec = 15,
    [int]$RecoveryTimeoutSec = 180,
    [int]$PollIntervalSec = 3,
    [int]$HttpTimeoutSec = 5,
    [string]$AuthToken = "",
    [string]$AuthUsername = "",
    [string]$AuthPassword = "",
    [string]$DotEnvPath = ""
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$repoRoot = Resolve-Path (Join-Path $PSScriptRoot "..\..")
if ([string]::IsNullOrWhiteSpace($DotEnvPath)) {
    $DotEnvPath = Join-Path $repoRoot ".env"
}

$script:FaultDrillHeaders = @{}

if (-not (Test-Path $OutputDir)) {
    New-Item -ItemType Directory -Path $OutputDir -Force | Out-Null
}

$timestamp = Get-Date -Format "yyyyMMdd-HHmmss"
$jsonPath = Join-Path $OutputDir "fault-drill-result-$timestamp.json"
$mdPath = Join-Path $OutputDir "fault-drill-report-$timestamp.md"

function Invoke-Api {
    param([string]$Path)
    $url = "$ApiBaseUrl$Path"
    try {
        Ensure-FaultDrillAuth
        if ($script:FaultDrillHeaders.Count -gt 0) {
            $resp = Invoke-RestMethod -Uri $url -TimeoutSec $HttpTimeoutSec -Headers $script:FaultDrillHeaders
        } else {
            $resp = Invoke-RestMethod -Uri $url -TimeoutSec $HttpTimeoutSec
        }
        if ($null -ne $resp -and $null -ne $resp.PSObject.Properties["data"]) {
            return $resp.data
        }
        return $resp
    } catch {
        return @{
            error = $_.Exception.Message
            url = $url
        }
    }
}

function Get-DotEnvValue {
    param(
        [string]$Path,
        [string]$Key
    )
    if ([string]::IsNullOrWhiteSpace($Path) -or -not (Test-Path $Path)) {
        return $null
    }
    foreach ($line in Get-Content -Path $Path) {
        $trimmed = "$line".Trim()
        if ([string]::IsNullOrWhiteSpace($trimmed) -or $trimmed.StartsWith("#")) {
            continue
        }
        $separator = $trimmed.IndexOf("=")
        if ($separator -lt 1) {
            continue
        }
        $name = $trimmed.Substring(0, $separator).Trim()
        if ($name -ne $Key) {
            continue
        }
        $value = $trimmed.Substring($separator + 1).Trim()
        if ($value.Length -ge 2) {
            if (($value.StartsWith('"') -and $value.EndsWith('"')) -or ($value.StartsWith("'") -and $value.EndsWith("'"))) {
                $value = $value.Substring(1, $value.Length - 2)
            }
        }
        return $value
    }
    return $null
}

function Resolve-FaultDrillAuthValue {
    param(
        [AllowNull()]$Primary,
        [string]$EnvName,
        [string]$DotEnvKey,
        [string]$Fallback = ""
    )
    if (-not [string]::IsNullOrWhiteSpace("$Primary")) {
        return "$Primary"
    }
    $envValue = [Environment]::GetEnvironmentVariable($EnvName)
    if (-not [string]::IsNullOrWhiteSpace($envValue)) {
        return $envValue
    }
    $dotEnvValue = Get-DotEnvValue -Path $DotEnvPath -Key $DotEnvKey
    if (-not [string]::IsNullOrWhiteSpace($dotEnvValue)) {
        return $dotEnvValue
    }
    return $Fallback
}

function Ensure-FaultDrillAuth {
    if ($script:FaultDrillHeaders.Count -gt 0) {
        return
    }

    $resolvedToken = Resolve-FaultDrillAuthValue -Primary $AuthToken -EnvName "FAULT_DRILL_AUTH_TOKEN" -DotEnvKey "FAULT_DRILL_AUTH_TOKEN"
    if (-not [string]::IsNullOrWhiteSpace($resolvedToken)) {
        $script:FaultDrillHeaders = @{ Authorization = "Bearer $resolvedToken" }
        return
    }

    $resolvedUsername = Resolve-FaultDrillAuthValue `
        -Primary $AuthUsername `
        -EnvName "APP_CONFIG_BOOTSTRAP_ADMIN_USERNAME" `
        -DotEnvKey "APP_CONFIG_BOOTSTRAP_ADMIN_USERNAME" `
        -Fallback "admin"
    $resolvedPassword = Resolve-FaultDrillAuthValue `
        -Primary $AuthPassword `
        -EnvName "APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD" `
        -DotEnvKey "APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD"
    if ([string]::IsNullOrWhiteSpace($resolvedPassword)) {
        return
    }

    $loginBody = @{
        username = $resolvedUsername
        password = $resolvedPassword
    } | ConvertTo-Json
    $loginUri = "$ApiBaseUrl/api/v2/auth/login"
    $response = Invoke-RestMethod `
        -Method Post `
        -Uri $loginUri `
        -TimeoutSec $HttpTimeoutSec `
        -ContentType "application/json" `
        -Body $loginBody
    $payload = if ($null -ne $response -and $null -ne $response.PSObject.Properties["data"]) {
        $response.data
    } else {
        $response
    }
    if ($null -ne $payload -and $null -ne $payload.PSObject.Properties["accessToken"]) {
        $script:FaultDrillHeaders = @{ Authorization = "Bearer $($payload.accessToken)" }
    }
}

function Get-StatusValue {
    param([AllowNull()]$Object)
    if ($null -eq $Object) {
        return "UNKNOWN"
    }
    if ($Object -is [System.Collections.IDictionary] -and $Object.Contains("status")) {
        return [string]$Object["status"]
    }
    $prop = $Object.PSObject.Properties["status"]
    if ($null -eq $prop) {
        return "UNKNOWN"
    }
    return [string]$prop.Value
}

function Invoke-Docker {
    param([string[]]$CommandArgs)
    $raw = & docker @CommandArgs 2>&1
    return @{
        exitCode = $LASTEXITCODE
        output = ($raw -join [Environment]::NewLine)
    }
}

function Get-DockerState {
    param([string]$Container)
    $probe = Invoke-Docker -CommandArgs @(
        "inspect",
        "--format",
        "{{.State.Running}}|{{.State.Paused}}|{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}",
        $Container
    )
    if ($probe.exitCode -ne 0) {
        return @{
            container = $Container
            running = $false
            paused = $false
            health = "unknown"
            error = $probe.output
        }
    }
    $parts = ($probe.output -split "\|")
    if ($parts.Length -lt 3) {
        return @{
            container = $Container
            running = $false
            paused = $false
            health = "unknown"
            error = "inspect format parse failed"
        }
    }
    return @{
        container = $Container
        running = $parts[0].Trim().ToLowerInvariant() -eq "true"
        paused = $parts[1].Trim().ToLowerInvariant() -eq "true"
        health = $parts[2].Trim()
    }
}

function Get-Snapshot {
    return @{
        time = (Get-Date).ToString("o")
        pipeline = Invoke-Api -Path "/api/v2/monitor/pipeline"
        kafka = Invoke-Api -Path "/api/monitor/kafka/stats"
        clickhouse = Invoke-Api -Path "/api/monitor/clickhouse/stats"
        redis = Invoke-Api -Path "/api/monitor/redis/stats"
    }
}

function Wait-Until {
    param(
        [scriptblock]$Condition,
        [int]$TimeoutSec,
        [int]$IntervalSec
    )
    $startedAt = Get-Date
    $attempts = 0
    $lastError = $null
    while (((Get-Date) - $startedAt).TotalSeconds -lt $TimeoutSec) {
        $attempts++
        try {
            if (& $Condition) {
                return @{
                    success = $true
                    attempts = $attempts
                    elapsedSec = [Math]::Round(((Get-Date) - $startedAt).TotalSeconds, 2)
                    lastError = $null
                }
            }
        } catch {
            $lastError = $_.Exception.Message
        }
        Start-Sleep -Seconds $IntervalSec
    }
    return @{
        success = $false
        attempts = $attempts
        elapsedSec = [Math]::Round(((Get-Date) - $startedAt).TotalSeconds, 2)
        lastError = $lastError
    }
}

function Run-Scenario {
    param(
        [string]$Name,
        [string]$TargetComponent,
        [scriptblock]$InjectAction,
        [scriptblock]$RecoverAction,
        [scriptblock]$RecoveryProbe
    )

    Write-Host "[fault] scenario=$Name target=$TargetComponent inject"
    $pre = Get-Snapshot
    $injectAt = Get-Date
    $injectError = $null
    try {
        & $InjectAction
    } catch {
        $injectError = $_.Exception.Message
    }

    Start-Sleep -Seconds $FaultDurationSec
    $during = Get-Snapshot

    Write-Host "[fault] scenario=$Name recover"
    $recoverStart = Get-Date
    $recoverError = $null
    try {
        & $RecoverAction
    } catch {
        $recoverError = $_.Exception.Message
    }

    $waitResult = Wait-Until -Condition $RecoveryProbe -TimeoutSec $RecoveryTimeoutSec -IntervalSec $PollIntervalSec
    $recoverEnd = Get-Date
    $post = Get-Snapshot

    $pipelinePre = Get-StatusValue -Object $pre.pipeline
    $pipelineDuring = Get-StatusValue -Object $during.pipeline
    $pipelinePost = Get-StatusValue -Object $post.pipeline

    $componentPre = switch ($TargetComponent) {
        "kafka" { Get-StatusValue -Object $pre.kafka }
        "clickhouse" { Get-StatusValue -Object $pre.clickhouse }
        "redis" { Get-StatusValue -Object $pre.redis }
        default { "UNKNOWN" }
    }
    $componentDuring = switch ($TargetComponent) {
        "kafka" { Get-StatusValue -Object $during.kafka }
        "clickhouse" { Get-StatusValue -Object $during.clickhouse }
        "redis" { Get-StatusValue -Object $during.redis }
        default { "UNKNOWN" }
    }
    $componentPost = switch ($TargetComponent) {
        "kafka" { Get-StatusValue -Object $post.kafka }
        "clickhouse" { Get-StatusValue -Object $post.clickhouse }
        "redis" { Get-StatusValue -Object $post.redis }
        default { "UNKNOWN" }
    }

    return @{
        name = $Name
        targetComponent = $TargetComponent
        injectAt = $injectAt.ToString("o")
        recoverStart = $recoverStart.ToString("o")
        recoverEnd = $recoverEnd.ToString("o")
        injectError = $injectError
        recoverError = $recoverError
        recovered = $waitResult.success
        recoveryElapsedSec = $waitResult.elapsedSec
        recoveryAttempts = $waitResult.attempts
        recoveryLastError = $waitResult.lastError
        preSnapshot = $pre
        duringSnapshot = $during
        postSnapshot = $post
        preComponentStatus = $componentPre
        duringComponentStatus = $componentDuring
        postComponentStatus = $componentPost
        prePipelineStatus = $pipelinePre
        duringPipelineStatus = $pipelineDuring
        postPipelineStatus = $pipelinePost
    }
}

function Test-KafkaRecovered {
    $state = Get-DockerState -Container "crypto-kafka"
    if (-not $state.running) {
        return $false
    }
    $probe = Invoke-Docker -CommandArgs @(
        "exec",
        "crypto-kafka",
        "bash",
        "-lc",
        "kafka-broker-api-versions --bootstrap-server localhost:9092 >/dev/null 2>&1"
    )
    if ($probe.exitCode -ne 0) {
        return $false
    }
    $kafkaStats = Invoke-Api -Path "/api/monitor/kafka/stats"
    return (Get-StatusValue -Object $kafkaStats) -eq "RUNNING"
}

function Test-PipelineRecovered {
    $pipeline = Invoke-Api -Path "/api/v2/monitor/pipeline"
    return (Get-StatusValue -Object $pipeline) -eq "HEALTHY"
}

function Test-ClickHouseRecovered {
    $state = Get-DockerState -Container "crypto-clickhouse"
    if (-not $state.running -or $state.paused) {
        return $false
    }
    try {
        $clickHouseHttpPort = if ($env:CLICKHOUSE_HTTP_HOST_PORT) { $env:CLICKHOUSE_HTTP_HOST_PORT } else { "18123" }
        Invoke-RestMethod -Uri "http://localhost:$clickHouseHttpPort/ping" -TimeoutSec 8 | Out-Null
    } catch {
        return $false
    }
    $stats = Invoke-Api -Path "/api/monitor/clickhouse/stats"
    $status = Get-StatusValue -Object $stats
    return $status -eq "RUNNING" -or $status -eq "STARTING" -or $status -eq "UNKNOWN"
}

function Test-RedisRecovered {
    $state = Get-DockerState -Container "crypto-redis"
    if (-not $state.running) {
        return $false
    }
    $pong = Invoke-Docker -CommandArgs @("exec", "crypto-redis", "redis-cli", "ping")
    if ($pong.exitCode -ne 0 -or $pong.output -notmatch "PONG") {
        return $false
    }
    $stats = Invoke-Api -Path "/api/monitor/redis/stats"
    return (Get-StatusValue -Object $stats) -eq "RUNNING"
}

$scenarioResults = @()

if ($Scenarios -contains "KafkaBrokerRestart") {
    $scenarioResults += Run-Scenario `
        -Name "KafkaBrokerRestart" `
        -TargetComponent "kafka" `
        -InjectAction {
            $stop = Invoke-Docker -CommandArgs @("stop", "crypto-kafka")
            if ($stop.exitCode -ne 0) {
                throw "stop kafka failed: $($stop.output)"
            }
        } `
        -RecoverAction {
            $start = Invoke-Docker -CommandArgs @("start", "crypto-kafka")
            if ($start.exitCode -ne 0) {
                throw "start kafka failed: $($start.output)"
            }
        } `
        -RecoveryProbe {
            (Test-KafkaRecovered) -and (Test-PipelineRecovered)
        }
    Start-Sleep -Seconds 5
}

if ($Scenarios -contains "ClickHouseWriteJitterPause") {
    $scenarioResults += Run-Scenario `
        -Name "ClickHouseWriteJitterPause" `
        -TargetComponent "clickhouse" `
        -InjectAction {
            $pause = Invoke-Docker -CommandArgs @("pause", "crypto-clickhouse")
            if ($pause.exitCode -ne 0) {
                throw "pause clickhouse failed: $($pause.output)"
            }
        } `
        -RecoverAction {
            $unpause = Invoke-Docker -CommandArgs @("unpause", "crypto-clickhouse")
            if ($unpause.exitCode -ne 0) {
                throw "unpause clickhouse failed: $($unpause.output)"
            }
        } `
        -RecoveryProbe {
            (Test-ClickHouseRecovered) -and (Test-PipelineRecovered)
        }
    Start-Sleep -Seconds 5
}

if ($Scenarios -contains "RedisDisconnectRestart") {
    $scenarioResults += Run-Scenario `
        -Name "RedisDisconnectRestart" `
        -TargetComponent "redis" `
        -InjectAction {
            $stop = Invoke-Docker -CommandArgs @("stop", "crypto-redis")
            if ($stop.exitCode -ne 0) {
                throw "stop redis failed: $($stop.output)"
            }
        } `
        -RecoverAction {
            $start = Invoke-Docker -CommandArgs @("start", "crypto-redis")
            if ($start.exitCode -ne 0) {
                throw "start redis failed: $($start.output)"
            }
        } `
        -RecoveryProbe {
            (Test-RedisRecovered) -and (Test-PipelineRecovered)
        }
}

$finalSnapshot = Get-Snapshot

$result = @{
    generatedAt = (Get-Date).ToString("o")
    faultDurationSec = $FaultDurationSec
    recoveryTimeoutSec = $RecoveryTimeoutSec
    pollIntervalSec = $PollIntervalSec
    apiBaseUrl = $ApiBaseUrl
    scenarios = $scenarioResults
    finalSnapshot = $finalSnapshot
}

$result | ConvertTo-Json -Depth 20 | Out-File -FilePath $jsonPath -Encoding utf8

$lines = @()
$lines += "# Fault Injection Drill Report ($timestamp)"
$lines += ""
$lines += "- API base: $ApiBaseUrl"
$lines += "- Fault duration per scenario: $FaultDurationSec sec"
$lines += "- Recovery timeout: $RecoveryTimeoutSec sec"
$lines += ""
$lines += "| Scenario | Target | Pre Status | During Status | Post Status | Recovered | Recovery Sec | Pipeline Post |"
$lines += "| --- | --- | --- | --- | --- | --- | --- | --- |"
foreach ($item in $scenarioResults) {
    $lines += "| $($item.name) | $($item.targetComponent) | $($item.preComponentStatus) | $($item.duringComponentStatus) | $($item.postComponentStatus) | $($item.recovered) | $($item.recoveryElapsedSec) | $($item.postPipelineStatus) |"
}
$lines += ""
$lines += "## Scenario Details"
foreach ($item in $scenarioResults) {
    $lines += ""
    $lines += "### $($item.name)"
    $lines += "- target: $($item.targetComponent)"
    $lines += "- injectError: $($item.injectError)"
    $lines += "- recoverError: $($item.recoverError)"
    $lines += "- recovered: $($item.recovered)"
    $lines += "- recoveryElapsedSec: $($item.recoveryElapsedSec)"
    $lines += "- component status pre/during/post: $($item.preComponentStatus) / $($item.duringComponentStatus) / $($item.postComponentStatus)"
    $lines += "- pipeline status pre/during/post: $($item.prePipelineStatus) / $($item.duringPipelineStatus) / $($item.postPipelineStatus)"
}
$lines += ""
$lines += "## Raw Files"
$lines += "- json: $jsonPath"

$lines -join [Environment]::NewLine | Out-File -FilePath $mdPath -Encoding utf8

Write-Host "[fault] report generated:"
Write-Host "  $jsonPath"
Write-Host "  $mdPath"
