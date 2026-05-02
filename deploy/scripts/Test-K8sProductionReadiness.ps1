param(
    [string]$OverlayPath = "deploy/k8s/overlays/prod",
    [string]$GitOpsPath = "deploy/gitops/argocd-app.yaml",
    [string]$OutputDir = "document/other",
    [string]$ImageRegistry = "",
    [string]$ImageTag = "",
    [string]$GitRepoUrl = "",
    [string]$GitRevision = "",
    [string]$JwtSecret = "",
    [string]$MysqlPassword = "",
    [string]$ClickHousePassword = "",
    [string]$RedisPassword = "",
    [string]$CorsAllowedOrigins = "",
    [string]$CollectorCorsAllowedOrigins = "",
    [string]$MysqlUseSsl = "",
    [switch]$EnableClientDryRun
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$repoRoot = Resolve-Path (Join-Path $PSScriptRoot "..\..")
if (-not [System.IO.Path]::IsPathRooted($OverlayPath)) {
    $OverlayPath = Join-Path $repoRoot $OverlayPath
}
if (-not [System.IO.Path]::IsPathRooted($GitOpsPath)) {
    $GitOpsPath = Join-Path $repoRoot $GitOpsPath
}
if (-not [System.IO.Path]::IsPathRooted($OutputDir)) {
    $OutputDir = Join-Path $repoRoot $OutputDir
}
if (-not (Test-Path $OutputDir)) {
    New-Item -ItemType Directory -Path $OutputDir -Force | Out-Null
}

$timestamp = Get-Date -Format "yyyyMMdd-HHmmss"
$jsonPath = Join-Path $OutputDir "k8s-production-readiness-$timestamp.json"
$mdPath = Join-Path $OutputDir "k8s-production-readiness-$timestamp.md"

function Resolve-ReadinessValue {
    param(
        [string]$Primary,
        [string]$EnvName
    )
    if (-not [string]::IsNullOrWhiteSpace($Primary)) {
        return $Primary
    }
    $envValue = [Environment]::GetEnvironmentVariable($EnvName)
    if (-not [string]::IsNullOrWhiteSpace($envValue)) {
        return $envValue
    }
    return ""
}

function Add-Failure {
    param(
        [System.Collections.Generic.List[string]]$Failures,
        [string]$Message
    )
    $Failures.Add($Message) | Out-Null
}

function Replace-Token {
    param(
        [string]$Text,
        [string]$Token,
        [string]$Value
    )
    return $Text.Replace($Token, $Value)
}

function Test-SecretValue {
    param(
        [string]$Name,
        [string]$Value,
        [int]$MinLength,
        [System.Collections.Generic.List[string]]$Failures
    )
    if ([string]::IsNullOrWhiteSpace($Value)) {
        Add-Failure -Failures $Failures -Message "$Name is blank"
        return
    }
    if ($Value.Length -lt $MinLength) {
        Add-Failure -Failures $Failures -Message "$Name shorter than $MinLength chars"
    }
    if ($Value -match "example|changeme|todo|\$\{") {
        Add-Failure -Failures $Failures -Message "$Name contains placeholder-like value"
    }
}

function Test-CorsOrigins {
    param(
        [string]$Name,
        [string]$Value,
        [System.Collections.Generic.List[string]]$Failures
    )
    if ([string]::IsNullOrWhiteSpace($Value)) {
        Add-Failure -Failures $Failures -Message "$Name is blank"
        return
    }
    if ($Value -match "\$\{|\*|localhost|127\.0\.0\.1|example\.com") {
        Add-Failure -Failures $Failures -Message "$Name contains placeholder, wildcard, localhost, or example origin"
    }
    $origins = @($Value.Split(",") | ForEach-Object { $_.Trim() } | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
    if ($origins.Count -eq 0) {
        Add-Failure -Failures $Failures -Message "$Name contains no usable origins"
        return
    }
    foreach ($origin in $origins) {
        if ($origin -notmatch "^https?://") {
            Add-Failure -Failures $Failures -Message "$Name origin is not http(s): $origin"
        }
    }
}

function Get-RegexValue {
    param(
        [string]$Text,
        [string]$Pattern
    )
    $match = [regex]::Match($Text, $Pattern, [System.Text.RegularExpressions.RegexOptions]::Singleline)
    if ($match.Success -and $match.Groups.Count -gt 1) {
        return $match.Groups[1].Value.Trim()
    }
    return ""
}

$resolved = [ordered]@{
    ImageRegistry = Resolve-ReadinessValue -Primary $ImageRegistry -EnvName "CRYPTO_IMAGE_REGISTRY"
    ImageTag = Resolve-ReadinessValue -Primary $ImageTag -EnvName "CRYPTO_IMAGE_TAG"
    GitRepoUrl = Resolve-ReadinessValue -Primary $GitRepoUrl -EnvName "CRYPTO_GIT_REPO_URL"
    GitRevision = Resolve-ReadinessValue -Primary $GitRevision -EnvName "CRYPTO_GIT_REVISION"
    JwtSecret = Resolve-ReadinessValue -Primary $JwtSecret -EnvName "JWT_SECRET"
    MysqlPassword = Resolve-ReadinessValue -Primary $MysqlPassword -EnvName "MYSQL_PASSWORD"
    ClickHousePassword = Resolve-ReadinessValue -Primary $ClickHousePassword -EnvName "CLICKHOUSE_PASSWORD"
    RedisPassword = Resolve-ReadinessValue -Primary $RedisPassword -EnvName "REDIS_PASSWORD"
    CorsAllowedOrigins = Resolve-ReadinessValue -Primary $CorsAllowedOrigins -EnvName "CORS_ALLOWED_ORIGINS"
    CollectorCorsAllowedOrigins = Resolve-ReadinessValue -Primary $CollectorCorsAllowedOrigins -EnvName "COLLECTOR_CORS_ALLOWED_ORIGINS"
    MysqlUseSsl = Resolve-ReadinessValue -Primary $MysqlUseSsl -EnvName "MYSQL_USE_SSL"
}

$failures = New-Object System.Collections.Generic.List[string]

if (-not (Test-Path $OverlayPath)) {
    Add-Failure -Failures $failures -Message "overlay path not found: $OverlayPath"
}
if (-not (Test-Path $GitOpsPath)) {
    Add-Failure -Failures $failures -Message "gitops path not found: $GitOpsPath"
}
if ([string]::IsNullOrWhiteSpace($resolved.ImageRegistry)) {
    Add-Failure -Failures $failures -Message "CRYPTO_IMAGE_REGISTRY is blank"
}
if ([string]::IsNullOrWhiteSpace($resolved.ImageTag)) {
    Add-Failure -Failures $failures -Message "CRYPTO_IMAGE_TAG is blank"
}
if ($resolved.ImageTag -eq "latest") {
    Add-Failure -Failures $failures -Message "CRYPTO_IMAGE_TAG must not be latest"
}
if ([string]::IsNullOrWhiteSpace($resolved.GitRepoUrl)) {
    Add-Failure -Failures $failures -Message "CRYPTO_GIT_REPO_URL is blank"
}
if ($resolved.GitRepoUrl -match "example\.com") {
    Add-Failure -Failures $failures -Message "CRYPTO_GIT_REPO_URL still points to example.com"
}
if ([string]::IsNullOrWhiteSpace($resolved.GitRevision)) {
    Add-Failure -Failures $failures -Message "CRYPTO_GIT_REVISION is blank"
}
Test-SecretValue -Name "JWT_SECRET" -Value $resolved.JwtSecret -MinLength 32 -Failures $failures
Test-SecretValue -Name "MYSQL_PASSWORD" -Value $resolved.MysqlPassword -MinLength 12 -Failures $failures
Test-SecretValue -Name "CLICKHOUSE_PASSWORD" -Value $resolved.ClickHousePassword -MinLength 12 -Failures $failures
Test-SecretValue -Name "REDIS_PASSWORD" -Value $resolved.RedisPassword -MinLength 8 -Failures $failures
Test-CorsOrigins -Name "CORS_ALLOWED_ORIGINS" -Value $resolved.CorsAllowedOrigins -Failures $failures
Test-CorsOrigins -Name "COLLECTOR_CORS_ALLOWED_ORIGINS" -Value $resolved.CollectorCorsAllowedOrigins -Failures $failures
if ($resolved.MysqlUseSsl -ne "true") {
    Add-Failure -Failures $failures -Message "MYSQL_USE_SSL must be true for production readiness"
}

$rendered = ""
$gitopsRendered = ""
$dryRunExitCode = -1
$dryRunOutput = ""

if (Test-Path $OverlayPath) {
    $renderOutput = & kubectl kustomize $OverlayPath 2>&1
    if ($LASTEXITCODE -ne 0) {
        Add-Failure -Failures $failures -Message "kubectl kustomize failed: $($renderOutput -join ' ')"
    } else {
        $rendered = ($renderOutput -join [Environment]::NewLine)
        $rendered = Replace-Token -Text $rendered -Token '${CRYPTO_IMAGE_REGISTRY}' -Value $resolved.ImageRegistry
        $rendered = Replace-Token -Text $rendered -Token '${CRYPTO_IMAGE_TAG}' -Value $resolved.ImageTag
        $rendered = Replace-Token -Text $rendered -Token '${JWT_SECRET}' -Value $resolved.JwtSecret
        $rendered = Replace-Token -Text $rendered -Token '${MYSQL_PASSWORD}' -Value $resolved.MysqlPassword
        $rendered = Replace-Token -Text $rendered -Token '${CLICKHOUSE_PASSWORD}' -Value $resolved.ClickHousePassword
        $rendered = Replace-Token -Text $rendered -Token '${REDIS_PASSWORD}' -Value $resolved.RedisPassword
        $rendered = Replace-Token -Text $rendered -Token '${CORS_ALLOWED_ORIGINS}' -Value $resolved.CorsAllowedOrigins
        $rendered = Replace-Token -Text $rendered -Token '${COLLECTOR_CORS_ALLOWED_ORIGINS}' -Value $resolved.CollectorCorsAllowedOrigins

        if ($rendered -match "\$\{[A-Z0-9_]+\}") {
            Add-Failure -Failures $failures -Message "rendered manifest contains unresolved placeholders"
        }
        if ($rendered -match "registry\.example\.com|example\.com") {
            Add-Failure -Failures $failures -Message "rendered manifest contains example registry/url"
        }
        if ($rendered -match "CORS_ALLOWED_ORIGINS:\s*.*(\*|localhost|127\.0\.0\.1|example\.com)") {
            Add-Failure -Failures $failures -Message "rendered manifest contains non-production CORS_ALLOWED_ORIGINS"
        }
        if ($rendered -match "COLLECTOR_CORS_ALLOWED_ORIGINS:\s*.*(\*|localhost|127\.0\.0\.1|example\.com)") {
            Add-Failure -Failures $failures -Message "rendered manifest contains non-production COLLECTOR_CORS_ALLOWED_ORIGINS"
        }
        if ($rendered -match ":latest(\s|$)") {
            Add-Failure -Failures $failures -Message "rendered manifest contains latest image tag"
        }

        $documents = $rendered -split "(?m)^---\s*$"
        foreach ($doc in $documents) {
            if ($doc -notmatch "kind:\\s*HorizontalPodAutoscaler") {
                continue
            }
            $name = Get-RegexValue -Text $doc -Pattern "metadata:\s+name:\s*([^\r\n]+)"
            $min = Get-RegexValue -Text $doc -Pattern "minReplicas:\s*(\d+)"
            $max = Get-RegexValue -Text $doc -Pattern "maxReplicas:\s*(\d+)"
            if ([string]::IsNullOrWhiteSpace($min) -or [string]::IsNullOrWhiteSpace($max)) {
                Add-Failure -Failures $failures -Message "HPA $name missing min/max replicas"
                continue
            }
            if ([int]$max -lt [int]$min) {
                Add-Failure -Failures $failures -Message "HPA $name maxReplicas < minReplicas"
            }
        }

        if ($EnableClientDryRun) {
            $tmpManifest = [System.IO.Path]::GetTempFileName()
            try {
                $rendered | Out-File -FilePath $tmpManifest -Encoding utf8
                try {
                    $dryRun = & kubectl apply --dry-run=client --validate=false -f $tmpManifest 2>&1
                    $dryRunExitCode = $LASTEXITCODE
                    $dryRunOutput = ($dryRun -join [Environment]::NewLine)
                    if ($dryRunExitCode -ne 0) {
                        Add-Failure -Failures $failures -Message "kubectl client dry-run failed"
                    }
                } catch {
                    $dryRunExitCode = 1
                    $dryRunOutput = $_.Exception.Message
                    Add-Failure -Failures $failures -Message "kubectl client dry-run failed"
                }
            } finally {
                Remove-Item -LiteralPath $tmpManifest -ErrorAction SilentlyContinue
            }
        } else {
            $dryRunExitCode = 0
            $dryRunOutput = "client dry-run skipped; kustomize render and static checks completed"
        }
    }
}

if (Test-Path $GitOpsPath) {
    $gitopsRendered = Get-Content -LiteralPath $GitOpsPath -Raw
    $gitopsRendered = Replace-Token -Text $gitopsRendered -Token '${CRYPTO_GIT_REPO_URL}' -Value $resolved.GitRepoUrl
    $gitopsRendered = Replace-Token -Text $gitopsRendered -Token '${CRYPTO_GIT_REVISION}' -Value $resolved.GitRevision
    if ($gitopsRendered -match "\$\{[A-Z0-9_]+\}") {
        Add-Failure -Failures $failures -Message "gitops manifest contains unresolved placeholders"
    }
    if ($gitopsRendered -match "example\.com") {
        Add-Failure -Failures $failures -Message "gitops manifest contains example.com"
    }
    if ($gitopsRendered -notmatch "repoURL:\s*https?://") {
        Add-Failure -Failures $failures -Message "gitops repoURL is not an http(s) URL"
    }
}

$success = $failures.Count -eq 0
$masked = [ordered]@{
    ImageRegistry = $resolved.ImageRegistry
    ImageTag = $resolved.ImageTag
    GitRepoUrl = $resolved.GitRepoUrl
    GitRevision = $resolved.GitRevision
    JwtSecret = if ([string]::IsNullOrWhiteSpace($resolved.JwtSecret)) { "" } else { "***" }
    MysqlPassword = if ([string]::IsNullOrWhiteSpace($resolved.MysqlPassword)) { "" } else { "***" }
    ClickHousePassword = if ([string]::IsNullOrWhiteSpace($resolved.ClickHousePassword)) { "" } else { "***" }
    RedisPassword = if ([string]::IsNullOrWhiteSpace($resolved.RedisPassword)) { "" } else { "***" }
    CorsAllowedOrigins = $resolved.CorsAllowedOrigins
    CollectorCorsAllowedOrigins = $resolved.CollectorCorsAllowedOrigins
    MysqlUseSsl = $resolved.MysqlUseSsl
}

$result = [ordered]@{
    generatedAt = (Get-Date).ToString("o")
    success = $success
    overlayPath = "$OverlayPath"
    gitOpsPath = "$GitOpsPath"
    dryRunExitCode = $dryRunExitCode
    failures = @($failures)
    inputs = $masked
}
$result | ConvertTo-Json -Depth 6 | Out-File -FilePath $jsonPath -Encoding utf8

$lines = @()
$lines += "# Kubernetes Production Readiness Report ($timestamp)"
$lines += ""
$lines += "- Success: $success"
$lines += "- Overlay: $OverlayPath"
$lines += "- GitOps: $GitOpsPath"
$lines += "- DryRunExitCode: $dryRunExitCode"
$lines += ""
$lines += "## Inputs"
$lines += "| Key | Value |"
$lines += "| --- | --- |"
foreach ($entry in $masked.GetEnumerator()) {
    $lines += "| $($entry.Key) | $($entry.Value) |"
}
$lines += ""
$lines += "## Failures"
if ($failures.Count -eq 0) {
    $lines += "- none"
} else {
    foreach ($failure in $failures) {
        $lines += "- $failure"
    }
}
$lines += ""
$lines += "## Dry Run Tail"
foreach ($line in @($dryRunOutput -split [Environment]::NewLine | Select-Object -Last 30)) {
    if (-not [string]::IsNullOrWhiteSpace($line)) {
        $lines += "- $line"
    }
}
$lines += ""
$lines += "## Raw Files"
$lines += "- json: $jsonPath"

$lines -join [Environment]::NewLine | Out-File -FilePath $mdPath -Encoding utf8

Write-Host "[k8s-readiness] report generated:"
Write-Host "  $jsonPath"
Write-Host "  $mdPath"

if (-not $success) {
    exit 1
}
