param([ValidateRange(1024, 65535)][int]$Port = 19316)
$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$python = if ($env:OS -eq 'Windows_NT') { 'python' } else { 'python3' }
& $python (Join-Path $repoRoot 'tools/quality/bootstrap_mybatis_backport.py')
if ($LASTEXITCODE -ne 0) { throw '准备 API 的 MyBatis 回补依赖失败' }
$containerName = 'crypto-alert-outbox-test-' + [guid]::NewGuid().ToString('N').Substring(0, 12)
$previousJavaOptions = $env:JAVA_TOOL_OPTIONS
$created = $false
try {
    # 只创建带专用标签的临时数据库，不使用项目数据库或已有容器。
    docker create --name $containerName --label crypto.purpose=alert-outbox-test `
        -p "127.0.0.1:${Port}:3306" -e MYSQL_ROOT_PASSWORD=local-outbox-test-only `
        -e MYSQL_DATABASE=crypto_analysis mysql:8.0
    if ($LASTEXITCODE -ne 0) { throw '创建隔离 MySQL 失败' }
    $created = $true
    docker start $containerName
    if ($LASTEXITCODE -ne 0) { throw '启动隔离 MySQL 失败' }
    $ready = $false
    for ($attempt = 0; $attempt -lt 60; $attempt++) {
        docker exec $containerName mysqladmin ping -uroot -plocal-outbox-test-only 2>$null
        if ($LASTEXITCODE -eq 0) { $ready = $true; break }
        Start-Sleep -Seconds 1
    }
    if (-not $ready) { throw 'MySQL 未就绪' }
    # 避免 Windows mvn.cmd 把 JDBC URL 中的 & 解释为 shell 分隔符。
    $env:JAVA_TOOL_OPTIONS = "$previousJavaOptions -Dtest.alert.mysql.url=jdbc:mysql://127.0.0.1:$Port/crypto_analysis?useSSL=false&allowPublicKeyRetrieval=true"
    Push-Location $repoRoot
    try {
        mvn -q -pl crypto-api-service -am '-Dtest=AlertDeliveryMysqlIntegrationTest' `
            '-Dsurefire.failIfNoSpecifiedTests=false' '-Dtest.alert.mysql.password=local-outbox-test-only' test
        if ($LASTEXITCODE -ne 0) { throw '告警事务与恢复验收失败' }
    } finally { Pop-Location }
} finally {
    $env:JAVA_TOOL_OPTIONS = $previousJavaOptions
    if ($created) {
        $purpose = docker inspect --format '{{ index .Config.Labels "crypto.purpose" }}' $containerName
        if ($purpose -eq 'alert-outbox-test') { docker rm -fv $containerName }
    }
}
