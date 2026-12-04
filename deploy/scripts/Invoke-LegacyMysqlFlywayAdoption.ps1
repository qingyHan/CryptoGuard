[CmdletBinding(SupportsShouldProcess, ConfirmImpact = "High")]
param(
    [Parameter(Mandatory)]
    [string]$BackupPath,
    [switch]$VerifiedReleasedSnapshot
)

$ErrorActionPreference = "Stop"
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$BackupPath = (Resolve-Path -LiteralPath $BackupPath).Path
if (-not $VerifiedReleasedSnapshot -or (Get-Item -LiteralPath $BackupPath).Length -le 0) {
    throw "请先验证非空备份、完整 20260807 快照和例程授权，再显式提供 -VerifiedReleasedSnapshot。"
}
# 仅支持已核验的发布快照；不再向未知结构套用累计 baseline 后宣称接管完成。
if (-not $PSCmdlet.ShouldProcess("本机 crypto-mysql / crypto_analysis", "释放三个旧 definer 对象并以 20260807 接管迁移")) {
    return
}

$values = @{}
Get-Content -LiteralPath (Join-Path $repoRoot ".env") | ForEach-Object {
    $line = $_.Trim()
    if (-not $line -or $line.StartsWith("#") -or -not $line.Contains("=")) { return }
    $parts = $line.Split("=", 2)
    $value = $parts[1].Trim()
    if (($value.StartsWith('"') -and $value.EndsWith('"')) -or
        ($value.StartsWith("'") -and $value.EndsWith("'"))) {
        $value = $value.Substring(1, $value.Length - 2)
    }
    $values[$parts[0].Trim()] = $value
}
foreach ($key in @("MYSQL_ROOT_PASSWORD", "MYSQL_MIGRATION_USER", "MYSQL_MIGRATION_PASSWORD")) {
    if (-not $values[$key]) { throw "Missing $key in the local .env file." }
}

# 先准备运行环境，避免依赖构建失败发生在旧对象释放之后。
$python = if ($env:OS -eq "Windows_NT") { "python" } else { "python3" }
$classpathFile = Join-Path $repoRoot "crypto-api-service\target\migration-test-classpath.txt"
Push-Location $repoRoot
try {
    & $python tools/quality/bootstrap_mybatis_backport.py
    if ($LASTEXITCODE -ne 0) { throw "Failed to prepare the API MyBatis dependency." }
    mvn -q -pl crypto-api-service dependency:build-classpath `
        '-Dmdep.includeScope=test' "-Dmdep.outputFile=$classpathFile"
    if ($LASTEXITCODE -ne 0) { throw "Failed to build the Flyway runtime classpath." }
} finally { Pop-Location }
$classpathEntries = @((Get-Content -LiteralPath $classpathFile -Raw).Trim() -split [IO.Path]::PathSeparator)
# Flyway 13 的 Jackson 3 仍依赖 2.21 注解库，避免 Spring Boot 的版本管理降级它。
$managedAnnotation = $classpathEntries | Where-Object { $_ -match "jackson-annotations[\\/]2\.19\." } | Select-Object -First 1
if ($managedAnnotation) {
    $annotationArtifactRoot = Split-Path (Split-Path $managedAnnotation -Parent) -Parent
    $annotation21 = Join-Path $annotationArtifactRoot "2.21\jackson-annotations-2.21.jar"
    if (-not (Test-Path -LiteralPath $annotation21)) {
        mvn -q dependency:get '-Dartifact=com.fasterxml.jackson.core:jackson-annotations:2.21'
        if ($LASTEXITCODE -ne 0) { throw "Failed to resolve the Flyway annotation companion." }
    }
    $classpathEntries = @($classpathEntries | Where-Object { $_ -ne $managedAnnotation }) + $annotation21
}

$previousEnvironment = @{}
$portOutput = docker port crypto-mysql 3306
if ($LASTEXITCODE -ne 0) { throw "无法确认目标容器的本机 MySQL 端口。" }
$publishedPort = [regex]::Match(($portOutput -join "`n"), '(?m)^(?:127\.0\.0\.1|0\.0\.0\.0):(\d+)$')
if (-not $publishedPort.Success) { throw "目标容器没有可核验的 IPv4 本机 MySQL 端口。" }
$environment = @{
    MYSQL_PWD = $values["MYSQL_ROOT_PASSWORD"]
    FLYWAY_URL = "jdbc:mysql://127.0.0.1:$($publishedPort.Groups[1].Value)/crypto_analysis?useSSL=false&allowPublicKeyRetrieval=true"
    FLYWAY_USER = $values["MYSQL_MIGRATION_USER"]
    FLYWAY_PASSWORD = $values["MYSQL_MIGRATION_PASSWORD"]
    FLYWAY_MIGRATIONS = (Join-Path $repoRoot "docker\mysql\migrations")
    CRYPTO_LEGACY_MYSQL_BACKUP = $BackupPath
    CRYPTO_LEGACY_MYSQL_ADOPTION = "verified-backup"
    CRYPTO_LEGACY_MYSQL_BASELINE_VERSION = "20260807"
}
foreach ($name in $environment.Keys) {
    $previousEnvironment[$name] = [Environment]::GetEnvironmentVariable($name, "Process")
}
try {
    foreach ($name in $environment.Keys) {
        [Environment]::SetEnvironmentVariable($name, $environment[$name], "Process")
    }
    # 先校验 Flyway 前置条件和既有历史；失败时不得先删除对象。
    $source = Join-Path $PSScriptRoot "java\LegacyMysqlFlywayAdoption.java"
    $classpath = $classpathEntries -join [IO.Path]::PathSeparator
    java --class-path $classpath $source --check
    if ($LASTEXITCODE -ne 0) { throw "旧库接管前置检查失败，未释放任何对象。" }

    $releaseSql = Get-Content -LiteralPath (Join-Path $repoRoot "docker\mysql\adoption\release-legacy-definers.sql") -Raw
    docker exec --env MYSQL_PWD crypto-mysql mysql -uroot crypto_analysis -e $releaseSql
    if ($LASTEXITCODE -ne 0) { throw "旧对象释放失败；保持停写，核对备份和对象状态后人工恢复。" }
    java --class-path $classpath $source
    if ($LASTEXITCODE -ne 0) { throw "接管迁移失败；保持停写，按已验证备份人工恢复，不自动 repair。" }
} finally {
    foreach ($name in $previousEnvironment.Keys) {
        [Environment]::SetEnvironmentVariable($name, $previousEnvironment[$name], "Process")
    }
}
