[CmdletBinding()]
param(
    [string]$BackupPath = "",
    [ValidateSet("Released20260807", "UnversionedCumulative")]
    [string]$BaselineMode = "UnversionedCumulative"
)

$ErrorActionPreference = "Stop"
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
if (-not $BackupPath) {
    $BackupPath = Join-Path $repoRoot "deploy\reports\crypto-analysis-pre-flyway-baseline-20260821.sql"
}
$BackupPath = (Resolve-Path -LiteralPath $BackupPath).Path

$values = @{}
Get-Content -LiteralPath (Join-Path $repoRoot ".env") | ForEach-Object {
    $line = $_.Trim()
    if (-not $line -or $line.StartsWith("#") -or -not $line.Contains("=")) {
        return
    }
    $parts = $line.Split("=", 2)
    $value = $parts[1].Trim()
    if (($value.StartsWith('"') -and $value.EndsWith('"')) -or
        ($value.StartsWith("'") -and $value.EndsWith("'"))) {
        $value = $value.Substring(1, $value.Length - 2)
    }
    $values[$parts[0].Trim()] = $value
}

$requiredKeys = @("MYSQL_ROOT_PASSWORD", "MYSQL_MIGRATION_USER", "MYSQL_MIGRATION_PASSWORD")
foreach ($key in $requiredKeys) {
    if (-not $values[$key]) {
        throw "Missing $key in the local .env file."
    }
}

if ($BaselineMode -eq "UnversionedCumulative") {
    # Flyway baseline migrations are only selected for a schema with no history;
    # once an explicit baseline row exists they are ignored. Reconcile the
    # unversioned local schema with the same immutable cumulative SQL first, as
    # the migration principal, then record that exact cumulative version.
    $baselineSql = Join-Path $repoRoot "docker\mysql\migrations\B20260810_99__baseline_schema.sql"
    docker cp $baselineSql crypto-mysql:/tmp/B20260810_99__baseline_schema.sql
    if ($LASTEXITCODE -ne 0) {
        throw "Failed to stage the cumulative MySQL baseline in the local container."
    }
    # The unversioned dump can contain root-owned routines. MySQL correctly
    # prevents the least-privilege migration account from replacing objects
    # owned by a SYSTEM_USER. Remove only the three cumulative-baseline objects
    # as root; the baseline recreates them immediately with the migration owner.
    $env:MYSQL_PWD = $values["MYSQL_ROOT_PASSWORD"]
    docker exec --env MYSQL_PWD crypto-mysql mysql -uroot crypto_analysis `
        -e "DROP VIEW IF EXISTS v_unread_alerts_summary; DROP PROCEDURE IF EXISTS sp_cleanup_old_alerts; DROP PROCEDURE IF EXISTS sp_cleanup_storage_data;"
    if ($LASTEXITCODE -ne 0) {
        throw "Failed to release root-owned legacy schema objects."
    }
    $env:MYSQL_PWD = $values["MYSQL_MIGRATION_PASSWORD"]
    $env:MYSQL_MIGRATION_USER = $values["MYSQL_MIGRATION_USER"]
    docker exec --env MYSQL_PWD --env MYSQL_MIGRATION_USER crypto-mysql `
        sh -lc 'mysql -u"$MYSQL_MIGRATION_USER" crypto_analysis < /tmp/B20260810_99__baseline_schema.sql'
    if ($LASTEXITCODE -ne 0) {
        throw "Cumulative MySQL baseline reconciliation failed. Restore the verified backup before retrying."
    }
}

$classpathFile = Join-Path $repoRoot "crypto-api-service\target\migration-test-classpath.txt"
mvn -q -pl crypto-api-service dependency:build-classpath `
    '-Dmdep.includeScope=test' `
    "-Dmdep.outputFile=$classpathFile"
if ($LASTEXITCODE -ne 0) {
    throw "Failed to build the Flyway runtime classpath."
}

$env:FLYWAY_URL = "jdbc:mysql://127.0.0.1:23307/crypto_analysis?useSSL=false&allowPublicKeyRetrieval=true"
$env:FLYWAY_USER = $values["MYSQL_MIGRATION_USER"]
$env:FLYWAY_PASSWORD = $values["MYSQL_MIGRATION_PASSWORD"]
$env:FLYWAY_MIGRATIONS = Join-Path $repoRoot "docker\mysql\migrations"
$env:CRYPTO_LEGACY_MYSQL_BACKUP = $BackupPath
$env:CRYPTO_LEGACY_MYSQL_ADOPTION = "verified-backup"
$env:CRYPTO_LEGACY_MYSQL_BASELINE_VERSION = if ($BaselineMode -eq "Released20260807") {
    "20260807"
} else {
    "20260810.99"
}

$classpathEntries = @((Get-Content -LiteralPath $classpathFile -Raw).Trim() -split [IO.Path]::PathSeparator)
# Flyway 13 uses Jackson 3 databind, whose annotation companion intentionally
# keeps the com.fasterxml group at version 2.21. Spring Boot's dependency
# management otherwise downgrades this one test-scope artifact to 2.19.x.
$managedAnnotation = $classpathEntries | Where-Object { $_ -match "jackson-annotations[\\/]2\.19\." } | Select-Object -First 1
if ($managedAnnotation) {
    $annotationArtifactRoot = Split-Path (Split-Path $managedAnnotation -Parent) -Parent
    $annotation21 = Join-Path $annotationArtifactRoot "2.21\jackson-annotations-2.21.jar"
    if (-not (Test-Path -LiteralPath $annotation21)) {
        mvn -q dependency:get '-Dartifact=com.fasterxml.jackson.core:jackson-annotations:2.21'
        if ($LASTEXITCODE -ne 0) {
            throw "Failed to resolve the Jackson annotation companion required by Flyway 13."
        }
    }
    $classpathEntries = @($classpathEntries | Where-Object { $_ -ne $managedAnnotation })
    $classpathEntries += $annotation21
}
$classpath = $classpathEntries -join [IO.Path]::PathSeparator
$source = Join-Path $PSScriptRoot "java\LegacyMysqlFlywayAdoption.java"
java --class-path $classpath $source
if ($LASTEXITCODE -ne 0) {
    throw "Flyway legacy adoption failed. Restore the verified backup before retrying."
}
