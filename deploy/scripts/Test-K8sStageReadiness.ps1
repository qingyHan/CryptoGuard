param(
    [Parameter(Mandatory = $true)][string]$OutputPath,
    [string]$OverlayPath = "deploy/k8s/overlays/stage",
    [Parameter(Mandatory = $true)][string]$ImageRegistry,
    [Parameter(Mandatory = $true)][string]$ApiImageDigest,
    [Parameter(Mandatory = $true)][string]$CollectorImageDigest,
    [Parameter(Mandatory = $true)][string]$FrontendImageDigest,
    [Parameter(Mandatory = $true)][string]$CognitionPyImageDigest,
    [Parameter(Mandatory = $true)][string]$MysqlMigratorImageDigest,
    [Parameter(Mandatory = $true)][string]$MysqlJdbcUrl,
    [Parameter(Mandatory = $true)][string]$FlywayUrl,
    [Parameter(Mandatory = $true)][string]$MysqlEgressCidr,
    [Parameter(Mandatory = $true)][string]$MysqlMigrationDefiner,
    [Parameter(Mandatory = $true)][string]$ClickHouseHost,
    [Parameter(Mandatory = $true)][string]$ClickHouseEgressCidr,
    [Parameter(Mandatory = $true)][string]$RedisHost,
    [Parameter(Mandatory = $true)][string]$RedisEgressCidr,
    [Parameter(Mandatory = $true)][string]$KafkaBootstrapServers,
    [Parameter(Mandatory = $true)][string]$KafkaEgressCidr,
    [Parameter(Mandatory = $true)][string]$PostgresHost,
    [Parameter(Mandatory = $true)][string]$PostgresEgressCidr,
    [Parameter(Mandatory = $true)][string]$IngressHost,
    [Parameter(Mandatory = $true)][string]$ModelArtifactsRwxStorageClass,
    [Parameter(Mandatory = $true)][string]$CorsAllowedOrigins,
    [Parameter(Mandatory = $true)][string]$CollectorCorsAllowedOrigins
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

function Assert-Value {
    param([string]$Name, [string]$Value)
    if ([string]::IsNullOrWhiteSpace($Value) -or $Value -match '\$\{|example\.com|localhost|[\x00-\x1F\x7F]') {
        throw "$Name is blank, unsafe, or contains a placeholder"
    }
}

function Assert-Digest {
    param([string]$Name, [string]$Value)
    if ($Value -notmatch '^sha256:[0-9a-f]{64}$') {
        throw "$Name must be a lowercase sha256 digest"
    }
}

function Assert-MysqlJdbcUrl {
    param([string]$Name, [string]$Value)
    Assert-Value $Name $Value
    if ($Value -match '#' -or
        $Value -notmatch '(?i)^jdbc:mysql://' -or
        $Value -match '(?i)(?:[?&](?:user|password)=|jdbc:mysql://[^/?#]*@)') {
        throw "$Name must be a credential-free jdbc:mysql URL without a fragment"
    }
    $endpoint = [regex]::Match(
        $Value,
        '(?i)^jdbc:mysql://(?<host>[^/:?#]+)(?::(?<port>[0-9]+))?/(?<database>[A-Za-z0-9_]+)(?:[?][^#]*)?$'
    )
    if (-not $endpoint.Success) {
        throw "$Name must contain one valid MySQL hostname, optional TCP port, and database name"
    }
    $hostName = $endpoint.Groups['host'].Value
    if ($hostName.Length -gt 253 -or
        $hostName -notmatch '(?i)^[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?$' -or
        @($hostName.Split('.') | Where-Object {
            $_.Length -eq 0 -or $_.Length -gt 63 -or
            $_ -notmatch '(?i)^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?$'
        }).Count -gt 0) {
        throw "$Name contains an invalid MySQL DNS hostname"
    }
    $port = 3306
    if (-not [string]::IsNullOrWhiteSpace($endpoint.Groups['port'].Value) -and
        (-not [int]::TryParse($endpoint.Groups['port'].Value, [ref]$port) -or $port -ne 3306)) {
        throw "$Name must use MySQL TCP port 3306"
    }
    $sslModes = [regex]::Matches($Value, '(?i)(?:[?&])sslMode=([^&#]*)')
    if ($sslModes.Count -ne 1 -or $sslModes[0].Groups[1].Value -cne 'VERIFY_IDENTITY') {
        throw "$Name must set exactly one sslMode=VERIFY_IDENTITY"
    }
    if ($Value -match '(?i)[?&](?:useSSL=false|allowPublicKeyRetrieval=true)(?:&|$)') {
        throw "$Name must not disable or weaken TLS authentication"
    }
    return "$($hostName.ToLowerInvariant()):$port/$($endpoint.Groups['database'].Value)"
}

function Assert-Cidr {
    param([string]$Name, [string]$Value)
    $match = [regex]::Match($Value, '^(?<a>\d{1,3})\.(?<b>\d{1,3})\.(?<c>\d{1,3})\.(?<d>\d{1,3})/(?<p>\d{1,2})$')
    if (-not $match.Success) { throw "$Name must be an IPv4 CIDR" }
    $octets = @('a', 'b', 'c', 'd') | ForEach-Object { [int]$match.Groups[$_].Value }
    $prefix = [int]$match.Groups['p'].Value
    if (($octets | Where-Object { $_ -gt 255 }).Count -gt 0 -or $prefix -lt 16 -or $prefix -gt 32) {
        throw "$Name must be a bounded IPv4 CIDR between /16 and /32"
    }
    $address = (($octets[0] -shl 24) -bor ($octets[1] -shl 16) -bor ($octets[2] -shl 8) -bor $octets[3])
    $hostBits = 32 - $prefix
    if ($hostBits -gt 0 -and ($address -band ((1L -shl $hostBits) - 1)) -ne 0) {
        throw "$Name must be network-aligned"
    }
}

$OverlayPath = Resolve-RepoPath $OverlayPath
$OutputPath = Resolve-RepoPath $OutputPath
$reportsRoot = Resolve-RepoPath "deploy/reports"
if (-not (Test-Path $OverlayPath)) { throw "stage overlay not found: $OverlayPath" }
$outputRelativeToReports = [System.IO.Path]::GetRelativePath($reportsRoot, $OutputPath)
if ($outputRelativeToReports -eq "." -or
    $outputRelativeToReports.StartsWith("..$([System.IO.Path]::DirectorySeparatorChar)") -or
    [System.IO.Path]::IsPathRooted($outputRelativeToReports)) {
    throw "OutputPath must be a file under deploy/reports and must not replace a GitOps source"
}

Assert-Value 'CRYPTO_STAGE_IMAGE_REGISTRY' $ImageRegistry
foreach ($item in @{
    CRYPTO_STAGE_API_IMAGE_DIGEST = $ApiImageDigest
    CRYPTO_STAGE_COLLECTOR_IMAGE_DIGEST = $CollectorImageDigest
    CRYPTO_STAGE_FRONTEND_IMAGE_DIGEST = $FrontendImageDigest
    CRYPTO_STAGE_COGNITION_PY_IMAGE_DIGEST = $CognitionPyImageDigest
    CRYPTO_STAGE_MYSQL_MIGRATOR_IMAGE_DIGEST = $MysqlMigratorImageDigest
}.GetEnumerator()) { Assert-Digest $item.Key $item.Value }
foreach ($item in @{
    STAGE_MYSQL_EGRESS_CIDR = $MysqlEgressCidr
    STAGE_CLICKHOUSE_EGRESS_CIDR = $ClickHouseEgressCidr
    STAGE_REDIS_EGRESS_CIDR = $RedisEgressCidr
    STAGE_KAFKA_EGRESS_CIDR = $KafkaEgressCidr
    STAGE_POSTGRES_EGRESS_CIDR = $PostgresEgressCidr
}.GetEnumerator()) { Assert-Cidr $item.Key $item.Value }
foreach ($item in @{
    STAGE_MYSQL_JDBC_URL = $MysqlJdbcUrl
    STAGE_FLYWAY_URL = $FlywayUrl
    STAGE_MYSQL_MIGRATION_DEFINER = $MysqlMigrationDefiner
    STAGE_CLICKHOUSE_HOST = $ClickHouseHost
    STAGE_REDIS_HOST = $RedisHost
    STAGE_KAFKA_BOOTSTRAP_SERVERS = $KafkaBootstrapServers
    STAGE_POSTGRES_HOST = $PostgresHost
    STAGE_INGRESS_HOST = $IngressHost
    STAGE_MODEL_ARTIFACTS_RWX_STORAGE_CLASS = $ModelArtifactsRwxStorageClass
    STAGE_CORS_ALLOWED_ORIGINS = $CorsAllowedOrigins
    STAGE_COLLECTOR_CORS_ALLOWED_ORIGINS = $CollectorCorsAllowedOrigins
}.GetEnumerator()) { Assert-Value $item.Key $item.Value }
$mysqlEndpoint = Assert-MysqlJdbcUrl 'STAGE_MYSQL_JDBC_URL' $MysqlJdbcUrl
$flywayEndpoint = Assert-MysqlJdbcUrl 'STAGE_FLYWAY_URL' $FlywayUrl
if ($mysqlEndpoint -cne $flywayEndpoint) {
    throw 'STAGE_MYSQL_JDBC_URL and STAGE_FLYWAY_URL must target the same host, port, and database'
}
if ($KafkaBootstrapServers -notmatch '^[^:,\s]+:9093$') {
    throw 'STAGE_KAFKA_BOOTSTRAP_SERVERS must use one TLS endpoint on port 9093'
}

$render = (& kubectl kustomize $OverlayPath 2>&1 | Out-String)
if ($LASTEXITCODE -ne 0) { throw "kubectl kustomize failed: $render" }
$replacements = [ordered]@{
    '${CRYPTO_STAGE_IMAGE_REGISTRY}' = $ImageRegistry
    '${CRYPTO_STAGE_API_IMAGE_DIGEST}' = $ApiImageDigest
    '${CRYPTO_STAGE_COLLECTOR_IMAGE_DIGEST}' = $CollectorImageDigest
    '${CRYPTO_STAGE_FRONTEND_IMAGE_DIGEST}' = $FrontendImageDigest
    '${CRYPTO_STAGE_COGNITION_PY_IMAGE_DIGEST}' = $CognitionPyImageDigest
    '${CRYPTO_STAGE_MYSQL_MIGRATOR_IMAGE_DIGEST}' = $MysqlMigratorImageDigest
    '${STAGE_MYSQL_JDBC_URL}' = $MysqlJdbcUrl
    '${STAGE_FLYWAY_URL}' = $FlywayUrl
    '${STAGE_MYSQL_EGRESS_CIDR}' = $MysqlEgressCidr
    '${STAGE_MYSQL_MIGRATION_DEFINER}' = $MysqlMigrationDefiner
    '${STAGE_CLICKHOUSE_HOST}' = $ClickHouseHost
    '${STAGE_CLICKHOUSE_EGRESS_CIDR}' = $ClickHouseEgressCidr
    '${STAGE_REDIS_HOST}' = $RedisHost
    '${STAGE_REDIS_EGRESS_CIDR}' = $RedisEgressCidr
    '${STAGE_KAFKA_BOOTSTRAP_SERVERS}' = $KafkaBootstrapServers
    '${STAGE_KAFKA_EGRESS_CIDR}' = $KafkaEgressCidr
    '${STAGE_POSTGRES_HOST}' = $PostgresHost
    '${STAGE_POSTGRES_EGRESS_CIDR}' = $PostgresEgressCidr
    '${STAGE_INGRESS_HOST}' = $IngressHost
    '${STAGE_MODEL_ARTIFACTS_RWX_STORAGE_CLASS}' = $ModelArtifactsRwxStorageClass
    '${STAGE_CORS_ALLOWED_ORIGINS}' = $CorsAllowedOrigins
    '${STAGE_COLLECTOR_CORS_ALLOWED_ORIGINS}' = $CollectorCorsAllowedOrigins
}
foreach ($entry in $replacements.GetEnumerator()) { $render = $render.Replace($entry.Key, $entry.Value) }
if ($render -match '\$\{[^}]+\}') { throw 'stage render contains unresolved placeholders' }
if ($render -match '(?m)^kind:\s*Secret\s*$') { throw 'stage render must not contain Secret resources' }

$outputDirectory = Split-Path -Parent $OutputPath
New-Item -ItemType Directory -Path $outputDirectory -Force | Out-Null
$tempPath = "$OutputPath.$([guid]::NewGuid().ToString('N')).tmp"
try {
    [System.IO.File]::WriteAllText($tempPath, $render, [System.Text.UTF8Encoding]::new($false))
    $validation = (& kubectl apply --dry-run=client --validate=strict -f $tempPath 2>&1 | Out-String)
    if ($LASTEXITCODE -ne 0) { throw "strict client validation failed: $validation" }
    [System.IO.File]::Move($tempPath, $OutputPath, $true)
} finally {
    Remove-Item -LiteralPath $tempPath -ErrorAction SilentlyContinue
}

Write-Host "Stage manifest validated and materialized for human review: $OutputPath"
Write-Host 'This is offline client validation, not target-cluster admission or deployment evidence.'
