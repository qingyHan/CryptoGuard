param(
    [string]$ApiBaseUrl = "http://localhost:18080",
    [string]$OutputDir = "deploy/reports",
    [int]$HttpTimeoutSec = 15,
    [int]$ApiRetryCount = 2,
    [int]$ApiRetryDelaySec = 2,
    [int]$GateRetryCount = 3,
    [int]$GateRetryDelaySec = 5,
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

$script:RuntimeGateHeaders = @{}

if (-not (Test-Path $OutputDir)) {
    New-Item -ItemType Directory -Path $OutputDir -Force | Out-Null
}

$timestamp = Get-Date -Format "yyyyMMdd-HHmmss"
$jsonPath = Join-Path $OutputDir "runtime-gate-result-$timestamp.json"
$mdPath = Join-Path $OutputDir "runtime-gate-report-$timestamp.md"

function Invoke-ApiData {
    param([string]$Path)
    $url = "$ApiBaseUrl$Path"
    $lastError = $null
    for ($attempt = 1; $attempt -le $ApiRetryCount; $attempt++) {
        try {
            Ensure-RuntimeGateAuth
            if ($script:RuntimeGateHeaders.Count -gt 0) {
                $resp = Invoke-RestMethod -Uri $url -TimeoutSec $HttpTimeoutSec -Headers $script:RuntimeGateHeaders
            } else {
                $resp = Invoke-RestMethod -Uri $url -TimeoutSec $HttpTimeoutSec
            }
            if ($null -ne $resp -and $null -ne $resp.PSObject.Properties["data"]) {
                return $resp.data
            }
            return $resp
        } catch {
            $lastError = $_.Exception.Message
            if ($attempt -lt $ApiRetryCount) {
                Start-Sleep -Seconds $ApiRetryDelaySec
            }
        }
    }
    throw "request failed after $ApiRetryCount attempts: $url :: $lastError"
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

function Resolve-RuntimeGateAuthValue {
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

function Ensure-RuntimeGateAuth {
    if ($script:RuntimeGateHeaders.Count -gt 0) {
        return
    }

    $resolvedToken = Resolve-RuntimeGateAuthValue -Primary $AuthToken -EnvName "RUNTIME_GATE_AUTH_TOKEN" -DotEnvKey "RUNTIME_GATE_AUTH_TOKEN"
    if (-not [string]::IsNullOrWhiteSpace($resolvedToken)) {
        $script:RuntimeGateHeaders = @{ Authorization = "Bearer $resolvedToken" }
        return
    }

    $resolvedUsername = Resolve-RuntimeGateAuthValue `
        -Primary $AuthUsername `
        -EnvName "APP_CONFIG_BOOTSTRAP_ADMIN_USERNAME" `
        -DotEnvKey "APP_CONFIG_BOOTSTRAP_ADMIN_USERNAME" `
        -Fallback "admin"
    $resolvedPassword = Resolve-RuntimeGateAuthValue `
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
    $loginUri = "$ApiBaseUrl/api/auth/login"
    $lastError = $null

    for ($attempt = 1; $attempt -le $ApiRetryCount; $attempt++) {
        try {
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
            $accessToken = if ($null -ne $payload -and $null -ne $payload.PSObject.Properties["accessToken"]) {
                "$($payload.accessToken)"
            } else {
                ""
            }
            if (-not [string]::IsNullOrWhiteSpace($accessToken)) {
                $script:RuntimeGateHeaders = @{ Authorization = "Bearer $accessToken" }
                return
            }
            $lastError = "login response missing accessToken"
        } catch {
            $lastError = $_.Exception.Message
            if ($attempt -lt $ApiRetryCount) {
                Start-Sleep -Seconds $ApiRetryDelaySec
            }
        }
    }

    throw "runtime gate auth failed after $ApiRetryCount attempts: $loginUri :: $lastError"
}

function To-Bool {
    param([AllowNull()]$Value)
    if ($null -eq $Value) {
        return $false
    }
    if ($Value -is [bool]) {
        return $Value
    }
    try {
        return [System.Convert]::ToBoolean($Value)
    } catch {
        return $false
    }
}

function Has-Property {
    param(
        [AllowNull()]$Object,
        [string]$Name
    )
    return $null -ne $Object -and $null -ne $Object.PSObject.Properties[$Name]
}

function Test-ReleaseGateResult {
    param([AllowNull()]$ReleaseGate)

    $reasons = New-Object System.Collections.Generic.List[string]
    if (-not (Has-Property -Object $ReleaseGate -Name "ready")) {
        $reasons.Add("releaseGate.ready missing") | Out-Null
    }
    if (-not (Has-Property -Object $ReleaseGate -Name "freshness")) {
        $reasons.Add("releaseGate.freshness missing") | Out-Null
    } elseif (-not (Has-Property -Object $ReleaseGate.freshness -Name "tables")) {
        $reasons.Add("releaseGate.freshness.tables missing") | Out-Null
    }
    if (-not (Has-Property -Object $ReleaseGate -Name "collectorIngress")) {
        $reasons.Add("releaseGate.collectorIngress missing") | Out-Null
    }
    if (-not (Has-Property -Object $ReleaseGate -Name "websocketTransport")) {
        $reasons.Add("releaseGate.websocketTransport missing") | Out-Null
    }
    if (-not (Has-Property -Object $ReleaseGate -Name "flinkCheckpoint")) {
        $reasons.Add("releaseGate.flinkCheckpoint missing") | Out-Null
    }
    if (-not (Has-Property -Object $ReleaseGate -Name "kafkaTopicContract")) {
        $reasons.Add("releaseGate.kafkaTopicContract missing") | Out-Null
    } elseif (-not (To-Bool -Value $ReleaseGate.kafkaTopicContract.ready)) {
        $status = if (Has-Property -Object $ReleaseGate.kafkaTopicContract -Name "status") { $ReleaseGate.kafkaTopicContract.status } else { "UNKNOWN" }
        $reasons.Add("releaseGate.kafkaTopicContract not ready: $status") | Out-Null
    }
    if (-not (Has-Property -Object $ReleaseGate -Name "storageIdempotence")) {
        $reasons.Add("releaseGate.storageIdempotence missing") | Out-Null
    } elseif (-not (To-Bool -Value $ReleaseGate.storageIdempotence.ready)) {
        $status = if (Has-Property -Object $ReleaseGate.storageIdempotence -Name "status") { $ReleaseGate.storageIdempotence.status } else { "UNKNOWN" }
        $reasons.Add("releaseGate.storageIdempotence not ready: $status") | Out-Null
    }
    if (-not (Has-Property -Object $ReleaseGate -Name "modelRegistry")) {
        $reasons.Add("releaseGate.modelRegistry missing") | Out-Null
    } elseif (-not (To-Bool -Value $ReleaseGate.modelRegistry.ready)) {
        $status = if (Has-Property -Object $ReleaseGate.modelRegistry -Name "status") { $ReleaseGate.modelRegistry.status } else { "UNKNOWN" }
        $reasons.Add("releaseGate.modelRegistry not ready: $status") | Out-Null
    }
    if (-not (Has-Property -Object $ReleaseGate -Name "schedulerCoordinator")) {
        $reasons.Add("releaseGate.schedulerCoordinator missing") | Out-Null
    }

    $ready = $reasons.Count -eq 0 -and (To-Bool -Value $ReleaseGate.ready)
    return [pscustomobject]@{
        Success = $ready
        Reasons = @($reasons)
    }
}

$startedAt = Get-Date
$success = $false
$errorMessage = $null
$releaseGate = $null
$pipeline = $null
$freshness = $null
$gateReasons = New-Object System.Collections.Generic.List[string]
$attempts = 0

try {
    for ($attempt = 1; $attempt -le $GateRetryCount; $attempt++) {
        $attempts = $attempt
        $gateReasons.Clear()
        try {
            $releaseGate = Invoke-ApiData -Path "/api/monitor/release-gate"
            $pipeline = Invoke-ApiData -Path "/api/monitor/pipeline"
            $freshness = Invoke-ApiData -Path "/api/monitor/freshness"

            $gateEvaluation = Test-ReleaseGateResult -ReleaseGate $releaseGate
            foreach ($reason in $gateEvaluation.Reasons) {
                $gateReasons.Add($reason) | Out-Null
            }
            $success = $gateEvaluation.Success
        } catch {
            $releaseGate = $null
            $pipeline = $null
            $freshness = $null
            $success = $false
            $gateReasons.Add($_.Exception.Message) | Out-Null
        }
        if ($success) {
            break
        }
        if ($attempt -lt $GateRetryCount) {
            Start-Sleep -Seconds $GateRetryDelaySec
        }
    }
} catch {
    $errorMessage = $_.Exception.Message
    $success = $false
}

$endedAt = Get-Date
$durationSec = [Math]::Round(($endedAt - $startedAt).TotalSeconds, 2)

$result = [ordered]@{
    generatedAt = (Get-Date).ToString("o")
    apiBaseUrl = $ApiBaseUrl
    durationSec = $durationSec
    attempts = $attempts
    success = $success
    error = $errorMessage
    gateReasons = $gateReasons
    releaseGate = $releaseGate
    pipeline = $pipeline
    freshness = $freshness
}

$result | ConvertTo-Json -Depth 12 | Out-File -FilePath $jsonPath -Encoding utf8

$lines = @()
$lines += "# Runtime Release Gate Report ($timestamp)"
$lines += ""
$lines += "- API base: $ApiBaseUrl"
$lines += "- Success: $success"
$lines += "- DurationSec: $durationSec"
$lines += "- Attempts: $attempts / $GateRetryCount"
if ($errorMessage) {
    $lines += "- Error: $errorMessage"
}
$lines += "- GateReasons: $([string]::Join(', ', @($gateReasons)))"
$lines += ""

if ($null -ne $releaseGate) {
    $lines += "## Release Gate Summary"
    $lines += "- status: $($releaseGate.status)"
    $lines += "- ready: $($releaseGate.ready)"
    $lines += "- evaluatedAt: $($releaseGate.evaluatedAt)"
    $lines += "- failures: $([string]::Join(', ', @($releaseGate.failures)))"
    $lines += ""
    $lines += "### Schema Checks"
    $lines += "| Table | Ready | Missing Columns | Legacy Columns |"
    $lines += "| --- | --- | --- | --- |"
    foreach ($entry in $releaseGate.schemaTables.PSObject.Properties) {
        $table = $entry.Name
        $check = $entry.Value
        $missing = [string]::Join(", ", @($check.missingColumns))
        $legacy = [string]::Join(", ", @($check.legacyColumns))
        $lines += "| $table | $($check.ready) | $missing | $legacy |"
    }
    $lines += ""
    $lines += "### Backtest Persistence"
    $lines += "- status: $($releaseGate.backtestPersistence.status)"
    $lines += "- ready: $($releaseGate.backtestPersistence.ready)"
    $lines += "- reason: $($releaseGate.backtestPersistence.reason)"
    $lines += ""
    $lines += "### Flink Checkpoint"
    $lines += "- status: $($releaseGate.flinkCheckpoint.status)"
    $lines += "- flinkStatus: $($releaseGate.flinkCheckpoint.flinkStatus)"
    foreach ($field in @("checkpointCount", "checkpointAgeMs")) {
        $property = $releaseGate.flinkCheckpoint.PSObject.Properties[$field]
        $value = if ($null -eq $property -or $null -eq $property.Value) { "UNKNOWN" } else { $property.Value }
        $lines += ("- {0}: {1}" -f $field, $value)
    }
    $lines += "- missingRequiredJobs: $([string]::Join(', ', @($releaseGate.flinkCheckpoint.missingRequiredJobs)))"
    $lines += "- reasons: $([string]::Join(', ', @($releaseGate.flinkCheckpoint.reasons)))"
    $lines += ""
    $lines += "### WebSocket Transport"
    $lines += "- status: $($releaseGate.websocketTransport.status)"
    $lines += "- ready: $($releaseGate.websocketTransport.ready)"
    $lines += "- httpStatus: $($releaseGate.websocketTransport.httpStatus)"
    $lines += "- sockJsAdvertised: $($releaseGate.websocketTransport.sockJsAdvertised)"
    $lines += "- reasons: $([string]::Join(', ', @($releaseGate.websocketTransport.reasons)))"
    $lines += ""
    $lines += "### Collector Ingress"
    $lines += "- status: $($releaseGate.collectorIngress.status)"
    $lines += "- ready: $($releaseGate.collectorIngress.ready)"
    $lines += "- loadSheddingEnabled: $($releaseGate.collectorIngress.loadSheddingEnabled)"
    $lines += "- loadSheddingActive: $($releaseGate.collectorIngress.loadSheddingActive)"
    $lines += "- ingressPressureMode: $($releaseGate.collectorIngress.ingressPressureMode)"
    $lines += "- totalConnections: $($releaseGate.collectorIngress.totalConnections)"
    $lines += "- ingressPressureRatio: $($releaseGate.collectorIngress.ingressPressureRatio)"
    $lines += "- throttledEvents: $($releaseGate.collectorIngress.throttledEvents)"
    $lines += "- coalescedEvents: $($releaseGate.collectorIngress.coalescedEvents)"
    $lines += "- droppedEvents: $($releaseGate.collectorIngress.droppedEvents)"
    $lines += "- reasons: $([string]::Join(', ', @($releaseGate.collectorIngress.reasons)))"
    $lines += ""
    $lines += "### Freshness Gate"
    if (Has-Property -Object $releaseGate -Name "freshness") {
        $lines += "- status: $($releaseGate.freshness.status)"
        $lines += "- ready: $($releaseGate.freshness.ready)"
        $lines += "- staleTables: $([string]::Join(', ', @($releaseGate.freshness.staleTables)))"
        $lines += "- reasons: $([string]::Join(', ', @($releaseGate.freshness.reasons)))"
        if (Has-Property -Object $releaseGate.freshness -Name "tables") {
            $lines += "| Table | Ready | Status | Lag Seconds |"
            $lines += "| --- | --- | --- | --- |"
            foreach ($entry in $releaseGate.freshness.tables.PSObject.Properties) {
                $table = $entry.Name
                $check = $entry.Value
                $lines += "| $table | $($check.ready) | $($check.status) | $($check.lagSeconds) |"
            }
        } else {
            $lines += "- details: missing releaseGate.freshness.tables"
        }
    } else {
        $lines += "- details: missing releaseGate.freshness"
    }
    $lines += ""

    $lines += "### Kafka Producer Observation Gate"
    if (Has-Property -Object $releaseGate -Name "kafkaTopics") {
        $lines += "- status: $($releaseGate.kafkaTopics.status)"
        $lines += "- ready: $($releaseGate.kafkaTopics.ready)"
        $lines += "- currentTradeSourceTopic: $($releaseGate.kafkaTopics.currentTradeSourceTopic)"
        $lines += "- missingRequiredTopics: $([string]::Join(', ', @($releaseGate.kafkaTopics.missingRequiredTopics)))"
        $lines += "- staleRequiredTopics: $([string]::Join(', ', @($releaseGate.kafkaTopics.staleRequiredTopics)))"
        $lines += "- inactiveRequiredTopics: $([string]::Join(', ', @($releaseGate.kafkaTopics.inactiveRequiredTopics)))"
        $lines += "- reasons: $([string]::Join(', ', @($releaseGate.kafkaTopics.reasons)))"
        if (Has-Property -Object $releaseGate.kafkaTopics -Name "topics") {
            $lines += "| Topic | Required | Status | Age Ms | Observation Scope | Producer |"
            $lines += "| --- | --- | --- | --- | --- | --- |"
            foreach ($entry in $releaseGate.kafkaTopics.topics.PSObject.Properties) {
                $topic = $entry.Name
                $check = $entry.Value
                $lines += "| $topic | $($check.required) | $($check.status) | $($check.lastMessageAgeMs) | $($check.observationScope) | $($check.producer) |"
            }
        }
    } else {
        $lines += "- details: missing releaseGate.kafkaTopics"
    }
    $lines += ""

    $lines += "### Model Registry Gate"
    if (Has-Property -Object $releaseGate -Name "modelRegistry") {
        $lines += "- status: $($releaseGate.modelRegistry.status)"
        $lines += "- ready: $($releaseGate.modelRegistry.ready)"
        $lines += "- featureVersion: $($releaseGate.modelRegistry.featureVersion)"
        $lines += "- featureTimeframes: $([string]::Join(', ', @($releaseGate.modelRegistry.featureTimeframes)))"
        $lines += "- reasons: $([string]::Join(', ', @($releaseGate.modelRegistry.reasons)))"
        if (Has-Property -Object $releaseGate.modelRegistry -Name "models") {
            $lines += "| Role | Model | Version | Training Window |"
            $lines += "| --- | --- | --- | --- |"
            foreach ($model in @($releaseGate.modelRegistry.models)) {
                $lines += "| $($model.role) | $($model.modelName) | $($model.modelVersion) | $($model.trainingWindow) |"
            }
        }
    } else {
        $lines += "- details: missing releaseGate.modelRegistry"
    }
    $lines += ""
}

if ($null -ne $pipeline) {
    $lines += "## Pipeline Snapshot"
    $lines += "- status: $($pipeline.status)"
    $lines += "- kafka: $($pipeline.kafka.status)"
    $lines += "- flink: $($pipeline.flink.status)"
    $lines += "- clickhouse: $($pipeline.clickhouse.status)"
    $lines += "- redis: $($pipeline.redis.status)"
    $lines += ""
}

if ($null -ne $freshness) {
    $lines += "## Freshness Snapshot"
    $lines += "| Table | Status | Lag Seconds | Time Column |"
    $lines += "| --- | --- | --- | --- |"
    foreach ($entry in $freshness.PSObject.Properties) {
        $table = $entry.Name
        $snapshot = $entry.Value
        $lines += "| $table | $($snapshot.status) | $($snapshot.lagSeconds) | $($snapshot.timeColumn) |"
    }
    $lines += ""
}

$lines += "## Raw Files"
$lines += "- json: $jsonPath"

$lines -join [Environment]::NewLine | Out-File -FilePath $mdPath -Encoding utf8

Write-Host "[runtime-gate] report generated:"
Write-Host "  $jsonPath"
Write-Host "  $mdPath"

if (-not $success) {
    exit 1
}
