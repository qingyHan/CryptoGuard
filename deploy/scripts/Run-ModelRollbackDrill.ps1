param(
    [string]$BaseUrl = $env:MODEL_ROLLBACK_BASE_URL,
    [string]$AccessToken = $env:MODEL_ROLLBACK_ACCESS_TOKEN,
    [string]$Symbol = "BTC-USDT",
    [string]$ModelName = "signal-model-rollback-drill",
    [string]$ChampionVersion = "drill-champion-v1",
    [string]$ChallengerVersion = "drill-challenger-v1",
    [string]$FeatureVersion = "technical-1m-v1",
    [string]$TrainingWindow = "rollback-drill-window",
    [string]$TrainingDataset = "clickhouse://ads_feature_snapshot_1m/rollback-drill",
    [string]$ArtifactPath = "crypto-api-service/src/main/resources/models/signal_model.onnx",
    [string]$ReportPath = "reports/model-rollback-drill.md",
    [switch]$DryRun
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$repoRoot = Resolve-Path (Join-Path $PSScriptRoot "../..")
$resolvedArtifactPath = Resolve-Path (Join-Path $repoRoot $ArtifactPath)
$resolvedReportPath = Join-Path $repoRoot $ReportPath
$operator = "model-rollback-drill"
$startedAt = (Get-Date).ToUniversalTime()

function Resolve-ApiBaseUrl {
    param([string]$Value)
    if ([string]::IsNullOrWhiteSpace($Value)) {
        return "http://localhost:8080/api/analysis"
    }
    return $Value.Trim().TrimEnd("/")
}

function Get-ArtifactSha256 {
    param([string]$Path)
    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function New-RegistrationPayload {
    param(
        [string]$Version,
        [string]$Status,
        [string]$Reason
    )
    return [ordered]@{
        role = "canary"
        modelName = $ModelName
        modelVersion = $Version
        featureVersion = $FeatureVersion
        trainingWindow = $TrainingWindow
        artifactUri = "file://$($resolvedArtifactPath.Path)"
        artifactSha256 = (Get-ArtifactSha256 -Path $resolvedArtifactPath.Path)
        trainingDataset = $TrainingDataset
        metrics = [ordered]@{
            drill = "model-rollback"
            symbol = $Symbol
        }
        status = $Status
        reason = $Reason
    }
}

function New-TransitionPayload {
    param(
        [string]$Version,
        [string]$Reason
    )
    return [ordered]@{
        role = "canary"
        modelName = $ModelName
        modelVersion = $Version
        reason = $Reason
    }
}

function Invoke-ModelRegistryApi {
    param(
        [string]$Path,
        [object]$Payload
    )
    $headers = @{}
    if (-not [string]::IsNullOrWhiteSpace($AccessToken)) {
        $headers.Authorization = "Bearer $AccessToken"
    }
    $body = $Payload | ConvertTo-Json -Depth 12
    Invoke-RestMethod `
        -Method Post `
        -Uri "$apiBaseUrl$Path" `
        -Headers $headers `
        -ContentType "application/json" `
        -Body $body
}

function Invoke-ModelGovernanceApi {
    $headers = @{}
    if (-not [string]::IsNullOrWhiteSpace($AccessToken)) {
        $headers.Authorization = "Bearer $AccessToken"
    }
    Invoke-RestMethod `
        -Method Get `
        -Uri "$apiBaseUrl/model/governance?symbol=$([uri]::EscapeDataString($Symbol))&recentHours=72" `
        -Headers $headers
}

$apiBaseUrl = Resolve-ApiBaseUrl -Value $BaseUrl
$steps = @()
$success = $true
$errorMessage = $null
$governance = $null

try {
    $plannedRequests = @(
        [ordered]@{ name = "register champion"; path = "/model/registry/register"; payload = New-RegistrationPayload -Version $ChampionVersion -Status "TRAINED" -Reason "rollback drill register champion" },
        [ordered]@{ name = "approve champion"; path = "/model/registry/approve"; payload = New-TransitionPayload -Version $ChampionVersion -Reason "rollback drill approve champion" },
        [ordered]@{ name = "promote champion"; path = "/model/registry/promote"; payload = New-TransitionPayload -Version $ChampionVersion -Reason "rollback drill promote champion" },
        [ordered]@{ name = "register challenger"; path = "/model/registry/register"; payload = New-RegistrationPayload -Version $ChallengerVersion -Status "TRAINED" -Reason "rollback drill register challenger" },
        [ordered]@{ name = "approve challenger"; path = "/model/registry/approve"; payload = New-TransitionPayload -Version $ChallengerVersion -Reason "rollback drill approve challenger" },
        [ordered]@{ name = "promote challenger"; path = "/model/registry/promote"; payload = New-TransitionPayload -Version $ChallengerVersion -Reason "rollback drill promote challenger" },
        [ordered]@{ name = "rollback champion"; path = "/model/registry/rollback"; payload = New-TransitionPayload -Version $ChampionVersion -Reason "rollback drill restore champion" }
    )

    foreach ($request in $plannedRequests) {
        $entry = [ordered]@{
            name = $request.name
            path = $request.path
            modelVersion = $request.payload.modelVersion
            status = if ($DryRun) { "DRY_RUN" } else { "PENDING" }
            startedAt = (Get-Date).ToUniversalTime().ToString("o")
        }
        if (-not $DryRun) {
            $response = Invoke-ModelRegistryApi -Path $request.path -Payload $request.payload
            $entry.status = "PASS"
            $entry.response = $response
        }
        $entry.completedAt = (Get-Date).ToUniversalTime().ToString("o")
        $steps += $entry
    }

    if (-not $DryRun) {
        $governance = Invoke-ModelGovernanceApi
    }
} catch {
    $success = $false
    $errorMessage = $_.Exception.Message
}

$completedAt = (Get-Date).ToUniversalTime()
New-Item -ItemType Directory -Force -Path (Split-Path -Parent $resolvedReportPath) | Out-Null

$lines = @()
$lines += "# Model Rollback Drill Report"
$lines += ""
$lines += "- Generated At: $($completedAt.ToString("o"))"
$lines += "- Started At: $($startedAt.ToString("o"))"
$lines += "- Success: $success"
$lines += "- DryRun: $([bool]$DryRun)"
$lines += "- BaseUrl: $apiBaseUrl"
$lines += "- Symbol: $Symbol"
$lines += "- Model: $ModelName"
$lines += "- Champion: $ChampionVersion"
$lines += "- Challenger: $ChallengerVersion"
$lines += "- Artifact: $($resolvedArtifactPath.Path)"
$lines += "- Artifact SHA256: $(Get-ArtifactSha256 -Path $resolvedArtifactPath.Path)"
if ($errorMessage) {
    $lines += "- Error: $errorMessage"
}
$lines += ""
$lines += "## State Transitions"
$lines += ""
$lines += "| Step | Endpoint | Model Version | Status |"
$lines += "| --- | --- | --- | --- |"
foreach ($step in $steps) {
    $lines += "| $($step['name']) | $($step['path']) | $($step['modelVersion']) | $($step['status']) |"
}
$lines += ""
$lines += "## Audit Evidence"
$lines += ""
if ($DryRun) {
    $lines += "Dry-run mode records the planned command sequence only. Run without `-DryRun` against an authenticated API to capture registry audit records."
} elseif ($governance -and $governance.data -and $governance.data.physicalRegistry) {
    $audits = $governance.data.physicalRegistry.audits
    if ($audits) {
        $lines += "| Change Type | Status | Model | Version | Operator | Reason |"
        $lines += "| --- | --- | --- | --- | --- | --- |"
        foreach ($audit in $audits) {
            $lines += "| $($audit.changeType) | $($audit.status) | $($audit.modelName) | $($audit.modelVersion) | $($audit.operator) | $($audit.reason) |"
        }
    } else {
        $lines += "No audit records were returned by the governance endpoint."
    }
} else {
    $lines += "Governance endpoint response did not contain physical registry audit data."
}

$lines -join [Environment]::NewLine | Out-File -FilePath $resolvedReportPath -Encoding utf8
Write-Host "Model rollback drill report: $resolvedReportPath"

if (-not $success) {
    exit 1
}
