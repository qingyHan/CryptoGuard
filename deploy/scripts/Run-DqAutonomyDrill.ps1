param(
    [string]$ApiBaseUrl = "http://localhost:18080",
    [string]$OutputDir = "deploy/reports",
    [string]$Exchange = "BYBIT",
    [string[]]$SuppressedSymbols = @("BTC-USDT", "ETH-USDT"),
    [switch]$PauseExchange,
    [int]$HoldSec = 120,
    [int]$PropagationTimeoutSec = 90,
    [int]$PollIntervalSec = 3,
    [int]$HttpTimeoutSec = 10,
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

if (-not (Test-Path $OutputDir)) {
    New-Item -ItemType Directory -Path $OutputDir -Force | Out-Null
}

$timestamp = Get-Date -Format "yyyyMMdd-HHmmss"
$jsonPath = Join-Path $OutputDir "dq-autonomy-drill-result-$timestamp.json"
$mdPath = Join-Path $OutputDir "dq-autonomy-drill-report-$timestamp.md"
$script:DqDrillHeaders = @{}

function Get-DotEnvValue {
    param([string]$Path, [string]$Key)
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

function Resolve-AuthValue {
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

function Ensure-Auth {
    if ($script:DqDrillHeaders.Count -gt 0) {
        return
    }
    $resolvedToken = Resolve-AuthValue -Primary $AuthToken -EnvName "DQ_DRILL_AUTH_TOKEN" -DotEnvKey "DQ_DRILL_AUTH_TOKEN"
    if (-not [string]::IsNullOrWhiteSpace($resolvedToken)) {
        $script:DqDrillHeaders = @{ Authorization = "Bearer $resolvedToken" }
        return
    }

    $resolvedUsername = Resolve-AuthValue `
        -Primary $AuthUsername `
        -EnvName "APP_CONFIG_BOOTSTRAP_ADMIN_USERNAME" `
        -DotEnvKey "APP_CONFIG_BOOTSTRAP_ADMIN_USERNAME" `
        -Fallback "admin"
    $resolvedPassword = Resolve-AuthValue `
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
    $response = Invoke-RestMethod `
        -Method Post `
        -Uri "$ApiBaseUrl/api/auth/login" `
        -TimeoutSec $HttpTimeoutSec `
        -ContentType "application/json" `
        -Body $loginBody
    $payload = if ($null -ne $response -and $null -ne $response.PSObject.Properties["data"]) {
        $response.data
    } else {
        $response
    }
    if ($null -ne $payload -and $null -ne $payload.PSObject.Properties["accessToken"]) {
        $script:DqDrillHeaders = @{ Authorization = "Bearer $($payload.accessToken)" }
    }
}

function Invoke-Api {
    param(
        [string]$Path,
        [string]$Method = "GET",
        [AllowNull()]$Body = $null
    )
    Ensure-Auth
    $arguments = @{
        Uri = "$ApiBaseUrl$Path"
        Method = $Method
        TimeoutSec = $HttpTimeoutSec
    }
    if ($script:DqDrillHeaders.Count -gt 0) {
        $arguments.Headers = $script:DqDrillHeaders
    }
    if ($null -ne $Body) {
        $arguments.ContentType = "application/json"
        $arguments.Body = ($Body | ConvertTo-Json -Depth 10)
    }
    $response = Invoke-RestMethod @arguments
    if ($null -ne $response -and $null -ne $response.PSObject.Properties["data"]) {
        return $response.data
    }
    return $response
}

function Wait-Autonomy {
    param(
        [scriptblock]$Predicate,
        [string]$Phase
    )
    $startedAt = Get-Date
    $attempts = 0
    $lastSnapshot = $null
    $lastError = $null
    while (((Get-Date) - $startedAt).TotalSeconds -lt $PropagationTimeoutSec) {
        $attempts++
        try {
            $lastSnapshot = Invoke-Api -Path "/api/monitor/dq/autonomy"
            if (& $Predicate $lastSnapshot) {
                return @{
                    success = $true
                    phase = $Phase
                    attempts = $attempts
                    elapsedSec = [Math]::Round(((Get-Date) - $startedAt).TotalSeconds, 2)
                    snapshot = $lastSnapshot
                    error = $null
                }
            }
        } catch {
            $lastError = $_.Exception.Message
        }
        Start-Sleep -Seconds $PollIntervalSec
    }
    return @{
        success = $false
        phase = $Phase
        attempts = $attempts
        elapsedSec = [Math]::Round(((Get-Date) - $startedAt).TotalSeconds, 2)
        snapshot = $lastSnapshot
        error = $lastError
    }
}

function Test-ManualOverrideObserved {
    param($Snapshot, $Override)

    if ($Snapshot.ready -ne $true -or $Snapshot.remediationActive -ne $true -or $Override.active -ne $true) {
        return $false
    }
    $command = $Snapshot.observedDqRemediation
    if ($command.protocolVersion -ne 2 -or $Override.expireAt -le $Override.updatedAt) {
        return $false
    }
    $expected = @()
    if (@($Override.suppressedSymbols).Count -gt 0) {
        $expected += @{ kind = "SUPPRESS_SYMBOLS"; exchange = $Override.exchange; symbols = @($Override.suppressedSymbols) }
    }
    if ($Override.forceLoadShedding -eq $true) {
        $expected += @{ kind = "REDUCE_LOAD"; exchange = ""; symbols = @() }
    }
    if ($Override.pauseExchange -eq $true) {
        $expected += @{ kind = "PAUSE_EXCHANGE"; exchange = $Override.exchange; symbols = @() }
    }
    $observed = @($command.measures)
    if ($expected.Count -eq 0 -or $observed.Count -ne $expected.Count) {
        return $false
    }
    foreach ($target in $expected) {
        $matches = @($observed | Where-Object { $_.kind -eq $target.kind -and $_.exchange -eq $target.exchange })
        if ($matches.Count -ne 1) { return $false }
        $measure = $matches[0]
        if ($measure.issuedAt -ne $Override.updatedAt -or $measure.expireAt -ne $Override.expireAt) {
            return $false
        }
        $symbols = @($measure.suppressedSymbols)
        if ($symbols.Count -ne $target.symbols.Count) { return $false }
        if ($symbols.Count -gt 0 -and @(Compare-Object $symbols $target.symbols -CaseSensitive).Count -gt 0) {
            return $false
        }
    }
    return $true
}

$holdMs = [Math]::Max(60, $HoldSec) * 1000
$ticketId = "DQ-DRILL-$timestamp"
$released = $false
$releaseError = $null

$pre = Invoke-Api -Path "/api/monitor/dq/autonomy"
$applyPayload = @{
    note = "synthetic dq autonomy drill"
    ticketId = $ticketId
    exchange = $Exchange.ToUpperInvariant()
    suppressedSymbols = $SuppressedSymbols
    forceLoadShedding = $true
    pauseExchange = [bool]$PauseExchange
    holdMs = $holdMs
}
$override = Invoke-Api -Path "/api/monitor/dq/remediation/manual" -Method "POST" -Body $applyPayload

$applyWait = Wait-Autonomy -Phase "apply" -Predicate {
    param($snapshot)
    Test-ManualOverrideObserved -Snapshot $snapshot -Override $override
}

try {
    $releasePayload = @{
        note = "dq autonomy drill release"
        ticketId = $ticketId
    }
    $release = Invoke-Api -Path "/api/monitor/dq/remediation/manual/release" -Method "POST" -Body $releasePayload
    $released = $true
} catch {
    $release = $null
    $releaseError = $_.Exception.Message
}

$releaseWait = Wait-Autonomy -Phase "release" -Predicate {
    param($snapshot)
    $snapshot.ready -eq $true
}

$success = $applyWait.success -and $released -and $releaseWait.success
$result = [ordered]@{
    generatedAt = (Get-Date).ToString("o")
    success = $success
    apiBaseUrl = $ApiBaseUrl
    exchange = $applyPayload.exchange
    suppressedSymbols = $SuppressedSymbols
    pauseExchange = [bool]$PauseExchange
    holdMs = $holdMs
    pre = $pre
    override = $override
    applyWait = $applyWait
    release = $release
    releaseError = $releaseError
    releaseWait = $releaseWait
}

$result | ConvertTo-Json -Depth 20 | Out-File -FilePath $jsonPath -Encoding utf8

$lines = @()
$lines += "# DQ Autonomy Drill Report ($timestamp)"
$lines += ""
$lines += "- API base: $ApiBaseUrl"
$lines += "- Success: $success"
$lines += "- Exchange: $($applyPayload.exchange)"
$lines += "- Suppressed symbols: $([string]::Join(', ', $SuppressedSymbols))"
$lines += "- Pause exchange: $([bool]$PauseExchange)"
$lines += "- Apply wait: success=$($applyWait.success), elapsedSec=$($applyWait.elapsedSec), attempts=$($applyWait.attempts)"
$lines += "- Release wait: success=$($releaseWait.success), elapsedSec=$($releaseWait.elapsedSec), attempts=$($releaseWait.attempts)"
if ($releaseError) {
    $lines += "- Release error: $releaseError"
}
$lines += ""
$lines += "## Apply Snapshot"
if ($null -ne $applyWait.snapshot) {
    $lines += "- status: $($applyWait.snapshot.status)"
    $lines += "- ready: $($applyWait.snapshot.ready)"
    $lines += "- collectorCompliant: $($applyWait.snapshot.collectorCompliant)"
    $lines += "- expectedAction: $($applyWait.snapshot.expectedAction)"
    $lines += "- observedMeasures: $($applyWait.snapshot.observedDqRemediation.measures | ConvertTo-Json -Depth 6 -Compress)"
    $lines += "- reasons: $([string]::Join(', ', @($applyWait.snapshot.reasons)))"
}
$lines += ""
$lines += "## Release Snapshot"
if ($null -ne $releaseWait.snapshot) {
    $lines += "- status: $($releaseWait.snapshot.status)"
    $lines += "- ready: $($releaseWait.snapshot.ready)"
    $lines += "- collectorCompliant: $($releaseWait.snapshot.collectorCompliant)"
    $lines += "- expectedAction: $($releaseWait.snapshot.expectedAction)"
    $lines += "- observedMeasures: $($releaseWait.snapshot.observedDqRemediation.measures | ConvertTo-Json -Depth 6 -Compress)"
    $lines += "- reasons: $([string]::Join(', ', @($releaseWait.snapshot.reasons)))"
}
$lines += ""
$lines += "## Raw Files"
$lines += "- json: $jsonPath"

$lines -join [Environment]::NewLine | Out-File -FilePath $mdPath -Encoding utf8

Write-Host "[dq-drill] report generated:"
Write-Host "  $jsonPath"
Write-Host "  $mdPath"

if (-not $success) {
    exit 1
}
