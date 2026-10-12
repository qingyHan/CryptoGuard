param(
    [ValidateRange(1024, 65535)][int]$Port = 19093
)

# 独立、本地 Kafka 验收；不读取项目凭据，不操作现有 Compose 服务。
$ErrorActionPreference = 'Stop'
if ($Port -eq 9093) { throw '9093 为测试 controller 端口，请选择其他主机端口。' }
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$containerName = 'crypto-decode-test-' + [Guid]::NewGuid().ToString('N').Substring(0, 12)
$containerCreated = $false
Push-Location $repoRoot
try {
    docker create --name $containerName --label 'crypto.purpose=decode-contract-test' `
        -p "127.0.0.1:${Port}:${Port}" `
        -e KAFKA_NODE_ID=1 -e KAFKA_PROCESS_ROLES=broker,controller `
        -e KAFKA_CONTROLLER_QUORUM_VOTERS=1@localhost:9093 `
        -e "KAFKA_LISTENERS=PLAINTEXT://0.0.0.0:${Port},CONTROLLER://0.0.0.0:9093" `
        -e "KAFKA_ADVERTISED_LISTENERS=PLAINTEXT://127.0.0.1:${Port}" `
        -e KAFKA_LISTENER_SECURITY_PROTOCOL_MAP=CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT `
        -e KAFKA_CONTROLLER_LISTENER_NAMES=CONTROLLER -e KAFKA_INTER_BROKER_LISTENER_NAME=PLAINTEXT `
        -e KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR=1 `
        -e KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR=1 -e KAFKA_TRANSACTION_STATE_LOG_MIN_ISR=1 `
        -e KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS=0 -e CLUSTER_ID=MkU3OEVBNTcwNTJENDM2Qk `
        confluentinc/cp-kafka:7.8.0
    if ($LASTEXITCODE -ne 0) { throw '无法创建独立 Kafka 容器，请检查 Docker 与端口占用。' }
    $containerCreated = $true
    docker start $containerName | Out-Null
    if ($LASTEXITCODE -ne 0) { throw '独立 Kafka 启动失败，请检查端口占用。' }
    $ready = $false
    for ($attempt = 0; $attempt -lt 30; $attempt++) {
        docker exec $containerName kafka-topics --bootstrap-server "127.0.0.1:$Port" --list 2>$null | Out-Null
        if ($LASTEXITCODE -eq 0) { $ready = $true; break }
        Start-Sleep -Seconds 1
    }
    if (-not $ready) { throw '独立 Kafka 未在等待窗口内就绪。' }
    # 主机端口与容器端口相同，使 broker 自身和主机测试都能访问事务协调器公告地址。
    mvn -q -pl crypto-flink-jobs -am `
        '-Dtest=KafkaDecodedSourceIntegrationTest,JsonKafkaRecordDeserializationSchemaTest,KafkaDecodedSourceTest' `
        "-Dtest.kafka.bootstrap=127.0.0.1:$Port" '-Dsurefire.failIfNoSpecifiedTests=false' test
    if ($LASTEXITCODE -ne 0) { throw 'Kafka 解码边界集成测试失败，请查看 surefire 报告。' }
} finally {
    if ($containerCreated) {
        # 名称由本次调用生成，只删除本次测试数据及匿名卷。
        docker rm -fv $containerName | Out-Null
        if ($LASTEXITCODE -ne 0) { Write-Warning "临时容器清理失败：$containerName" }
    }
    Pop-Location
}
