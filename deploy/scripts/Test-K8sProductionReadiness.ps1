param(
    [string]$OverlayPath = "deploy/k8s/overlays/prod",
    [string]$GitOpsPath = "deploy/gitops/argocd-app.yaml",
    [string]$BundlePath = "deploy/releases/prod/manifests.yaml",
    [string]$OutputDir = "deploy/reports",
    [string]$ImageRegistry = "",
    [string]$ApiImageDigest = "",
    [string]$ApiOciReleaseReceipt = "",
    [string]$ApiOciReleaseReceiptSha256 = "",
    [string]$CollectorImageDigest = "",
    [string]$FrontendImageDigest = "",
    [string]$CognitionPyImageDigest = "",
    [string]$MysqlMigratorImageDigest = "",
    [string]$GitRepoUrl = "",
    [string]$GitRevision = "",
    [string]$GitReleaseRef = "",
    [string]$MysqlJdbcUrl = "",
    [string]$FlywayUrl = "",
    [string]$MysqlEgressCidr = "",
    [string]$MysqlMigrationUser = "",
    [string]$MysqlMigrationDefiner = "",
    [string]$ClickHouseHost = "",
    [string]$ClickHouseEgressCidr = "",
    [string]$RedisHost = "",
    [string]$RedisEgressCidr = "",
    [string]$KafkaBootstrapServers = "",
    [string]$KafkaEgressCidr = "",
    [string]$PostgresHost = "",
    [string]$PostgresEgressCidr = "",
    [string]$IngressHost = "",
    [string]$ModelArtifactsRwxStorageClass = "",
    [string]$CorsAllowedOrigins = "",
    [string]$CollectorCorsAllowedOrigins = "",
    [string]$MysqlUseSsl = "",
    [string]$AlertNotificationRetryEnabled = "",
    [string]$AlertNotificationDigestEnabled = "",
    [string]$AlertWebhookEnabled = "",
    [string]$AlertEmailEnabled = "",
    [string]$AlertTelegramEnabled = "",
    [string]$AlertTelegramApiBaseUrl = "",
    [switch]$MaterializeOnly
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path

function Resolve-RepoPath {
    param([string]$Path)
    if ([System.IO.Path]::IsPathRooted($Path)) {
        return [System.IO.Path]::GetFullPath($Path)
    }
    return [System.IO.Path]::GetFullPath((Join-Path $repoRoot $Path))
}

$OverlayPath = Resolve-RepoPath -Path $OverlayPath
$GitOpsPath = Resolve-RepoPath -Path $GitOpsPath
$BundlePath = Resolve-RepoPath -Path $BundlePath
$OutputDir = Resolve-RepoPath -Path $OutputDir

if (-not (Test-Path $OutputDir)) {
    New-Item -ItemType Directory -Path $OutputDir -Force | Out-Null
}

$timestamp = Get-Date -Format "yyyyMMdd-HHmmss"
$runId = [guid]::NewGuid().ToString("N")
$artifactSuffix = "$timestamp-$runId"
$jsonPath = Join-Path $OutputDir "k8s-production-readiness-$artifactSuffix.json"
$mdPath = Join-Path $OutputDir "k8s-production-readiness-$artifactSuffix.md"
$gitOpsOutputPath = Join-Path $OutputDir "argocd-application-$artifactSuffix.yaml"

function Resolve-ReadinessValue {
    param(
        [string]$Primary,
        [string]$EnvName,
        [string]$Default = ""
    )
    if (-not [string]::IsNullOrWhiteSpace($Primary)) {
        return $Primary.Trim()
    }
    $envValue = [Environment]::GetEnvironmentVariable($EnvName)
    if (-not [string]::IsNullOrWhiteSpace($envValue)) {
        return $envValue.Trim()
    }
    return $Default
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

function Test-ImageDigest {
    param(
        [string]$Name,
        [string]$Value,
        [System.Collections.Generic.List[string]]$Failures
    )
    if ($Value -notmatch "^sha256:[0-9a-f]{64}$") {
        Add-Failure -Failures $Failures -Message "$Name must be a lowercase sha256 digest"
    }
}

function Read-ApprovedApiOciReceipt {
    param(
        [string]$Path,
        [string]$ApprovedSha256,
        [string]$ReleaseDigest,
        [System.Collections.Generic.List[string]]$Failures
    )
    if ([string]::IsNullOrWhiteSpace($Path) -or $ApprovedSha256 -cnotmatch "\A[0-9a-f]{64}\z") {
        Add-Failure -Failures $Failures -Message "Full release requires an API OCI receipt and its independently approved SHA-256"
        return
    }
    try {
        $bytes = [System.IO.File]::ReadAllBytes((Resolve-RepoPath -Path $Path))
        $receiptHash = [Convert]::ToHexString([System.Security.Cryptography.SHA256]::HashData($bytes)).ToLowerInvariant()
        if ($receiptHash -cne $ApprovedSha256) {
            Add-Failure -Failures $Failures -Message "API OCI receipt does not match the approved SHA-256"
            return
        }
        $receipt = [System.Text.UTF8Encoding]::new($false, $true).GetString($bytes) |
            ConvertFrom-Json -AsHashtable -NoEnumerate -ErrorAction Stop
    } catch {
        Add-Failure -Failures $Failures -Message "API OCI receipt is unreadable or invalid JSON"
        return
    }
    if ($receipt -isnot [System.Collections.IDictionary] -or
        $receipt["schema"] -cne "cryptoguard.api-oci-release.v1" -or $receipt["status"] -cne "passed" -or
        $receipt["mode"] -cnotin @("raw-clean", "artifact-review") -or
        $receipt["sourceRevision"] -cnotmatch "\A[0-9a-f]{40}\z" -or
        $receipt["jarSha256"] -cnotmatch "\A[0-9a-f]{64}\z" -or
        $receipt["archiveSha256"] -cnotmatch "\A[0-9a-f]{64}\z" -or
        $receipt["rawScanSummarySha256"] -cnotmatch "\A[0-9a-f]{64}\z") {
        Add-Failure -Failures $Failures -Message "API OCI receipt is incomplete or does not record release approval"
        return
    }
    foreach ($field in @("schema", "status", "mode", "sourceRevision", "jarSha256", "archiveSha256", "rawScanSummarySha256", "releaseIndexDigest")) {
        if ($receipt[$field] -isnot [string]) {
            Add-Failure -Failures $Failures -Message "API OCI receipt has a non-string $field"
            return
        }
    }
    if ($receipt["releaseIndexDigest"] -cne $ReleaseDigest) {
        Add-Failure -Failures $Failures -Message "API OCI receipt release index digest must match CRYPTO_API_IMAGE_DIGEST"
        return
    }
    $blockers = $receipt["rawBlockingMatches"]
    if (($blockers -isnot [int] -and $blockers -isnot [long]) -or
        ($receipt["mode"] -ceq "raw-clean" -and ($blockers -ne 0 -or $receipt.Contains("reviewSha256"))) -or
        ($receipt["mode"] -ceq "artifact-review" -and ($blockers -le 0 -or
                $receipt["reviewSha256"] -isnot [string] -or $receipt["reviewSha256"] -cnotmatch "\A[0-9a-f]{64}\z"))) {
        Add-Failure -Failures $Failures -Message "API OCI receipt mode does not match the recorded raw scan and review"
        return
    }
    return [ordered]@{
        sha256 = $receiptHash
        releaseIndexDigest = $receipt["releaseIndexDigest"]
        sourceRevision = $receipt["sourceRevision"]
        mode = $receipt["mode"]
    }
}

function Test-SingleLineValue {
    param(
        [string]$Name,
        [string]$Value,
        [System.Collections.Generic.List[string]]$Failures
    )
    if ($Value -match "[\x00-\x1F\x7F]" -or $Value -match "(?m)^---\s*$") {
        Add-Failure -Failures $Failures -Message "$Name contains control characters or a YAML document marker"
    }
}

function Test-BooleanValue {
    param(
        [string]$Name,
        [string]$Value,
        [System.Collections.Generic.List[string]]$Failures
    )
    if ($Value -notin @("true", "false")) {
        Add-Failure -Failures $Failures -Message "$Name must be true or false"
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
    Test-SingleLineValue -Name $Name -Value $Value -Failures $Failures
    if ($Value -match "\$\{|\*|localhost|127\.0\.0\.1|example\.com") {
        Add-Failure -Failures $Failures -Message "$Name contains placeholder, wildcard, localhost, or example origin"
    }
    $origins = @($Value.Split(",") | ForEach-Object { $_.Trim() } | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
    if ($origins.Count -eq 0) {
        Add-Failure -Failures $Failures -Message "$Name contains no usable origins"
        return
    }
    foreach ($origin in $origins) {
        $uri = $null
        if (-not [uri]::TryCreate($origin, [System.UriKind]::Absolute, [ref]$uri) -or
            $uri.Scheme -ne "https" -or
            -not [string]::IsNullOrEmpty($uri.UserInfo) -or
            -not [string]::IsNullOrEmpty($uri.Query) -or
            -not [string]::IsNullOrEmpty($uri.Fragment) -or
            $uri.AbsolutePath -ne "/") {
            Add-Failure -Failures $Failures -Message "$Name must contain https origins only: $origin"
        }
    }
}

function Test-ExternalDnsHost {
    param(
        [string]$Name,
        [string]$Value,
        [System.Collections.Generic.List[string]]$Failures
    )
    if ($Value.Length -gt 253 -or
        $Value -notmatch "(?i)^[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?$" -or
        $Value -notmatch "\." -or
        $Value -match "(?i)^(?:localhost|clickhouse|redis|kafka|postgres)$|(?:^|\.)local(?:\.|$)|example") {
        Add-Failure -Failures $Failures -Message "$Name must be an explicit non-placeholder external DNS hostname"
    }
}

function Test-KafkaBootstrapServers {
    param(
        [string]$Value,
        [System.Collections.Generic.List[string]]$Failures
    )
    $match = [regex]::Match($Value, "^(?<host>[^:,\s]+):(?<port>[0-9]+)$")
    if (-not $match.Success -or $match.Groups["port"].Value -ne "9093") {
        Add-Failure -Failures $Failures -Message "KAFKA_BOOTSTRAP_SERVERS must contain one external DNS host on TLS port 9093"
        return
    }
    Test-ExternalDnsHost -Name "KAFKA_BOOTSTRAP_SERVERS host" -Value $match.Groups["host"].Value -Failures $Failures
}

function Test-MysqlJdbcUrl {
    param(
        [string]$Name,
        [string]$Value,
        [System.Collections.Generic.List[string]]$Failures
    )
    if ([string]::IsNullOrWhiteSpace($Value)) {
        Add-Failure -Failures $Failures -Message "$Name is blank"
        return
    }
    Test-SingleLineValue -Name $Name -Value $Value -Failures $Failures
    if ($Value -match "\$\{" -or $Value -match "#") {
        Add-Failure -Failures $Failures -Message "$Name contains an unresolved placeholder or fragment"
    }
    if ($Value -notmatch "(?i)^jdbc:mysql://") {
        Add-Failure -Failures $Failures -Message "$Name must use the jdbc:mysql scheme"
    }
    if ($Value -match "(?i)(?:[?&](?:user|password)=|jdbc:mysql://[^/?#]*@)") {
        Add-Failure -Failures $Failures -Message "$Name must not embed database credentials"
    }
    $endpoint = [regex]::Match(
        $Value,
        "(?i)^jdbc:mysql://(?<host>[^/:?#]+)(?::(?<port>[0-9]+))?/(?<database>[A-Za-z0-9_]+)(?:[?][^#]*)?$"
    )
    if (-not $endpoint.Success) {
        Add-Failure -Failures $Failures -Message "$Name must contain one valid MySQL hostname, optional TCP port, and database name"
        return
    }
    $hostName = $endpoint.Groups["host"].Value
    if ($hostName.Length -gt 253 -or
        $hostName -notmatch "(?i)^[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?$" -or
        @($hostName.Split(".") | Where-Object {
            $_.Length -eq 0 -or $_.Length -gt 63 -or
            $_ -notmatch "(?i)^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?$"
        }).Count -gt 0) {
        Add-Failure -Failures $Failures -Message "$Name contains an invalid MySQL DNS hostname"
    }
    $port = 0
    if ([string]::IsNullOrWhiteSpace($endpoint.Groups["port"].Value)) {
        $port = 3306
    } elseif (-not [int]::TryParse($endpoint.Groups["port"].Value, [ref]$port) -or
        $port -lt 1 -or $port -gt 65535) {
        Add-Failure -Failures $Failures -Message "$Name contains an invalid MySQL TCP port"
    }
    if ($port -ne 3306) {
        Add-Failure -Failures $Failures -Message "$Name must use MySQL TCP port 3306 required by the production NetworkPolicy"
    }
    $sslModes = [regex]::Matches($Value, "(?i)(?:[?&])sslMode=([^&#]*)")
    if ($sslModes.Count -ne 1 -or $sslModes[0].Groups[1].Value -cne "VERIFY_IDENTITY") {
        Add-Failure -Failures $Failures -Message "$Name must set exactly one sslMode=VERIFY_IDENTITY"
    }
    if ($Value -match "(?i)[?&](?:useSSL=false|allowPublicKeyRetrieval=true)(?:&|$)") {
        Add-Failure -Failures $Failures -Message "$Name must not disable or weaken TLS authentication"
    }
}

function Test-BoundedIpv4Cidr {
    param([string]$Value)
    $match = [regex]::Match(
        $Value,
        "^(?<first>[0-9]{1,3})\.(?<second>[0-9]{1,3})\.(?<third>[0-9]{1,3})\.(?<fourth>[0-9]{1,3})/(?<prefix>[0-9]{1,2})$"
    )
    if (-not $match.Success) {
        return $false
    }
    $octets = @(
        [int]$match.Groups["first"].Value
        [int]$match.Groups["second"].Value
        [int]$match.Groups["third"].Value
        [int]$match.Groups["fourth"].Value
    )
    if (@($octets | Where-Object { $_ -lt 0 -or $_ -gt 255 }).Count -gt 0) {
        return $false
    }
    $prefix = [int]$match.Groups["prefix"].Value
    if ($prefix -lt 16 -or $prefix -gt 32) {
        return $false
    }
    $address = ([long]$octets[0] * 16777216) +
        ([long]$octets[1] * 65536) +
        ([long]$octets[2] * 256) +
        [long]$octets[3]
    $blockSize = [long][math]::Pow(2, 32 - $prefix)
    return ($address % $blockSize) -eq 0
}

function Get-MysqlJdbcEndpoint {
    param([string]$Value)
    $match = [regex]::Match(
        $Value,
        "(?i)^jdbc:mysql://(?<host>[^/:?#]+)(?::(?<port>[0-9]+))?/(?<database>[^/?#]+)"
    )
    if (-not $match.Success) {
        return ""
    }
    $port = if ([string]::IsNullOrWhiteSpace($match.Groups["port"].Value)) {
        "3306"
    } else {
        $match.Groups["port"].Value
    }
    return "$($match.Groups['host'].Value.ToLowerInvariant())|$port|$($match.Groups['database'].Value)"
}

function Get-MaskedFlywayUrl {
    param([string]$Value)
    if ([string]::IsNullOrWhiteSpace($Value)) {
        return ""
    }
    $maskedValue = $Value -replace "(?i)([?&](?:user|password)=)[^&]*", '$1***'
    return $maskedValue -replace "(?i)(jdbc:mysql://)[^/@]+@", '$1***@'
}

function Get-ManifestDocument {
    param(
        [object[]]$Documents,
        [string]$Kind,
        [string]$Name,
        [System.Collections.Generic.List[string]]$Failures
    )
    $matches = @($Documents | Where-Object {
        $_["kind"] -ceq $Kind -and $_["metadata"]?["name"] -ceq $Name
    })
    if ($matches.Count -ne 1) {
        Add-Failure -Failures $Failures -Message "rendered manifest must contain exactly one $Kind/$Name"
        return $null
    }
    return $matches[0]
}

function Get-ManifestImageCount {
    param($Value)

    $count = 0
    if ($Value -is [System.Collections.IDictionary]) {
        foreach ($key in $Value.Keys) {
            if ($key -ceq "image") {
                $count++
            }
            $count += Get-ManifestImageCount -Value $Value[$key]
        }
    } elseif ($Value -is [System.Collections.IList]) {
        foreach ($item in $Value) {
            $count += Get-ManifestImageCount -Value $item
        }
    }
    return $count
}

function Get-TextSha256 {
    param([string]$Text)
    $bytes = [System.Text.UTF8Encoding]::new($false).GetBytes($Text)
    return [Convert]::ToHexString(
        [System.Security.Cryptography.SHA256]::HashData($bytes)
    ).ToLowerInvariant()
}

function Normalize-Text {
    param([string]$Text)
    return (($Text -replace "`r`n", "`n").TrimEnd() + "`n")
}

$resolved = [ordered]@{
    ImageRegistry = Resolve-ReadinessValue -Primary $ImageRegistry -EnvName "CRYPTO_IMAGE_REGISTRY"
    ApiImageDigest = Resolve-ReadinessValue -Primary $ApiImageDigest -EnvName "CRYPTO_API_IMAGE_DIGEST"
    CollectorImageDigest = Resolve-ReadinessValue -Primary $CollectorImageDigest -EnvName "CRYPTO_COLLECTOR_IMAGE_DIGEST"
    FrontendImageDigest = Resolve-ReadinessValue -Primary $FrontendImageDigest -EnvName "CRYPTO_FRONTEND_IMAGE_DIGEST"
    CognitionPyImageDigest = Resolve-ReadinessValue -Primary $CognitionPyImageDigest -EnvName "CRYPTO_COGNITION_PY_IMAGE_DIGEST"
    MysqlMigratorImageDigest = Resolve-ReadinessValue -Primary $MysqlMigratorImageDigest -EnvName "CRYPTO_MYSQL_MIGRATOR_IMAGE_DIGEST"
    GitRepoUrl = Resolve-ReadinessValue -Primary $GitRepoUrl -EnvName "CRYPTO_GIT_REPO_URL"
    GitRevision = Resolve-ReadinessValue -Primary $GitRevision -EnvName "CRYPTO_GIT_REVISION"
    GitReleaseRef = Resolve-ReadinessValue -Primary $GitReleaseRef -EnvName "CRYPTO_GIT_RELEASE_REF"
    MysqlJdbcUrl = Resolve-ReadinessValue -Primary $MysqlJdbcUrl -EnvName "MYSQL_JDBC_URL"
    FlywayUrl = Resolve-ReadinessValue -Primary $FlywayUrl -EnvName "FLYWAY_URL"
    MysqlEgressCidr = Resolve-ReadinessValue -Primary $MysqlEgressCidr -EnvName "MYSQL_EGRESS_CIDR"
    MysqlMigrationUser = Resolve-ReadinessValue -Primary $MysqlMigrationUser -EnvName "MYSQL_MIGRATION_USER"
    MysqlMigrationDefiner = Resolve-ReadinessValue -Primary $MysqlMigrationDefiner -EnvName "MYSQL_MIGRATION_DEFINER"
    ClickHouseHost = Resolve-ReadinessValue -Primary $ClickHouseHost -EnvName "CLICKHOUSE_HOST"
    ClickHouseEgressCidr = Resolve-ReadinessValue -Primary $ClickHouseEgressCidr -EnvName "CLICKHOUSE_EGRESS_CIDR"
    RedisHost = Resolve-ReadinessValue -Primary $RedisHost -EnvName "REDIS_HOST"
    RedisEgressCidr = Resolve-ReadinessValue -Primary $RedisEgressCidr -EnvName "REDIS_EGRESS_CIDR"
    KafkaBootstrapServers = Resolve-ReadinessValue -Primary $KafkaBootstrapServers -EnvName "KAFKA_BOOTSTRAP_SERVERS"
    KafkaEgressCidr = Resolve-ReadinessValue -Primary $KafkaEgressCidr -EnvName "KAFKA_EGRESS_CIDR"
    PostgresHost = Resolve-ReadinessValue -Primary $PostgresHost -EnvName "POSTGRES_HOST"
    PostgresEgressCidr = Resolve-ReadinessValue -Primary $PostgresEgressCidr -EnvName "POSTGRES_EGRESS_CIDR"
    IngressHost = Resolve-ReadinessValue -Primary $IngressHost -EnvName "CRYPTO_INGRESS_HOST"
    ModelArtifactsRwxStorageClass = Resolve-ReadinessValue -Primary $ModelArtifactsRwxStorageClass -EnvName "MODEL_ARTIFACTS_RWX_STORAGE_CLASS"
    CorsAllowedOrigins = Resolve-ReadinessValue -Primary $CorsAllowedOrigins -EnvName "CORS_ALLOWED_ORIGINS"
    CollectorCorsAllowedOrigins = Resolve-ReadinessValue -Primary $CollectorCorsAllowedOrigins -EnvName "COLLECTOR_CORS_ALLOWED_ORIGINS"
    MysqlUseSsl = Resolve-ReadinessValue -Primary $MysqlUseSsl -EnvName "MYSQL_USE_SSL"
    AlertNotificationRetryEnabled = Resolve-ReadinessValue -Primary $AlertNotificationRetryEnabled -EnvName "ALERT_NOTIFICATION_RETRY_ENABLED" -Default "true"
    AlertNotificationDigestEnabled = Resolve-ReadinessValue -Primary $AlertNotificationDigestEnabled -EnvName "ALERT_NOTIFICATION_DIGEST_ENABLED" -Default "false"
    AlertWebhookEnabled = Resolve-ReadinessValue -Primary $AlertWebhookEnabled -EnvName "ALERT_WEBHOOK_ENABLED" -Default "false"
    AlertEmailEnabled = Resolve-ReadinessValue -Primary $AlertEmailEnabled -EnvName "ALERT_EMAIL_ENABLED" -Default "false"
    AlertTelegramEnabled = Resolve-ReadinessValue -Primary $AlertTelegramEnabled -EnvName "ALERT_TELEGRAM_ENABLED" -Default "false"
    AlertTelegramApiBaseUrl = Resolve-ReadinessValue -Primary $AlertTelegramApiBaseUrl -EnvName "ALERT_TELEGRAM_API_BASE_URL" -Default "https://api.telegram.org"
}

$failures = New-Object System.Collections.Generic.List[string]

if (-not (Test-Path $OverlayPath)) {
    Add-Failure -Failures $failures -Message "overlay path not found: $OverlayPath"
}
if (-not $MaterializeOnly -and -not (Test-Path $GitOpsPath)) {
    Add-Failure -Failures $failures -Message "gitops path not found: $GitOpsPath"
}
if ([string]::IsNullOrWhiteSpace($resolved.ImageRegistry)) {
    Add-Failure -Failures $failures -Message "CRYPTO_IMAGE_REGISTRY is blank"
} elseif ($resolved.ImageRegistry -notmatch "^[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?(?::[0-9]{1,5})?(?:/[a-z0-9]+(?:[._-][a-z0-9]+)*)*$" -or
    $resolved.ImageRegistry -match "example\.com|\$\{") {
    Add-Failure -Failures $failures -Message "CRYPTO_IMAGE_REGISTRY is not a valid lowercase OCI repository prefix"
}

Test-ImageDigest -Name "CRYPTO_API_IMAGE_DIGEST" -Value $resolved.ApiImageDigest -Failures $failures
Test-ImageDigest -Name "CRYPTO_COLLECTOR_IMAGE_DIGEST" -Value $resolved.CollectorImageDigest -Failures $failures
Test-ImageDigest -Name "CRYPTO_FRONTEND_IMAGE_DIGEST" -Value $resolved.FrontendImageDigest -Failures $failures
Test-ImageDigest -Name "CRYPTO_COGNITION_PY_IMAGE_DIGEST" -Value $resolved.CognitionPyImageDigest -Failures $failures
Test-ImageDigest -Name "CRYPTO_MYSQL_MIGRATOR_IMAGE_DIGEST" -Value $resolved.MysqlMigratorImageDigest -Failures $failures
Test-MysqlJdbcUrl -Name "MYSQL_JDBC_URL" -Value $resolved.MysqlJdbcUrl -Failures $failures
Test-MysqlJdbcUrl -Name "FLYWAY_URL" -Value $resolved.FlywayUrl -Failures $failures
$apiMysqlEndpoint = Get-MysqlJdbcEndpoint -Value $resolved.MysqlJdbcUrl
$flywayMysqlEndpoint = Get-MysqlJdbcEndpoint -Value $resolved.FlywayUrl
if ([string]::IsNullOrWhiteSpace($apiMysqlEndpoint) -or
    $apiMysqlEndpoint -cne $flywayMysqlEndpoint) {
    Add-Failure -Failures $failures -Message "MYSQL_JDBC_URL and FLYWAY_URL must target the same host, port, and database"
}
if (-not (Test-BoundedIpv4Cidr -Value $resolved.MysqlEgressCidr)) {
    Add-Failure -Failures $failures -Message "MYSQL_EGRESS_CIDR must be an explicit network-aligned IPv4 CIDR between /16 and /32"
}
if ($resolved.MysqlMigrationUser -notmatch "^[A-Za-z0-9_]{1,32}$" -or
    $resolved.MysqlMigrationUser -eq "crypto_app" -or
    $resolved.MysqlMigrationUser -eq "root") {
    Add-Failure -Failures $failures -Message "MYSQL_MIGRATION_USER must be a dedicated valid MySQL user name"
}
if ($resolved.MysqlMigrationDefiner -notmatch "^[A-Za-z0-9_]{1,32}@[A-Za-z0-9_.:%-]{1,255}$" -or
    -not $resolved.MysqlMigrationDefiner.StartsWith("$($resolved.MysqlMigrationUser)@", [System.StringComparison]::OrdinalIgnoreCase)) {
    Add-Failure -Failures $failures -Message "MYSQL_MIGRATION_DEFINER must contain MYSQL_MIGRATION_USER and its managed MySQL account host"
}
Test-ExternalDnsHost -Name "CLICKHOUSE_HOST" -Value $resolved.ClickHouseHost -Failures $failures
Test-ExternalDnsHost -Name "REDIS_HOST" -Value $resolved.RedisHost -Failures $failures
Test-ExternalDnsHost -Name "POSTGRES_HOST" -Value $resolved.PostgresHost -Failures $failures
Test-KafkaBootstrapServers -Value $resolved.KafkaBootstrapServers -Failures $failures
foreach ($dependencyCidr in @(
    "ClickHouseEgressCidr",
    "RedisEgressCidr",
    "KafkaEgressCidr",
    "PostgresEgressCidr"
)) {
    if (-not (Test-BoundedIpv4Cidr -Value $resolved[$dependencyCidr])) {
        Add-Failure -Failures $failures -Message "$dependencyCidr must be an explicit network-aligned IPv4 CIDR between /16 and /32"
    }
}
if ($resolved.IngressHost -notmatch "^[a-z0-9](?:[a-z0-9.-]*[a-z0-9])$" -or
    $resolved.IngressHost -notmatch "\." -or
    $resolved.IngressHost -match "(?:^|\.)(?:localhost|local)(?:\.|$)|example") {
    Add-Failure -Failures $failures -Message "CRYPTO_INGRESS_HOST must be a non-placeholder lowercase DNS hostname"
}
if ($resolved.ModelArtifactsRwxStorageClass -notmatch "^[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?$" -or
    $resolved.ModelArtifactsRwxStorageClass -match "example|placeholder") {
    Add-Failure -Failures $failures -Message "MODEL_ARTIFACTS_RWX_STORAGE_CLASS must be an explicit storage class name"
}
Test-CorsOrigins -Name "CORS_ALLOWED_ORIGINS" -Value $resolved.CorsAllowedOrigins -Failures $failures
Test-CorsOrigins -Name "COLLECTOR_CORS_ALLOWED_ORIGINS" -Value $resolved.CollectorCorsAllowedOrigins -Failures $failures
if ($resolved.MysqlUseSsl -ne "true") {
    Add-Failure -Failures $failures -Message "MYSQL_USE_SSL must be true for production readiness"
}
foreach ($booleanSetting in @(
    "AlertNotificationRetryEnabled",
    "AlertNotificationDigestEnabled",
    "AlertWebhookEnabled",
    "AlertEmailEnabled",
    "AlertTelegramEnabled"
)) {
    Test-BooleanValue -Name $booleanSetting -Value $resolved[$booleanSetting] -Failures $failures
}
Test-SingleLineValue -Name "ALERT_TELEGRAM_API_BASE_URL" -Value $resolved.AlertTelegramApiBaseUrl -Failures $failures
$telegramUri = $null
if (-not [uri]::TryCreate($resolved.AlertTelegramApiBaseUrl, [System.UriKind]::Absolute, [ref]$telegramUri) -or
    $telegramUri.Scheme -ne "https" -or
    -not [string]::IsNullOrEmpty($telegramUri.UserInfo) -or
    -not [string]::IsNullOrEmpty($telegramUri.Query) -or
    -not [string]::IsNullOrEmpty($telegramUri.Fragment)) {
    Add-Failure -Failures $failures -Message "ALERT_TELEGRAM_API_BASE_URL must be an https URL without userinfo, query, or fragment"
}

$bundleRepoPath = [System.IO.Path]::GetRelativePath($repoRoot, $BundlePath).Replace("\", "/")
if ($bundleRepoPath.StartsWith("../") -or $bundleRepoPath -ne "deploy/releases/prod/manifests.yaml") {
    Add-Failure -Failures $failures -Message "BundlePath must resolve to deploy/releases/prod/manifests.yaml inside the repository"
}

$approvedApiOciReceipt = $null
if (-not $MaterializeOnly) {
    $receiptPath = Resolve-ReadinessValue -Primary $ApiOciReleaseReceipt -EnvName "CRYPTO_API_OCI_RELEASE_RECEIPT"
    $receiptPin = Resolve-ReadinessValue -Primary $ApiOciReleaseReceiptSha256 -EnvName "CRYPTO_API_OCI_RELEASE_RECEIPT_SHA256"
    $approvedApiOciReceipt = Read-ApprovedApiOciReceipt -Path $receiptPath -ApprovedSha256 $receiptPin `
        -ReleaseDigest $resolved.ApiImageDigest -Failures $failures
    Test-SingleLineValue -Name "CRYPTO_GIT_REPO_URL" -Value $resolved.GitRepoUrl -Failures $failures
    if ([string]::IsNullOrWhiteSpace($resolved.GitRepoUrl) -or $resolved.GitRepoUrl -notmatch "^https://") {
        Add-Failure -Failures $failures -Message "CRYPTO_GIT_REPO_URL must be a production https URL"
    } elseif ($resolved.GitRepoUrl -match "example\.com|\$\{|^https://[^/@]+@|[?#]") {
        Add-Failure -Failures $failures -Message "CRYPTO_GIT_REPO_URL contains a placeholder, userinfo, query, or fragment"
    }
    if ($resolved.GitRevision -notmatch "^[0-9a-f]{40}$") {
        Add-Failure -Failures $failures -Message "CRYPTO_GIT_REVISION must be a full lowercase 40-character commit SHA"
    }
    Test-SingleLineValue -Name "CRYPTO_GIT_RELEASE_REF" -Value $resolved.GitReleaseRef -Failures $failures
    if ($resolved.GitReleaseRef -notmatch "^refs/tags/crypto-prod-v(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)(?:-[0-9a-z]+(?:[.-][0-9a-z]+)*)?$") {
        Add-Failure -Failures $failures -Message "CRYPTO_GIT_RELEASE_REF must be an explicit refs/tags/crypto-prod-v<semver> production tag"
    }
}

$rendered = ""
$gitOpsRendered = ""
$bundleSha256 = ""
$dryRunExitCode = -1
$dryRunOutput = ""

if ((Test-Path $OverlayPath) -and $failures.Count -eq 0) {
    $renderOutput = & kubectl kustomize $OverlayPath 2>&1
    if ($LASTEXITCODE -ne 0) {
        Add-Failure -Failures $failures -Message "kubectl kustomize failed: $($renderOutput -join ' ')"
    } else {
        $rendered = ($renderOutput -join [Environment]::NewLine)
        $replacements = [ordered]@{
            '${CRYPTO_IMAGE_REGISTRY}' = $resolved.ImageRegistry
            '${CRYPTO_API_IMAGE_DIGEST}' = $resolved.ApiImageDigest
            '${CRYPTO_COLLECTOR_IMAGE_DIGEST}' = $resolved.CollectorImageDigest
            '${CRYPTO_FRONTEND_IMAGE_DIGEST}' = $resolved.FrontendImageDigest
            '${CRYPTO_COGNITION_PY_IMAGE_DIGEST}' = $resolved.CognitionPyImageDigest
            '${CRYPTO_MYSQL_MIGRATOR_IMAGE_DIGEST}' = $resolved.MysqlMigratorImageDigest
            '${MYSQL_JDBC_URL}' = $resolved.MysqlJdbcUrl
            '${FLYWAY_URL}' = $resolved.FlywayUrl
            '${MYSQL_EGRESS_CIDR}' = $resolved.MysqlEgressCidr
            '${MYSQL_MIGRATION_DEFINER}' = $resolved.MysqlMigrationDefiner
            '${CLICKHOUSE_HOST}' = $resolved.ClickHouseHost
            '${CLICKHOUSE_EGRESS_CIDR}' = $resolved.ClickHouseEgressCidr
            '${REDIS_HOST}' = $resolved.RedisHost
            '${REDIS_EGRESS_CIDR}' = $resolved.RedisEgressCidr
            '${KAFKA_BOOTSTRAP_SERVERS}' = $resolved.KafkaBootstrapServers
            '${KAFKA_EGRESS_CIDR}' = $resolved.KafkaEgressCidr
            '${POSTGRES_HOST}' = $resolved.PostgresHost
            '${POSTGRES_EGRESS_CIDR}' = $resolved.PostgresEgressCidr
            '${CRYPTO_INGRESS_HOST}' = $resolved.IngressHost
            '${MODEL_ARTIFACTS_RWX_STORAGE_CLASS}' = $resolved.ModelArtifactsRwxStorageClass
            '${MYSQL_USE_SSL}' = $resolved.MysqlUseSsl
            '${CORS_ALLOWED_ORIGINS}' = $resolved.CorsAllowedOrigins
            '${COLLECTOR_CORS_ALLOWED_ORIGINS}' = $resolved.CollectorCorsAllowedOrigins
            '${ALERT_NOTIFICATION_RETRY_ENABLED}' = $resolved.AlertNotificationRetryEnabled
            '${ALERT_NOTIFICATION_DIGEST_ENABLED}' = $resolved.AlertNotificationDigestEnabled
            '${ALERT_WEBHOOK_ENABLED}' = $resolved.AlertWebhookEnabled
            '${ALERT_EMAIL_ENABLED}' = $resolved.AlertEmailEnabled
            '${ALERT_TELEGRAM_ENABLED}' = $resolved.AlertTelegramEnabled
            '${ALERT_TELEGRAM_API_BASE_URL}' = $resolved.AlertTelegramApiBaseUrl
        }
        foreach ($entry in $replacements.GetEnumerator()) {
            $rendered = Replace-Token -Text $rendered -Token $entry.Key -Value $entry.Value
        }
        $rendered = Normalize-Text -Text $rendered

        if ($rendered -match "\$\{[A-Z0-9_]+\}") {
            Add-Failure -Failures $failures -Message "rendered manifest contains unresolved placeholders"
        }
        if ($rendered -match "registry\.example\.com|example\.com|:latest(?:\s|$)") {
            Add-Failure -Failures $failures -Message "rendered manifest contains mutable/example image or URL"
        }

        if ($rendered -match "(?m)^kind:\s*Secret\s*$") {
            Add-Failure -Failures $failures -Message "rendered manifest must not contain Secret resources"
        }

        $documents = @()
        if ($failures.Count -eq 0) {
            $tmpManifest = [System.IO.Path]::GetTempFileName()
            try {
                [System.IO.File]::WriteAllText($tmpManifest, $rendered, [System.Text.UTF8Encoding]::new($false))
                $dryRun = & kubectl apply --dry-run=client --validate=strict -o json -f $tmpManifest 2>&1
                $dryRunExitCode = $LASTEXITCODE
                if ($dryRunExitCode -ne 0) {
                    $dryRunOutput = ($dryRun -join [Environment]::NewLine)
                    Add-Failure -Failures $failures -Message "kubectl client dry-run failed"
                } else {
                    $json = ($dryRun | Where-Object { $_ -is [string] }) -join "`n"
                    $validated = ConvertFrom-Json -InputObject $json -AsHashtable
                    $documents = @(
                        if ($validated["kind"] -ceq "List") { $validated["items"] } else { $validated }
                    )
                    $dryRunOutput = "kubectl client dry-run accepted $($documents.Count) resources"
                }
            } catch {
                $dryRunExitCode = 1
                $dryRunOutput = $_.Exception.Message
                Add-Failure -Failures $failures -Message "kubectl client dry-run failed"
            } finally {
                Remove-Item -LiteralPath $tmpManifest -ErrorAction SilentlyContinue
            }
        }
    }
}

if ($failures.Count -eq 0) {
    if (@($documents | Where-Object { $_["kind"] -ceq "Secret" }).Count -gt 0) {
        Add-Failure -Failures $failures -Message "rendered manifest must not contain Secret resources"
    }

    $deploymentReplicas = [ordered]@{}
    foreach ($deploymentName in @(
        "crypto-api",
        "crypto-collector",
        "crypto-frontend",
        "crypto-cognition-py"
    )) {
        $deploymentDocument = Get-ManifestDocument `
            -Documents $documents `
            -Kind "Deployment" `
            -Name $deploymentName `
            -Failures $failures
        if ($null -ne $deploymentDocument) {
            $deploymentSpec = $deploymentDocument["spec"]
            $replicas = ${deploymentSpec}?["replicas"]
            if ($null -eq $replicas) {
                Add-Failure -Failures $failures -Message "Deployment/$deploymentName missing replicas"
            } else {
                $deploymentReplicas[$deploymentName] = [int]$replicas
            }
            if ($deploymentName -ceq "crypto-api") {
                $strategy = ${deploymentSpec}?["strategy"]
                if ($null -eq $replicas -or [int]$replicas -ne 1 -or
                    ${strategy}?["type"] -cne "Recreate" -or $null -ne ${strategy}?["rollingUpdate"]) {
                    Add-Failure -Failures $failures -Message "Deployment/crypto-api requires one replica and Recreate strategy"
                }
            }
        }
    }

    $expectedHpas = [ordered]@{
        "crypto-api-hpa" = "crypto-api"
        "crypto-collector-hpa" = "crypto-collector"
        "crypto-frontend-hpa" = "crypto-frontend"
    }
    $renderedHpaNames = @(
        $documents | Where-Object { $_["kind"] -ceq "HorizontalPodAutoscaler" } |
            ForEach-Object { $_["metadata"]?["name"] }
    )
    $actualHpaSet = (@($renderedHpaNames | Sort-Object) -join "`n")
    $requiredHpaSet = (@($expectedHpas.Keys | Sort-Object) -join "`n")
    if ($actualHpaSet -cne $requiredHpaSet) {
        Add-Failure -Failures $failures -Message "rendered manifest HPA set differs from the required production set"
    }
    foreach ($hpaName in $expectedHpas.Keys) {
        $hpaDocument = Get-ManifestDocument `
            -Documents $documents `
            -Kind "HorizontalPodAutoscaler" `
            -Name $hpaName `
            -Failures $failures
        if ($null -eq $hpaDocument) {
            continue
        }
        $hpaSpec = $hpaDocument["spec"]
        $target = ${hpaSpec}?["scaleTargetRef"]
        $min = ${hpaSpec}?["minReplicas"]
        $max = ${hpaSpec}?["maxReplicas"]
        $expectedTarget = $expectedHpas[$hpaName]
        if (${target}?["name"] -cne $expectedTarget -or
            ${target}?["kind"] -cne "Deployment" -or ${target}?["apiVersion"] -cne "apps/v1") {
            Add-Failure -Failures $failures -Message "HPA $hpaName must target Deployment/$expectedTarget"
        }
        if ($null -eq $min -or $null -eq $max) {
            Add-Failure -Failures $failures -Message "HPA $hpaName missing min/max replicas"
        } elseif ([int]$max -lt [int]$min) {
            Add-Failure -Failures $failures -Message "HPA $hpaName maxReplicas < minReplicas"
        } elseif ($expectedTarget -ceq "crypto-api" -and ([int]$min -ne 1 -or [int]$max -ne 1)) {
            Add-Failure -Failures $failures -Message "HPA $hpaName requires minReplicas and maxReplicas both equal to 1"
        } elseif ($deploymentReplicas.Contains($expectedTarget)) {
            $replicas = [int]$deploymentReplicas[$expectedTarget]
            if ($replicas -lt [int]$min -or $replicas -gt [int]$max) {
                Add-Failure -Failures $failures -Message "Deployment/$expectedTarget replicas must be within HPA $hpaName bounds"
            }
        }
    }

    $expectedImages = @(
        [ordered]@{ Kind = "Deployment"; Name = "crypto-api"; Container = "crypto-api"; Image = "$($resolved.ImageRegistry)/crypto-api@$($resolved.ApiImageDigest)" },
        [ordered]@{ Kind = "Deployment"; Name = "crypto-collector"; Container = "crypto-collector"; Image = "$($resolved.ImageRegistry)/crypto-collector@$($resolved.CollectorImageDigest)" },
        [ordered]@{ Kind = "Deployment"; Name = "crypto-frontend"; Container = "crypto-frontend"; Image = "$($resolved.ImageRegistry)/crypto-frontend@$($resolved.FrontendImageDigest)" },
        [ordered]@{ Kind = "Deployment"; Name = "crypto-cognition-py"; Container = "crypto-cognition-py"; Image = "$($resolved.ImageRegistry)/crypto-cognition-py@$($resolved.CognitionPyImageDigest)" },
        [ordered]@{ Kind = "Job"; Name = "crypto-mysql-migrator"; Container = "migrator"; Image = "$($resolved.ImageRegistry)/crypto-mysql-migrator@$($resolved.MysqlMigratorImageDigest)" }
    )
    foreach ($expectedImage in $expectedImages) {
        $resourceDocument = Get-ManifestDocument `
            -Documents $documents `
            -Kind $expectedImage.Kind `
            -Name $expectedImage.Name `
            -Failures $failures
        $containers = @(${resourceDocument}?["spec"]?["template"]?["spec"]?["containers"] |
            Where-Object { $null -ne $_ -and $_["name"] -ceq $expectedImage.Container })
        if ($containers.Count -ne 1 -or $containers[0]["image"] -cne $expectedImage.Image) {
            Add-Failure -Failures $failures -Message "$($expectedImage.Kind)/$($expectedImage.Name) container $($expectedImage.Container) must use its assigned immutable image"
        }
    }
    if ((Get-ManifestImageCount -Value $documents) -ne $expectedImages.Count) {
        Add-Failure -Failures $failures -Message "rendered manifest image set differs from the required production workload set"
    }

    if ($failures.Count -eq 0) {
        $renderedBytes = [System.Text.UTF8Encoding]::new($false).GetBytes($rendered)
        $bundleSha256 = Get-TextSha256 -Text $rendered

        if ($MaterializeOnly) {
            $bundleDirectory = Split-Path -Parent $BundlePath
            if (-not (Test-Path $bundleDirectory)) {
                New-Item -ItemType Directory -Path $bundleDirectory -Force | Out-Null
            }
            $lockPath = "$BundlePath.lock"
            $tempBundlePath = "$BundlePath.$runId.tmp"
            $lockStream = $null
            try {
                $lockStream = [System.IO.File]::Open(
                    $lockPath,
                    [System.IO.FileMode]::OpenOrCreate,
                    [System.IO.FileAccess]::ReadWrite,
                    [System.IO.FileShare]::None
                )
                [System.IO.File]::WriteAllBytes($tempBundlePath, $renderedBytes)
                $persistedTemp = [System.IO.File]::ReadAllText(
                    $tempBundlePath,
                    [System.Text.UTF8Encoding]::new($false, $true)
                )
                if ($persistedTemp -cne $rendered -or
                    (Get-TextSha256 -Text $persistedTemp) -cne $bundleSha256) {
                    Add-Failure -Failures $failures -Message "temporary production bundle bytes differ from the verified render"
                } else {
                    $persistedDryRun = & kubectl apply --dry-run=client --validate=strict -f $tempBundlePath 2>&1
                    if ($LASTEXITCODE -ne 0) {
                        Add-Failure -Failures $failures -Message "persisted production bundle failed client dry-run"
                    }
                }
                if ($failures.Count -eq 0) {
                    [System.IO.File]::Move($tempBundlePath, $BundlePath, $true)
                    $persistedBundle = [System.IO.File]::ReadAllText(
                        $BundlePath,
                        [System.Text.UTF8Encoding]::new($false, $true)
                    )
                    if ($persistedBundle -cne $rendered -or
                        (Get-TextSha256 -Text $persistedBundle) -cne $bundleSha256) {
                        Add-Failure -Failures $failures -Message "materialized production bundle bytes differ from the verified render"
                    }
                }
            } finally {
                if ($null -ne $lockStream) {
                    $lockStream.Dispose()
                }
                Remove-Item -LiteralPath $tempBundlePath -ErrorAction SilentlyContinue
                Remove-Item -LiteralPath $lockPath -ErrorAction SilentlyContinue
            }
        }
    }
}

if (-not $MaterializeOnly -and $failures.Count -eq 0) {
    $peeledReleaseRef = "$($resolved.GitReleaseRef)^{}"
    $remoteRefs = & git ls-remote $resolved.GitRepoUrl $resolved.GitReleaseRef $peeledReleaseRef 2>&1
    if ($LASTEXITCODE -ne 0) {
        Add-Failure -Failures $failures -Message "configured production release tag is unavailable from the remote repository"
    } else {
        $directCandidates = New-Object System.Collections.Generic.List[string]
        $peeledCandidates = New-Object System.Collections.Generic.List[string]
        foreach ($remoteLine in @($remoteRefs)) {
            $remoteMatch = [regex]::Match(
                "$remoteLine",
                "^([0-9a-f]{40})\s+(.+)$"
            )
            if (-not $remoteMatch.Success) {
                continue
            }
            if ($remoteMatch.Groups[2].Value -ceq $resolved.GitReleaseRef) {
                $directCandidates.Add($remoteMatch.Groups[1].Value)
            } elseif ($remoteMatch.Groups[2].Value -ceq $peeledReleaseRef) {
                $peeledCandidates.Add($remoteMatch.Groups[1].Value)
            }
        }
        $remoteReleaseRevision = if ($peeledCandidates.Count -eq 1) {
            $peeledCandidates[0]
        } elseif ($peeledCandidates.Count -eq 0 -and $directCandidates.Count -eq 1) {
            $directCandidates[0]
        } else {
            ""
        }
        if ([string]::IsNullOrWhiteSpace($remoteReleaseRevision) -or
            $remoteReleaseRevision -cne $resolved.GitRevision) {
            Add-Failure -Failures $failures -Message "CRYPTO_GIT_REVISION must equal the commit selected by CRYPTO_GIT_RELEASE_REF in the configured remote"
        }
    }

    $committedOutput = & git -C $repoRoot show "$($resolved.GitRevision):$bundleRepoPath" 2>&1
    if ($LASTEXITCODE -ne 0) {
        Add-Failure -Failures $failures -Message "committed production bundle is unavailable at the requested revision"
    } else {
        $committedBundle = Normalize-Text -Text ($committedOutput -join [Environment]::NewLine)
        if ($committedBundle -cne $rendered) {
            Add-Failure -Failures $failures -Message "committed production bundle differs from the verified render"
        }
    }

    $releaseKustomizationPath = "deploy/releases/prod/kustomization.yaml"
    $releaseKustomizationOutput = & git -C $repoRoot show "$($resolved.GitRevision):$releaseKustomizationPath" 2>&1
    $expectedReleaseKustomization = Normalize-Text -Text @"
apiVersion: kustomize.config.k8s.io/v1beta1
kind: Kustomization
resources:
  - manifests.yaml
"@
    if ($LASTEXITCODE -ne 0 -or
        (Normalize-Text -Text ($releaseKustomizationOutput -join [Environment]::NewLine)) -cne $expectedReleaseKustomization) {
        Add-Failure -Failures $failures -Message "committed release kustomization must reference only manifests.yaml"
    }

    if ($failures.Count -eq 0) {
        $gitOpsRepoPath = [System.IO.Path]::GetRelativePath($repoRoot, $GitOpsPath).Replace("\", "/")
        if ($gitOpsRepoPath -ne "deploy/gitops/argocd-app.yaml") {
            Add-Failure -Failures $failures -Message "GitOpsPath must resolve to deploy/gitops/argocd-app.yaml"
        } else {
            $gitOpsTemplateOutput = & git -C $repoRoot show "$($resolved.GitRevision):$gitOpsRepoPath" 2>&1
            if ($LASTEXITCODE -ne 0) {
                Add-Failure -Failures $failures -Message "committed GitOps template is unavailable at the requested revision"
            } else {
                $gitOpsTemplate = Normalize-Text -Text ($gitOpsTemplateOutput -join [Environment]::NewLine)
                if ($gitOpsTemplate.Split('${CRYPTO_GIT_REPO_URL}').Count -ne 2 -or
                    $gitOpsTemplate.Split('${CRYPTO_GIT_REVISION}').Count -ne 2 -or
                    $gitOpsTemplate -notmatch "(?m)^kind:\s*Application\s*$" -or
                    $gitOpsTemplate -notmatch "(?m)^\s*name:\s*crypto-prod\s*$" -or
                    $gitOpsTemplate -notmatch "(?m)^\s*namespace:\s*argocd\s*$" -or
                    $gitOpsTemplate -notmatch "(?m)^\s*path:\s*deploy/releases/prod\s*$" -or
                    $gitOpsTemplate -notmatch "(?m)^\s*server:\s*https://kubernetes.default.svc\s*$" -or
                    $gitOpsTemplate -notmatch "(?m)^\s*namespace:\s*crypto\s*$") {
                    Add-Failure -Failures $failures -Message "committed GitOps template violates the production Application contract"
                } else {
                    $gitOpsRendered = Replace-Token -Text $gitOpsTemplate -Token '${CRYPTO_GIT_REPO_URL}' -Value $resolved.GitRepoUrl
                    $gitOpsRendered = Replace-Token -Text $gitOpsRendered -Token '${CRYPTO_GIT_REVISION}' -Value $resolved.GitRevision
                    $gitOpsRendered = Normalize-Text -Text $gitOpsRendered
                    $repoPattern = "(?m)^\s*repoURL:\s*$([regex]::Escape($resolved.GitRepoUrl))\s*$"
                    $revisionPattern = "(?m)^\s*targetRevision:\s*$([regex]::Escape($resolved.GitRevision))\s*$"
                    if ($gitOpsRendered -match "\$\{[A-Z0-9_]+\}" -or
                        $gitOpsRendered -notmatch $repoPattern -or
                        $gitOpsRendered -notmatch $revisionPattern) {
                        Add-Failure -Failures $failures -Message "GitOps application does not target the verified repository and revision"
                    }
                }
            }
        }
    }

    if ($failures.Count -eq 0) {
        $gitOpsValidationDir = Join-Path ([System.IO.Path]::GetTempPath()) "crypto-argocd-$runId"
        New-Item -ItemType Directory -Path $gitOpsValidationDir -Force | Out-Null
        try {
            [System.IO.File]::WriteAllText(
                (Join-Path $gitOpsValidationDir "application.yaml"),
                $gitOpsRendered,
                [System.Text.UTF8Encoding]::new($false)
            )
            [System.IO.File]::WriteAllText(
                (Join-Path $gitOpsValidationDir "kustomization.yaml"),
                "resources:`n  - application.yaml`n",
                [System.Text.UTF8Encoding]::new($false)
            )
            $gitOpsValidation = & kubectl kustomize $gitOpsValidationDir 2>&1
            if ($LASTEXITCODE -ne 0) {
                Add-Failure -Failures $failures -Message "generated GitOps Application failed YAML validation"
            }
        } finally {
            Remove-Item -LiteralPath $gitOpsValidationDir -Recurse -Force -ErrorAction SilentlyContinue
        }
    }

    if ($failures.Count -eq 0) {
        [System.IO.File]::WriteAllText($gitOpsOutputPath, $gitOpsRendered, [System.Text.UTF8Encoding]::new($false))
    }
}

$success = $failures.Count -eq 0
$masked = [ordered]@{
    ImageRegistry = $resolved.ImageRegistry
    ApiImageDigest = $resolved.ApiImageDigest
    CollectorImageDigest = $resolved.CollectorImageDigest
    FrontendImageDigest = $resolved.FrontendImageDigest
    CognitionPyImageDigest = $resolved.CognitionPyImageDigest
    MysqlMigratorImageDigest = $resolved.MysqlMigratorImageDigest
    GitRepoUrl = $resolved.GitRepoUrl
    GitRevision = $resolved.GitRevision
    GitReleaseRef = $resolved.GitReleaseRef
    MysqlJdbcUrl = Get-MaskedFlywayUrl -Value $resolved.MysqlJdbcUrl
    FlywayUrl = Get-MaskedFlywayUrl -Value $resolved.FlywayUrl
    MysqlEgressCidr = $resolved.MysqlEgressCidr
    MysqlMigrationUser = $resolved.MysqlMigrationUser
    MysqlMigrationDefiner = $resolved.MysqlMigrationDefiner
    ClickHouseHost = $resolved.ClickHouseHost
    ClickHouseEgressCidr = $resolved.ClickHouseEgressCidr
    RedisHost = $resolved.RedisHost
    RedisEgressCidr = $resolved.RedisEgressCidr
    KafkaBootstrapServers = $resolved.KafkaBootstrapServers
    KafkaEgressCidr = $resolved.KafkaEgressCidr
    PostgresHost = $resolved.PostgresHost
    PostgresEgressCidr = $resolved.PostgresEgressCidr
    IngressHost = $resolved.IngressHost
    ModelArtifactsRwxStorageClass = $resolved.ModelArtifactsRwxStorageClass
    CorsAllowedOrigins = $resolved.CorsAllowedOrigins
    CollectorCorsAllowedOrigins = $resolved.CollectorCorsAllowedOrigins
    MysqlUseSsl = $resolved.MysqlUseSsl
}

$result = [ordered]@{
    generatedAt = (Get-Date).ToString("o")
    success = $success
    materializeOnly = [bool]$MaterializeOnly
    overlayPath = "$OverlayPath"
    bundlePath = "$BundlePath"
    bundleSha256 = $bundleSha256
    apiOciRelease = $approvedApiOciReceipt
    gitOpsTemplatePath = "$GitOpsPath"
    gitOpsOutputPath = if ($MaterializeOnly) { "" } else { "$gitOpsOutputPath" }
    dryRunExitCode = $dryRunExitCode
    failures = @($failures)
    inputs = $masked
}
$result | ConvertTo-Json -Depth 6 | Out-File -FilePath $jsonPath -Encoding utf8

$lines = @(
    "# Kubernetes Production Readiness Report ($timestamp)",
    "",
    "- Success: $success",
    "- MaterializeOnly: $([bool]$MaterializeOnly)",
    "- Overlay: $OverlayPath",
    "- Bundle: $BundlePath",
    "- BundleSHA256: $bundleSha256",
    "- DryRunExitCode: $dryRunExitCode",
    "",
    "## Inputs",
    "| Key | Value |",
    "| --- | --- |"
)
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
if (-not $MaterializeOnly -and (Test-Path $gitOpsOutputPath)) {
    $lines += "- argocd: $gitOpsOutputPath"
}

$lines -join [Environment]::NewLine | Out-File -FilePath $mdPath -Encoding utf8

Write-Host "[k8s-readiness] report generated:"
Write-Host "  $jsonPath"
Write-Host "  $mdPath"
if ($success) {
    Write-Host "  bundle: $BundlePath ($bundleSha256)"
}

if (-not $success) {
    exit 1
}
