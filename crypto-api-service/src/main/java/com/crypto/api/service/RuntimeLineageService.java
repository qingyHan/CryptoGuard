package com.crypto.api.service;

import com.crypto.api.repository.StorageStatsRepository;
import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.utils.MonitoringUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 运行态血缘服务。
 *
 * <p>把血缘图拆成两层：
 * 一层是稳定的节点/边注册表，另一层是从 Kafka/Flink/ClickHouse 监控快照拼出的运行态状态。
 * 这样前端看到的不再只是“示意图”，而是会随着关键链路健康变化而变化的血缘视图。</p>
 */
@Service
@RequiredArgsConstructor
public class RuntimeLineageService {

    private static final long CACHE_TTL_MS = 5_000L;
    private static final long CONTINUOUS_RUNNING_AGE_MS = 120_000L;
    private static final long CONTINUOUS_DEGRADED_AGE_MS = 300_000L;
    private static final long SPARSE_RUNNING_AGE_MS = 24L * 60L * 60L * 1000L;

    private static final String RAW_TRADE_TOPIC_NODE = KafkaTopics.CRYPTO_TRADES + " (raw)";
    private static final String CLEANED_TRADE_TOPIC_NODE = KafkaTopics.CRYPTO_TRADES_DWD + " (cleaned)";
    private static final String DQ_QUARANTINE_TOPIC_NODE = KafkaTopics.CRYPTO_TRADES_DQ_QUARANTINE + " (quarantine)";
    private static final String KLINE_TOPIC_NODE = KafkaTopics.CRYPTO_KLINE + " (Kafka)";
    private static final String ALERT_TOPIC_NODE = KafkaTopics.CRYPTO_ALERTS + " (Kafka)";
    private static final String ARBITRAGE_TOPIC_NODE = KafkaTopics.CRYPTO_ARBITRAGE + " (Kafka)";
    private static final String ONCHAIN_TOPIC_NODE = KafkaTopics.CRYPTO_ONCHAIN_TRANSFERS + " (external)";

    private static final List<NodeDefinition> NODE_REGISTRY = List.of(
            sourceNode("Binance WS", "Binance 实时成交采集入口"),
            sourceNode("OKX WS", "OKX 实时成交采集入口"),
            sourceNode("Bybit WS", "Bybit 实时成交采集入口"),
            topicNode(RAW_TRADE_TOPIC_NODE, "ods", 1, KafkaTopics.CRYPTO_TRADES, true, "原始成交 topic"),
            topicNode(CLEANED_TRADE_TOPIC_NODE, "dwd", 1, KafkaTopics.CRYPTO_TRADES_DWD, true, "DWD 清洗后的统一成交 topic"),
            topicNode(DQ_QUARANTINE_TOPIC_NODE, "ads", 1, KafkaTopics.CRYPTO_TRADES_DQ_QUARANTINE, false, "低质/异常成交隔离 topic"),
            topicNode(KLINE_TOPIC_NODE, "dws", 1, KafkaTopics.CRYPTO_KLINE, true, "实时 K 线 topic"),
            jobNode("TradeIngestJob", "Trade Ingest Job", true, "原始成交入湖与落库作业"),
            jobNode("DwdEtlJob", "DWD ETL Job", true, "DWD 过滤、去重与隔离作业"),
            jobNode("KlineAggregationJob", "Kline Aggregation Job", true, "主链 K 线聚合与实时预警作业"),
            jobNode("FeatureSnapshotJob", "Feature Snapshot Job", true, "实时 ADS 特征快照写入作业"),
            jobNode("CrossExchangeArbitrageJob", "Cross-Exchange Arbitrage Job", false, "独立套利增强作业"),
            tableNode("trade_details (CH)", "dws", 3, "trade_details", "insert_time", true, true,
                    "交易级明细事实表"),
            tableNode("ods_trade_raw (CH)", "ods", 3, "ods_trade_raw", "event_time", true, true,
                    "原始成交 ODS 表"),
            tableNode("dwd_trade_norm (CH)", "dwd", 3, "dwd_trade_norm", "event_time", true, true,
                    "统一 symbol 与质量过滤后的 DWD 表"),
            tableNode("kline_data (CH)", "dws", 3, "kline_data", "close_time", true, true,
                    "兼容层 K 线表"),
            tableNode("dws_kline_1m", "dws", 3, "dws_kline_1m", "close_time", true, true,
                    "canonical 1m K 线表"),
            tableNode("dws_fused_ticker_1s", "dws", 3, "dws_fused_ticker_1s", "ts", true, true,
                    "多交易所融合行情 1s 表"),
            tableNode("ads_feature_snapshot_1m", "ads", 4, "ads_feature_snapshot_1m", "ts", true, true,
                    "在线特征快照表"),
            tableNode("ads_model_signal_1m", "ads", 4, "ads_model_signal_1m", "decided_at", false, true,
                    "规则/模型信号表"),
            tableNode("ads_model_active_decision", "ads", 4, "ads_model_active_decision", "decided_at", false, true,
                    "线上决策投影（含旧版历史）"),
            tableNode("ads_model_drift_1h", "ads", 4, "ads_model_drift_1h", "evaluated_at", false, false,
                    "模型/规则漂移评估表"),
            tableNode("ads_signal_outcome_eval_1m", "ads", 4, "ads_signal_outcome_eval_1m", "evaluated_at", false, false,
                    "signal -> outcome 后验评估表"),
            tableNode("ads_dq_event_quarantine", "ads", 4, "ads_dq_event_quarantine", "quarantined_at", false, false,
                    "低质成交隔离留痕表"),
            tableNode("ads_arbitrage_alerts", "ads", 4, "ads_arbitrage_alerts", "detected_at", false, false,
                    "独立套利告警表"),
            topicNode(ONCHAIN_TOPIC_NODE, "ods", 1, KafkaTopics.CRYPTO_ONCHAIN_TRANSFERS, false,
                    "链上转账外部接入 topic（生产验收链路）"),
            tableNode("ods_onchain_transfer_raw", "ods", 3, "ods_onchain_transfer_raw", "event_time", false, false,
                    "链上原始转账 ODS 表"),
            tableNode("dwd_onchain_transfer_norm", "dwd", 3, "dwd_onchain_transfer_norm", "event_time", false, false,
                    "链上标准化转账 DWD 表"),
            tableNode("dws_onchain_exchange_flow_1h", "dws", 3, "dws_onchain_exchange_flow_1h", "window_start", false, false,
                    "交易所地址流入流出 DWS 表"),
            tableNode("ads_onchain_exchange_flow_1h", "ads", 4, "ads_onchain_exchange_flow_1h", "window_start", false, false,
                    "分析页链上证据 ADS 表"),
            topicNode(ARBITRAGE_TOPIC_NODE, "ads", 4, KafkaTopics.CRYPTO_ARBITRAGE, false, "独立套利广播 topic"),
            topicNode(ALERT_TOPIC_NODE, "ads", 4, KafkaTopics.CRYPTO_ALERTS, false, "实时预警推送 topic"),
            apiNode("REST API", "REST 查询与分析接口"),
            apiNode("WebSocket Push", "实时预警推送出口")
    );

    private static final List<LinkDefinition> LINK_REGISTRY = List.of(
            link("Binance WS", RAW_TRADE_TOPIC_NODE, "WebSocket", "原始成交采集"),
            link("OKX WS", RAW_TRADE_TOPIC_NODE, "WebSocket", "原始成交采集"),
            link("Bybit WS", RAW_TRADE_TOPIC_NODE, "WebSocket", "原始成交采集"),
            link(RAW_TRADE_TOPIC_NODE, "TradeIngestJob", "Kafka", "原始成交写入明细"),
            link(RAW_TRADE_TOPIC_NODE, "DwdEtlJob", "Kafka", "进入清洗 ETL"),
            link("TradeIngestJob", "trade_details (CH)", "ClickHouse", "落交易明细表"),
            link("TradeIngestJob", "ods_trade_raw (CH)", "ClickHouse", "落 ODS 原始表"),
            link("DwdEtlJob", "dwd_trade_norm (CH)", "ClickHouse", "落 DWD 统一事实表"),
            link("DwdEtlJob", CLEANED_TRADE_TOPIC_NODE, "Kafka", "回推 cleaned stream"),
            link("DwdEtlJob", DQ_QUARANTINE_TOPIC_NODE, "Kafka", "旁路低质成交"),
            link("DwdEtlJob", "ads_dq_event_quarantine", "ClickHouse", "隔离事件留痕"),
            link(CLEANED_TRADE_TOPIC_NODE, "KlineAggregationJob", "Kafka", "主链消费 cleaned stream"),
            link(CLEANED_TRADE_TOPIC_NODE, "CrossExchangeArbitrageJob", "Kafka", "独立套利消费 cleaned stream"),
            link("KlineAggregationJob", "kline_data (CH)", "ClickHouse", "兼容 K 线落库"),
            link("KlineAggregationJob", "dws_kline_1m", "ClickHouse", "canonical K 线落库"),
            link("KlineAggregationJob", KLINE_TOPIC_NODE, "Kafka", "广播实时 K 线"),
            link(KLINE_TOPIC_NODE, "FeatureSnapshotJob", "Kafka", "实时特征快照输入"),
            link("FeatureSnapshotJob", "ads_feature_snapshot_1m", "ClickHouse", "实时特征快照写入"),
            link("Binance WS", "dws_fused_ticker_1s", "ClickHouse", "融合行情采集写入"),
            link("OKX WS", "dws_fused_ticker_1s", "ClickHouse", "融合行情采集写入"),
            link("Bybit WS", "dws_fused_ticker_1s", "ClickHouse", "融合行情采集写入"),
            link("dws_kline_1m", "ads_feature_snapshot_1m", "Scheduler", "特征快照补偿生成"),
            link("ads_feature_snapshot_1m", "ads_model_signal_1m", "Scheduler", "规则/模型信号评估"),
            link("ads_model_signal_1m", "ads_model_active_decision", "View", "同一原始事实中的线上选择投影"),
            link("ads_feature_snapshot_1m", "ads_model_drift_1h", "Scheduler", "模型漂移评估"),
            link("ads_model_signal_1m", "ads_signal_outcome_eval_1m", "Scheduler", "signal -> outcome 回填"),
            link("KlineAggregationJob", ALERT_TOPIC_NODE, "Kafka", "实时预警推送"),
            link("CrossExchangeArbitrageJob", ARBITRAGE_TOPIC_NODE, "Kafka", "套利机会广播"),
            link("CrossExchangeArbitrageJob", "ads_arbitrage_alerts", "ClickHouse", "套利告警落库"),
            link(ONCHAIN_TOPIC_NODE, "ods_onchain_transfer_raw", "Kafka", "外部链上事件接入验收"),
            link("ods_onchain_transfer_raw", "dwd_onchain_transfer_norm", "ETL", "链上事件标准化"),
            link("dwd_onchain_transfer_norm", "dws_onchain_exchange_flow_1h", "ETL", "交易所地址聚合"),
            link("dws_onchain_exchange_flow_1h", "ads_onchain_exchange_flow_1h", "Scheduler", "链上证据指标发布"),
            link("trade_details (CH)", "REST API", "SQL", "交易明细查询"),
            link("kline_data (CH)", "REST API", "SQL", "兼容分析查询"),
            link("dws_kline_1m", "REST API", "SQL", "canonical K 线查询"),
            link("dws_fused_ticker_1s", "REST API", "SQL", "融合行情查询"),
            link("ads_feature_snapshot_1m", "REST API", "SQL", "特征查询"),
            link("ads_model_signal_1m", "REST API", "SQL", "信号查询"),
            link("ads_model_active_decision", "REST API", "SQL", "active signal 查询"),
            link("ads_signal_outcome_eval_1m", "REST API", "SQL", "后验评估查询"),
            link("ads_dq_event_quarantine", "REST API", "SQL", "DQ 隔离明细查询"),
            link("ads_arbitrage_alerts", "REST API", "SQL", "套利告警查询"),
            link("ads_onchain_exchange_flow_1h", "REST API", "SQL", "链上证据查询"),
            link(ALERT_TOPIC_NODE, "WebSocket Push", "WebSocket", "实时预警广播"),
            link(ARBITRAGE_TOPIC_NODE, "WebSocket Push", "WebSocket", "套利机会广播"),
            link(DQ_QUARANTINE_TOPIC_NODE, "WebSocket Push", "WebSocket", "DQ 隔离事件广播")
    );

    private final KafkaTopicMonitorService kafkaTopicMonitorService;
    private final FlinkMonitorService flinkMonitorService;
    private final LatencyMonitorService latencyMonitorService;
    private final StorageStatsRepository storageStatsRepository;

    private volatile CachedGraph cachedGraph;

    public RuntimeLineageGraph describe() {
        long now = System.currentTimeMillis();
        CachedGraph current = cachedGraph;
        if (current != null && (now - current.createdAt()) < CACHE_TTL_MS) {
            return current.graph();
        }
        synchronized (this) {
            current = cachedGraph;
            if (current != null && (now - current.createdAt()) < CACHE_TTL_MS) {
                return current.graph();
            }
            RuntimeLineageGraph graph = buildGraph(now);
            cachedGraph = new CachedGraph(now, graph);
            return graph;
        }
    }

    private RuntimeLineageGraph buildGraph(long now) {
        KafkaTopicMonitorService.TopicHealthSnapshot topicHealth = kafkaTopicMonitorService.evaluate();
        Map<String, Object> flinkStats = flinkMonitorService.getJobStats();
        latencyMonitorService.measurePipelineLatency();
        Map<String, LatencyMonitorService.LatencySnapshot> latencySnapshots = latencyMonitorService.getLatencySnapshots();
        Map<String, TableStorageSnapshot> tableStorage = loadTableStorageSnapshots(resolveTrackedTables(latencySnapshots));
        RuntimeContext context = new RuntimeContext(now, topicHealth, flinkStats, latencySnapshots, tableStorage);

        List<Map<String, Object>> nodes = new ArrayList<>(NODE_REGISTRY.size() + 16);
        Map<String, NodeRuntime> nodeRuntimeByName = new LinkedHashMap<>();
        Map<String, String> nodeNameByRuntimeRef = new LinkedHashMap<>();
        List<String> requiredFlinkJobs = context.requiredFlinkJobs();
        for (NodeDefinition registered : NODE_REGISTRY) {
            NodeDefinition definition = "JOB".equals(registered.kind()) && !registered.required()
                    && requiredFlinkJobs.contains(registered.runtimeRef())
                    ? jobNode(registered.name(), registered.runtimeRef(), true, registered.description())
                    : registered;
            NodeRuntime runtime = evaluateNode(definition, context);
            nodeRuntimeByName.put(definition.name(), runtime);
            if (definition.runtimeRef() != null && !definition.runtimeRef().isBlank()) {
                nodeNameByRuntimeRef.put(definition.runtimeRef(), definition.name());
            }
            nodes.add(toNodeView(definition, runtime));
        }
        appendDiscoveredTopicNodes(nodes, nodeRuntimeByName, nodeNameByRuntimeRef, context);
        appendDiscoveredJobNodes(nodes, nodeRuntimeByName, nodeNameByRuntimeRef, context);
        appendDiscoveredTableNodes(nodes, nodeRuntimeByName, nodeNameByRuntimeRef, context);

        List<Map<String, Object>> links = new ArrayList<>(LINK_REGISTRY.stream()
                .map(definition -> toLinkView(definition, nodeRuntimeByName))
                .toList());
        appendDiscoveredLinks(links, nodeRuntimeByName, nodeNameByRuntimeRef, context);
        Map<String, Object> summary = buildSummary(nodes);
        return new RuntimeLineageGraph(nodes, links, summary);
    }

    private List<String> resolveTrackedTables(Map<String, LatencyMonitorService.LatencySnapshot> latencySnapshots) {
        java.util.LinkedHashSet<String> tables = new java.util.LinkedHashSet<>(NODE_REGISTRY.stream()
                .filter(definition -> "TABLE".equals(definition.kind()))
                .map(NodeDefinition::runtimeRef)
                .toList());
        if (latencySnapshots != null) {
            tables.addAll(latencySnapshots.keySet());
        }
        return List.copyOf(tables);
    }

    private Map<String, TableStorageSnapshot> loadTableStorageSnapshots(List<String> tables) {
        Map<String, TableStorageSnapshot> tableSnapshots = new LinkedHashMap<>();
        for (Map<String, Object> row : storageStatsRepository.queryTableStorageStats(tables)) {
            String table = String.valueOf(row.get("table"));
            tableSnapshots.put(table, new TableStorageSnapshot(
                    table,
                    MonitoringUtils.toLong(row.get("rows")),
                    MonitoringUtils.toLocalDateTime(row.get("last_write_time"))
            ));
        }
        return tableSnapshots;
    }

    private void appendDiscoveredTopicNodes(List<Map<String, Object>> nodes,
            Map<String, NodeRuntime> nodeRuntimeByName,
            Map<String, String> nodeNameByRuntimeRef,
            RuntimeContext context) {
        java.util.LinkedHashSet<String> knownTopics = new java.util.LinkedHashSet<>(NODE_REGISTRY.stream()
                .filter(definition -> "TOPIC".equals(definition.kind()))
                .map(NodeDefinition::runtimeRef)
                .toList());
        for (String topic : context.topicHealth().topics().keySet()) {
            if (knownTopics.contains(topic)) {
                continue;
            }
            NodeDefinition definition = discoveredTopicNode(topic, context.topicHealth().requiredTopics().contains(topic));
            NodeRuntime runtime = evaluateNode(definition, context);
            nodeRuntimeByName.put(definition.name(), runtime);
            nodeNameByRuntimeRef.put(definition.runtimeRef(), definition.name());
            nodes.add(toNodeView(definition, runtime));
        }
    }

    private void appendDiscoveredJobNodes(List<Map<String, Object>> nodes,
            Map<String, NodeRuntime> nodeRuntimeByName,
            Map<String, String> nodeNameByRuntimeRef,
            RuntimeContext context) {
        java.util.LinkedHashSet<String> knownJobs = new java.util.LinkedHashSet<>(NODE_REGISTRY.stream()
                .filter(definition -> "JOB".equals(definition.kind()))
                .map(NodeDefinition::runtimeRef)
                .toList());
        java.util.LinkedHashSet<String> discoveredJobs = new java.util.LinkedHashSet<>(context.requiredFlinkJobs());
        for (Map<String, Object> job : context.flinkJobs()) {
            String jobName = String.valueOf(job.getOrDefault("name", "")).trim();
            if (!jobName.isBlank()) {
                discoveredJobs.add(jobName);
            }
        }
        for (String jobName : discoveredJobs) {
            if (jobName.isBlank() || knownJobs.stream().anyMatch(known -> sameJob(known, jobName))) {
                continue;
            }
            NodeDefinition definition = discoveredJobNode(jobName, context.requiredFlinkJobs().contains(jobName));
            NodeRuntime runtime = evaluateNode(definition, context);
            nodeRuntimeByName.put(definition.name(), runtime);
            nodeNameByRuntimeRef.put(definition.runtimeRef(), definition.name());
            nodes.add(toNodeView(definition, runtime));
        }
    }

    private void appendDiscoveredTableNodes(List<Map<String, Object>> nodes,
            Map<String, NodeRuntime> nodeRuntimeByName,
            Map<String, String> nodeNameByRuntimeRef,
            RuntimeContext context) {
        java.util.LinkedHashSet<String> knownTables = new java.util.LinkedHashSet<>(NODE_REGISTRY.stream()
                .filter(definition -> "TABLE".equals(definition.kind()))
                .map(NodeDefinition::runtimeRef)
                .toList());
        java.util.LinkedHashSet<String> discoveredTables = new java.util.LinkedHashSet<>(context.latencySnapshots().keySet());
        discoveredTables.addAll(context.tableStorage().keySet());
        for (String table : discoveredTables) {
            if (table == null || table.isBlank() || knownTables.contains(table)) {
                continue;
            }
            NodeDefinition definition = discoveredTableNode(table);
            NodeRuntime runtime = evaluateNode(definition, context);
            nodeRuntimeByName.put(definition.name(), runtime);
            nodeNameByRuntimeRef.put(definition.runtimeRef(), definition.name());
            nodes.add(toNodeView(definition, runtime));
        }
    }

    private void appendDiscoveredLinks(List<Map<String, Object>> links,
            Map<String, NodeRuntime> nodeRuntimeByName,
            Map<String, String> nodeNameByRuntimeRef,
            RuntimeContext context) {
        java.util.LinkedHashSet<String> existing = new java.util.LinkedHashSet<>();
        for (Map<String, Object> link : links) {
            existing.add(linkKey(String.valueOf(link.get("source")), String.valueOf(link.get("target"))));
        }

        for (KafkaTopicMonitorService.TopicSnapshot topicSnapshot : context.topicHealth().topics().values()) {
            String topicNodeName = nodeNameByRuntimeRef.get(topicSnapshot.topic());
            String producerNodeName = nodeNameByRuntimeRef.get(topicSnapshot.producer());
            if (topicNodeName != null && producerNodeName != null) {
                addLinkIfAbsent(links, existing, new LinkDefinition(
                        producerNodeName,
                        topicNodeName,
                        "Kafka",
                        "producer auto-discovered from topic monitor"), nodeRuntimeByName);
            }
        }

        String currentSourceTopic = context.topicHealth().currentTradeSourceTopic();
        String currentSourceNodeName = nodeNameByRuntimeRef.get(currentSourceTopic);
        if (currentSourceNodeName != null) {
            String klineJobNodeName = nodeNameByRuntimeRef.get("Kline Aggregation Job");
            if (klineJobNodeName != null) {
                addLinkIfAbsent(links, existing, new LinkDefinition(
                        currentSourceNodeName,
                        klineJobNodeName,
                        "Kafka",
                        "current trade source topic auto-discovered"), nodeRuntimeByName);
            }
            String arbitrageJobNodeName = nodeNameByRuntimeRef.get("Cross-Exchange Arbitrage Job");
            if (arbitrageJobNodeName != null) {
                addLinkIfAbsent(links, existing, new LinkDefinition(
                        currentSourceNodeName,
                        arbitrageJobNodeName,
                        "Kafka",
                        "arbitrage source topic auto-discovered"), nodeRuntimeByName);
            }
        }
    }

    private void addLinkIfAbsent(List<Map<String, Object>> links,
            java.util.Set<String> existing,
            LinkDefinition definition,
            Map<String, NodeRuntime> nodeRuntimeByName) {
        String key = linkKey(definition.source(), definition.target());
        if (!existing.add(key)) {
            return;
        }
        links.add(toLinkView(definition, nodeRuntimeByName));
    }

    private String linkKey(String source, String target) {
        return source + "->" + target;
    }

    /**
     * Flink 作业名可能带有描述性后缀（例如 DWD ETL Job — ODS→DWD Trade Normalization）。
     * 只要已注册的规范名是实际作业名的前缀，就应视为同一节点，避免血缘图重复显示。
     */
    private boolean sameJob(String registeredName, String observedName) {
        return registeredName.equals(observedName)
                || observedName.startsWith(registeredName + " ");
    }

    private NodeRuntime evaluateNode(NodeDefinition definition, RuntimeContext context) {
        return switch (definition.kind()) {
            case "SOURCE" -> inferSourceRuntime(definition, context);
            case "TOPIC" -> evaluateTopicRuntime(definition, context);
            case "JOB" -> evaluateJobRuntime(definition, context);
            case "TABLE" -> evaluateTableRuntime(definition, context);
            case "API" -> evaluateApiRuntime(definition, context);
            default -> new NodeRuntime("UNKNOWN", false, "Unsupported lineage node kind", 0L, -1L, null, -1L, "registry");
        };
    }

    private NodeRuntime inferSourceRuntime(NodeDefinition definition, RuntimeContext context) {
        KafkaTopicMonitorService.TopicSnapshot rawTopic = context.topicHealth().topics().get(KafkaTopics.CRYPTO_TRADES);
        if (rawTopic == null) {
            return new NodeRuntime("MISSING", false, "raw topic snapshot missing", null, null, null, -1L, "topic-proxy");
        }
        String status = switch (rawTopic.status()) {
            case "RUNNING" -> "INFERRED";
            case "DEGRADED", "STALE" -> "DEGRADED";
            default -> rawTopic.status();
        };
        String reason = definition.description() + "，状态由 raw topic 反推";
        return new NodeRuntime(
                status,
                isHealthyStatus(status),
                reason,
                rawTopic.lastMessageTime(),
                rawTopic.lastMessageAgeMs(),
                rawTopic.messagesPerSecond(),
                -1L,
                "topic-proxy"
        );
    }

    private NodeRuntime evaluateTopicRuntime(NodeDefinition definition, RuntimeContext context) {
        KafkaTopicMonitorService.TopicSnapshot snapshot = context.topicHealth().topics().get(definition.runtimeRef());
        if (snapshot == null) {
            String status = definition.required() ? "MISSING" : "UNOBSERVED";
            return new NodeRuntime(status, isHealthyStatus(status), "topic snapshot missing", null, null, null, -1L, "kafka-topic-monitor");
        }
        String reason = buildTopicReason(snapshot);
        return new NodeRuntime(
                snapshot.status(),
                isHealthyStatus(snapshot.status()),
                reason,
                snapshot.lastMessageTime(),
                snapshot.lastMessageAgeMs(),
                snapshot.messagesPerSecond(),
                -1L,
                "kafka-topic-monitor"
        );
    }

    private NodeRuntime evaluateJobRuntime(NodeDefinition definition, RuntimeContext context) {
        List<Map<String, Object>> jobs = context.flinkJobs();
        Map<String, Object> matchedJob = jobs.stream()
                .filter(job -> String.valueOf(job.getOrDefault("name", "")).startsWith(definition.runtimeRef()))
                .findFirst()
                .orElse(null);

        List<String> runningRequiredJobs = toStringList(context.flinkStats().get("runningRequiredJobs"));
        Object checkpointTimes = context.flinkStats().get("requiredJobLastCheckpointTimes");
        Object checkpointCounts = context.flinkStats().get("requiredJobCheckpointCounts");

        if (matchedJob == null) {
            String status = definition.required() ? "MISSING" : "STOPPED";
            String reason = definition.required()
                    ? "required flink job not running"
                    : "optional flink job currently not running";
            return new NodeRuntime(status, isHealthyStatus(status), reason, 0L, -1L, null, -1L, "flink-monitor");
        }

        String rawStatus = String.valueOf(matchedJob.getOrDefault("status", "UNKNOWN")).toUpperCase(Locale.ROOT);
        String status = mapFlinkState(rawStatus);
        Long checkpointCount = checkpointCounts instanceof Map<?, ?> counts
                ? FlinkMonitorService.checkpointCount(counts.get(definition.runtimeRef())) : null;
        long checkpointEvaluatedAt = System.currentTimeMillis();
        Long checkpointTime = checkpointCount != null && checkpointCount > 0L && checkpointTimes instanceof Map<?, ?> times
                ? FlinkMonitorService.checkpointTime(times.get(definition.runtimeRef()), checkpointEvaluatedAt) : null;
        long checkpointAge = checkpointTime == null ? -1L : checkpointEvaluatedAt - checkpointTime;
        String reason = "jobStatus=" + rawStatus;

        if (definition.required() && !runningRequiredJobs.contains(definition.runtimeRef())) {
            status = "MISSING";
            reason = "required flink job missing";
        } else if (definition.required() && checkpointCount == null) {
            status = "DEGRADED";
            reason = "checkpointCount=UNKNOWN";
        } else if (definition.required() && checkpointCount == 0L) {
            status = "DEGRADED";
            reason = "checkpointCount=0";
        } else if (definition.required() && checkpointTime == null) {
            status = "DEGRADED";
            reason = "checkpointTime=UNKNOWN";
        } else if (definition.required() && checkpointAge > ReleaseGateService.MAX_CHECKPOINT_AGE_MS) {
            status = "DEGRADED";
            reason = "checkpoint stale: " + checkpointAge + "ms";
        }

        return new NodeRuntime(
                status,
                isHealthyStatus(status),
                reason,
                checkpointTime,
                checkpointTime == null ? null : checkpointAge,
                null,
                -1L,
                "flink-monitor"
        );
    }

    private NodeRuntime evaluateTableRuntime(NodeDefinition definition, RuntimeContext context) {
        LatencyMonitorService.LatencySnapshot freshness = context.latencySnapshots().get(definition.runtimeRef());
        if (freshness != null) {
            String status = mapFreshnessStatus(freshness.status());
            long lagSeconds = freshness.lagSeconds() == null ? -1L : freshness.lagSeconds();
            return new NodeRuntime(
                    status,
                    isHealthyStatus(status),
                    freshness.lagSeconds() == null ? "freshness=" + freshness.status() : "lagSeconds=" + lagSeconds,
                    freshness.lastDataTime() == null ? 0L : freshness.lastDataTime().toEpochMilli(),
                    lagSeconds >= 0 ? lagSeconds * 1000L : -1L,
                    null,
                    lagSeconds,
                    "latency-monitor"
            );
        }

        TableStorageSnapshot snapshot = context.tableStorage().get(definition.runtimeRef());
        if (snapshot == null || snapshot.lastWriteTime() == null) {
            String status = definition.continuous() ? "MISSING" : "IDLE";
            String reason = snapshot == null || snapshot.rows() <= 0L
                    ? "table has no data yet"
                    : "table freshness timestamp unavailable";
            return new NodeRuntime(status, isHealthyStatus(status), reason, 0L, -1L, null, -1L, "storage-stats");
        }

        long lastSeen = MonitoringUtils.toEpochMillis(snapshot.lastWriteTime());
        long ageMs = Math.max(context.now() - lastSeen, 0L);
        String status;
        if (definition.continuous()) {
            status = classifyContinuousAge(ageMs);
        } else {
            status = ageMs <= SPARSE_RUNNING_AGE_MS ? "RUNNING" : "IDLE";
        }
        return new NodeRuntime(
                status,
                isHealthyStatus(status),
                "rows=" + snapshot.rows(),
                lastSeen,
                ageMs,
                null,
                -1L,
                "storage-stats"
        );
    }

    private NodeRuntime evaluateApiRuntime(NodeDefinition definition, RuntimeContext context) {
        if ("WebSocket Push".equals(definition.name())) {
            KafkaTopicMonitorService.TopicSnapshot alertTopic = context.topicHealth().topics().get(KafkaTopics.CRYPTO_ALERTS);
            if (alertTopic == null) {
                return new NodeRuntime("DEGRADED", false, "alerts topic snapshot missing", null, null, null, -1L, "topic-proxy");
            }
            String status = switch (alertTopic.status()) {
                case "RUNNING" -> "INFERRED";
                case "UNOBSERVED" -> "IDLE";
                default -> alertTopic.status();
            };
            return new NodeRuntime(
                    status,
                    isHealthyStatus(status),
                    "websocket push is inferred from alerts topic activity",
                    alertTopic.lastMessageTime(),
                    alertTopic.lastMessageAgeMs(),
                    alertTopic.messagesPerSecond(),
                    -1L,
                    "topic-proxy"
            );
        }
        return new NodeRuntime("RUNNING", true, "lineage endpoint is served by current API process", context.now(), 0L, null, -1L, "api-process");
    }

    private Map<String, Object> toNodeView(NodeDefinition definition, NodeRuntime runtime) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("name", definition.name());
        node.put("category", definition.category());
        node.put("layer", definition.layer());
        node.put("kind", definition.kind().toLowerCase(Locale.ROOT));
        node.put("required", definition.required());
        node.put("status", runtime.status());
        node.put("healthy", runtime.healthy());
        node.put("description", definition.description());
        node.put("runtimeSource", runtime.runtimeSource());
        node.put("reason", runtime.reason());
        if (runtime.lastSeenTime() != null) {
            node.put("lastSeenTime", runtime.lastSeenTime());
        }
        if (runtime.lastSeenAgeMs() != null) {
            node.put("lastSeenAgeMs", runtime.lastSeenAgeMs());
        }
        if (runtime.throughputPerSecond() != null) {
            node.put("throughputPerSecond", runtime.throughputPerSecond());
        }
        if (runtime.lagSeconds() >= 0L) {
            node.put("lagSeconds", runtime.lagSeconds());
        }
        return node;
    }

    private Map<String, Object> toLinkView(LinkDefinition definition, Map<String, NodeRuntime> nodeRuntimeByName) {
        NodeRuntime sourceRuntime = nodeRuntimeByName.get(definition.source());
        NodeRuntime targetRuntime = nodeRuntimeByName.get(definition.target());
        String status = combineLinkStatus(sourceRuntime, targetRuntime);
        Map<String, Object> link = new LinkedHashMap<>();
        link.put("source", definition.source());
        link.put("target", definition.target());
        link.put("protocol", definition.protocol());
        link.put("description", definition.description());
        link.put("status", status);
        link.put("active", isHealthyStatus(status) || "IDLE".equals(status));
        return link;
    }

    private Map<String, Object> buildSummary(List<Map<String, Object>> nodes) {
        Map<String, Long> statusCounts = nodes.stream()
                .collect(LinkedHashMap::new,
                        (acc, node) -> acc.merge(String.valueOf(node.getOrDefault("status", "UNKNOWN")), 1L, Long::sum),
                        Map::putAll);
        long riskCount = nodes.stream()
                .filter(node -> isRiskStatus(String.valueOf(node.getOrDefault("status", "UNKNOWN"))))
                .count();
        long runningCount = statusCounts.getOrDefault("RUNNING", 0L) + statusCounts.getOrDefault("INFERRED", 0L);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("nodeCount", nodes.size());
        summary.put("runningCount", runningCount);
        summary.put("riskCount", riskCount);
        summary.put("statusCounts", statusCounts);
        return summary;
    }

    private String buildTopicReason(KafkaTopicMonitorService.TopicSnapshot snapshot) {
        if (snapshot.producer() != null && !snapshot.producer().isBlank()) {
            return "producer=" + snapshot.producer();
        }
        if (snapshot.lastMessageAgeMs() != null) {
            return "lastMessageAgeMs=" + snapshot.lastMessageAgeMs();
        }
        return "topic=" + snapshot.topic();
    }

    private String mapFlinkState(String state) {
        return switch (state) {
            case "RUNNING" -> "RUNNING";
            case "RESTARTING", "INITIALIZING", "CREATED", "DEPLOYING", "RECONCILING" -> "DEGRADED";
            case "FAILED", "FAILING" -> "FAILED";
            case "CANCELED", "FINISHED" -> "STOPPED";
            default -> state;
        };
    }

    private String mapFreshnessStatus(String status) {
        return switch (String.valueOf(status).toUpperCase(Locale.ROOT)) {
            case "HEALTHY" -> "RUNNING";
            case "DEGRADED" -> "DEGRADED";
            case "STALE" -> "STALE";
            default -> "UNKNOWN";
        };
    }

    private String classifyContinuousAge(long ageMs) {
        if (ageMs <= CONTINUOUS_RUNNING_AGE_MS) {
            return "RUNNING";
        }
        if (ageMs <= CONTINUOUS_DEGRADED_AGE_MS) {
            return "DEGRADED";
        }
        return "STALE";
    }

    private boolean isHealthyStatus(String status) {
        return switch (String.valueOf(status).toUpperCase(Locale.ROOT)) {
            case "RUNNING", "INFERRED", "IDLE" -> true;
            default -> false;
        };
    }

    private boolean isRiskStatus(String status) {
        return switch (String.valueOf(status).toUpperCase(Locale.ROOT)) {
            case "DEGRADED", "STALE", "FAILED", "MISSING", "STOPPED", "ERROR", "DISCONNECTED" -> true;
            default -> false;
        };
    }

    private int statusSeverity(String status) {
        return switch (String.valueOf(status).toUpperCase(Locale.ROOT)) {
            case "FAILED", "MISSING", "ERROR" -> 5;
            case "STALE", "STOPPED", "DISCONNECTED" -> 4;
            case "DEGRADED", "STARTING" -> 3;
            case "IDLE", "UNOBSERVED" -> 2;
            case "INFERRED" -> 1;
            default -> 0;
        };
    }

    private String combineLinkStatus(NodeRuntime sourceRuntime, NodeRuntime targetRuntime) {
        int severity = Math.max(
                statusSeverity(sourceRuntime == null ? "UNKNOWN" : sourceRuntime.status()),
                statusSeverity(targetRuntime == null ? "UNKNOWN" : targetRuntime.status())
        );
        if (severity >= 5) {
            return "FAILED";
        }
        if (severity == 4) {
            return "STALE";
        }
        if (severity == 3) {
            return "DEGRADED";
        }
        if (severity == 2) {
            return "IDLE";
        }
        return "RUNNING";
    }

    private List<String> toStringList(Object value) {
        if (!(value instanceof Iterable<?> iterable)) {
            return List.of();
        }
        List<String> results = new ArrayList<>();
        for (Object item : iterable) {
            if (item != null) {
                results.add(String.valueOf(item));
            }
        }
        return results;
    }

    private static NodeDefinition sourceNode(String name, String description) {
        return new NodeDefinition(name, "source", 0, "SOURCE", KafkaTopics.CRYPTO_TRADES, null, false, false, description);
    }

    private static NodeDefinition topicNode(String name, String category, int layer, String runtimeRef, boolean required, String description) {
        return new NodeDefinition(name, category, layer, "TOPIC", runtimeRef, null, required, true, description);
    }

    private static NodeDefinition discoveredTopicNode(String runtimeRef, boolean required) {
        String category = deriveTableOrTopicCategory(runtimeRef);
        int layer = deriveLayer(category);
        String displayName = runtimeRef + " (Kafka)";
        return new NodeDefinition(
                displayName,
                category,
                layer,
                "TOPIC",
                runtimeRef,
                null,
                required,
                true,
                "auto-discovered Kafka topic");
    }

    private static NodeDefinition jobNode(String name, String runtimeRef, boolean required, String description) {
        return new NodeDefinition(name, "dwd", 2, "JOB", runtimeRef, null, required, true, description);
    }

    private static NodeDefinition discoveredJobNode(String runtimeRef, boolean required) {
        return new NodeDefinition(
                runtimeRef,
                "compute",
                2,
                "JOB",
                runtimeRef,
                null,
                required,
                true,
                "auto-discovered Flink job");
    }

    private static NodeDefinition tableNode(String name, String category, int layer, String runtimeRef,
                                            String timeColumn, boolean required, boolean continuous, String description) {
        return new NodeDefinition(name, category, layer, "TABLE", runtimeRef, timeColumn, required, continuous, description);
    }

    private static NodeDefinition discoveredTableNode(String runtimeRef) {
        String category = deriveTableOrTopicCategory(runtimeRef);
        return new NodeDefinition(
                runtimeRef,
                category,
                deriveLayer(category),
                "TABLE",
                runtimeRef,
                null,
                false,
                isContinuousTable(runtimeRef),
                "auto-discovered lineage table");
    }

    private static String deriveTableOrTopicCategory(String runtimeRef) {
        if (runtimeRef == null) {
            return "runtime";
        }
        String normalized = runtimeRef.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("ods_")) {
            return "ods";
        }
        if (normalized.startsWith("dwd_")) {
            return "dwd";
        }
        if (normalized.startsWith("dws_")) {
            return "dws";
        }
        if (normalized.startsWith("ads_")) {
            return "ads";
        }
        if (normalized.contains("alert")) {
            return "ads";
        }
        return "runtime";
    }

    private static int deriveLayer(String category) {
        return switch (String.valueOf(category).toLowerCase(Locale.ROOT)) {
            case "ods" -> 1;
            case "dwd" -> 2;
            case "dws" -> 3;
            case "ads" -> 4;
            default -> 2;
        };
    }

    private static boolean isContinuousTable(String runtimeRef) {
        if (runtimeRef == null) {
            return false;
        }
        String normalized = runtimeRef.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("ods_") || normalized.startsWith("dwd_") || normalized.startsWith("dws_")) {
            return true;
        }
        return normalized.startsWith("ads_feature_snapshot")
                || normalized.startsWith("ads_model_signal")
                || normalized.startsWith("ads_dq_metrics")
                || normalized.startsWith("ads_source_health");
    }

    private static NodeDefinition apiNode(String name, String description) {
        return new NodeDefinition(name, "api", 5, "API", name, null, false, true, description);
    }

    private record NodeDefinition(
            String name,
            String category,
            int layer,
            String kind,
            String runtimeRef,
            String timeColumn,
            boolean required,
            boolean continuous,
            String description
    ) {}

    private record LinkDefinition(
            String source,
            String target,
            String protocol,
            String description
    ) {}

    private record RuntimeContext(
            long now,
            KafkaTopicMonitorService.TopicHealthSnapshot topicHealth,
            Map<String, Object> flinkStats,
            Map<String, LatencyMonitorService.LatencySnapshot> latencySnapshots,
            Map<String, TableStorageSnapshot> tableStorage
    ) {
        List<Map<String, Object>> flinkJobs() {
            Object jobs = flinkStats.get("jobs");
            if (!(jobs instanceof List<?> rawJobs)) {
                return List.of();
            }
            List<Map<String, Object>> result = new ArrayList<>();
            for (Object rawJob : rawJobs) {
                if (rawJob instanceof Map<?, ?> jobMap) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    for (Map.Entry<?, ?> entry : jobMap.entrySet()) {
                        if (entry.getKey() != null) {
                            item.put(String.valueOf(entry.getKey()), entry.getValue());
                        }
                    }
                    result.add(item);
                }
            }
            return result;
        }

        List<String> requiredFlinkJobs() {
            Object jobs = flinkStats.get("requiredJobs");
            if (!(jobs instanceof Iterable<?> iterable)) {
                return List.of();
            }
            List<String> result = new ArrayList<>();
            for (Object item : iterable) {
                if (item != null) {
                    String jobName = String.valueOf(item).trim();
                    if (!jobName.isBlank()) {
                        result.add(jobName);
                    }
                }
            }
            return result;
        }
    }

    private record TableStorageSnapshot(
            String table,
            long rows,
            LocalDateTime lastWriteTime
    ) {}

    private record NodeRuntime(
            String status,
            boolean healthy,
            String reason,
            Long lastSeenTime,
            Long lastSeenAgeMs,
            Double throughputPerSecond,
            long lagSeconds,
            String runtimeSource
    ) {}

    private record CachedGraph(long createdAt, RuntimeLineageGraph graph) {}

    public record RuntimeLineageGraph(
            List<Map<String, Object>> nodes,
            List<Map<String, Object>> links,
            Map<String, Object> summary
    ) {
        public RuntimeLineageGraph {
            nodes = List.copyOf(nodes);
            links = List.copyOf(links);
            summary = Map.copyOf(summary);
        }
    }

    private static LinkDefinition link(String source, String target, String protocol, String description) {
        return new LinkDefinition(source, target, protocol, description);
    }
}
