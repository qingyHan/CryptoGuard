package com.crypto.collector.service;

import com.crypto.common.constants.RedisKeys;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.entity.TradeDlqEnvelope;
import com.crypto.common.utils.JsonUtil;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import com.crypto.common.constants.KafkaTopics;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.BlockingDeque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.ObjLongConsumer;

/**
 * 交易事件处理器
 * <p>
 * 原 {@code DataCollectorService.handleTradeEvent()} 及相关辅助逻辑
 * 按单一职责原则提取至本类，职责包含：
 * <ul>
 * <li>事件合法性校验与 DQ 分数计算；</li>
 * <li>标准化交易所来源标识；</li>
 * <li>Redis 实时市场状态写入（market:source:*）；</li>
 * <li>Kafka 异步发送及吞吐量统计；</li>
 * <li>Redis 操作失败降级与限流日志。</li>
 * </ul>
 * </p>
 *
 */
@Slf4j
@Component
public class TradeEventProcessor {

    private static final int DEFAULT_HOT_KEY_SNAPSHOT_LIMIT = 5;

    private final KafkaTemplate<String, String>     kafkaTemplate;
    private final StringRedisTemplate               redisTemplate;
    private final LakehouseArchiveService           lakehouseArchiveService;
    private final LakehouseParquetArchiveService    lakehouseParquetArchiveService;
    /** DQ score / source 归一化的 SSOT；本类不再维护私有实现。 */
    private final TradeEventEnricher                tradeEventEnricher;
    private volatile DqMetricsService dqMetricsService;

    /** 全局消息计数（也由 CollectorMonitorDaemon 读取）。*/
    private final AtomicLong messageCount            = new AtomicLong(0);
    private final AtomicLong processedEventCount     = new AtomicLong(0);
    private final AtomicLong droppedEventCount       = new AtomicLong(0);
    /** 兼容旧监控契约；无损入口不再节流或合并离散交易，因此始终为 0。 */
    private final AtomicLong throttledEventCount     = new AtomicLong(0);
    private final AtomicLong coalescedEventCount     = new AtomicLong(0);
    private final AtomicLong redisFailureCounter     = new AtomicLong(0);
    /** Kafka 生产失败累计；可由 CollectorMonitorDaemon 暴露到 Prometheus。 */
    private final AtomicLong kafkaSendFailureCount   = new AtomicLong(0);
    /** 最近一次 Kafka broker 确认写入的时间（ms），0 表示从未成功；就绪探针据此判断采集是否真正落到 Kafka。 */
    private final AtomicLong lastKafkaAckAtMs        = new AtomicLong(0);

    /**
     * 采集出口事件时间滞后：Kafka 发送时刻 − 交易所事件时间。
     * 端到端延迟链的第一段（后续段：Flink KafkaSource 自带 currentEmitEventTimeLag、
     * API http_server_requests 直方图、WS ws_push_event_time_lag_ms）。
     * 按 source 打标签（N-15）：单个交易所积压不会被其余来源的低延迟平均掉。source 是归一化后的交易所名，
     * 取值有限。经 setter 可选注入（手工构造的测试无 MeterRegistry 时不记录）。
     * 上限取 5 分钟：DQ 罚分到 120s 才归零，直方图须覆盖到那之后。
     */
    private volatile io.micrometer.core.instrument.MeterRegistry lagMeterRegistry;
    private final Map<String, io.micrometer.core.instrument.DistributionSummary> eventTimeLagBySource =
            new ConcurrentHashMap<>();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMeterRegistry(io.micrometer.core.instrument.MeterRegistry meterRegistry) {
        this.lagMeterRegistry = meterRegistry;
        eventTimeLagBySource.clear();
    }

    private io.micrometer.core.instrument.DistributionSummary eventTimeLagSummary(String source) {
        io.micrometer.core.instrument.MeterRegistry registry = lagMeterRegistry;
        if (registry == null) {
            return null;
        }
        String tag = source == null || source.isBlank() ? "unknown" : source;
        return eventTimeLagBySource.computeIfAbsent(tag, key -> io.micrometer.core.instrument.DistributionSummary
                .builder("collector.event.time.lag.ms")
                .description("Collector egress lag: kafka-send time minus exchange event time (ms)")
                .tag("source", key)
                .publishPercentileHistogram()
                .maximumExpectedValue(300_000.0)
                .register(registry));
    }
    private final AtomicLong lastKafkaFailureLogTs   = new AtomicLong(0);
    private static final long KAFKA_FAILURE_LOG_INTERVAL_MS = 10_000L;
    private final AtomicLong lastRedisFailureLogTs   = new AtomicLong(0);
    private final AtomicLong lastIngressTrackerCleanupTs = new AtomicLong(0);
    private final AtomicBoolean ingressRunning       = new AtomicBoolean(false);
    private final Map<String, IngressHotKeyTracker> ingressHotKeyTrackers = new ConcurrentHashMap<>();

    /**
     * ingest 端 trade-id 级 LRU 去重：每 (source|symbol) 维护最近 N 个 tradeId，
     * 命中即丢弃。覆盖 WebSocket 断线重连导致交易所重放近 N 秒消息的场景。
     * 单线程 ingress worker，故无须加同步；Map 大小受 source*symbol 数控制。
     */
    private static final int RECENT_TRADE_ID_PER_SYMBOL = 4096;
    private final Map<String, java.util.LinkedHashMap<Long, Boolean>> recentTradeIdsByKey = new ConcurrentHashMap<>();
    private final AtomicLong ingestDedupHits = new AtomicLong(0);

    /** 入队时冻结所有权，不能在出队时借用新 leader 的代次。 */
    private record PendingTrade(TradeEvent event, long generation, String runId) {}
    private BlockingDeque<PendingTrade> ingressQueue;
    private Thread ingressWorker;

    @Value("${collector.source-health.redis-error-log-interval-ms:30000}")
    private long redisErrorLogIntervalMs;
    @Value("${collector.ingress.queue-capacity:10000}")
    private int ingressQueueCapacity;
    @Value("${collector.ingress.pressure-threshold-ratio:0.8}")
    private double ingressPressureThresholdRatio;
    @Value("${collector.ingress.hot-key-window-ms:1000}")
    private long ingressHotKeyWindowMs;
    @Value("${collector.ingress.hot-key-state-ttl-ms:300000}")
    private long ingressHotKeyStateTtlMs;
    @Value("${collector.kafka.dlq-topic:" + KafkaTopics.CRYPTO_TRADES_DLQ + "}")
    private String kafkaDlqTopic;

    /**
     * Kafka 消息发送回调（count, nowMs）——由 DataCollectorService 在构造 CollectorMonitorDaemon 后注入。
     * 防止对 CollectorMonitorDaemon（POJO）的直接引用导致循环依赖。
     */
    private ObjLongConsumer<Long> onMessageSentCallback = (count, now) -> {};

    /** Binance 来源符号新鲜度回调（回指 BinanceEndpointManager）。*/
    private BiConsumer<String, String> onBinanceFresh = (src, std) -> {};

    /**
     * Fencing 入口：由 DataCollectorService 在 PostConstruct 后注入。
     * 默认值为"始终是 leader"，仅在单实例/未配置 leadership 场景使用；
     * DataCollectorService 注入当前所有权及连接代次；过期事件在去重记账前拒绝。
     * 此检查不是跨 Redis、归档和 Kafka 的原子事务。
     */
    private java.util.function.Supplier<Boolean> leadershipActiveSupplier = () -> Boolean.TRUE;
    /** 当前进程的 runId，附在 Kafka header 供链路追踪；不替代存储端 fencing。 */
    private java.util.function.Supplier<String> leadershipRunIdSupplier = () -> null;
    private java.util.function.LongSupplier leadershipGenerationSupplier = () -> 0L;

    public void setLeadershipGate(java.util.function.Supplier<Boolean> activeSupplier,
                                   java.util.function.Supplier<String> runIdSupplier) {
        setLeadershipGate(activeSupplier, runIdSupplier, () -> 0L);
    }

    public void setLeadershipGate(java.util.function.Supplier<Boolean> activeSupplier,
                                   java.util.function.Supplier<String> runIdSupplier,
                                   java.util.function.LongSupplier generationSupplier) {
        if (activeSupplier != null) {
            this.leadershipActiveSupplier = activeSupplier;
        }
        if (runIdSupplier != null) {
            this.leadershipRunIdSupplier = runIdSupplier;
        }
        if (generationSupplier != null) this.leadershipGenerationSupplier = generationSupplier;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setDqMetricsService(DqMetricsService dqMetricsService) {
        this.dqMetricsService = dqMetricsService;
    }

    public TradeEventProcessor(
            KafkaTemplate<String, String> kafkaTemplate,
            StringRedisTemplate redisTemplate,
            LakehouseArchiveService lakehouseArchiveService,
            LakehouseParquetArchiveService lakehouseParquetArchiveService,
            TradeEventEnricher tradeEventEnricher) {
        this.kafkaTemplate               = kafkaTemplate;
        this.redisTemplate               = redisTemplate;
        this.lakehouseArchiveService     = lakehouseArchiveService;
        this.lakehouseParquetArchiveService = lakehouseParquetArchiveService;
        this.tradeEventEnricher          = tradeEventEnricher;
    }

    @PostConstruct
    public void init() {
        int capacity = Math.max(1, ingressQueueCapacity);
        ingressQueue = new LinkedBlockingDeque<>(capacity);
        ingressRunning.set(true);
        ingressWorker = new Thread(this::runIngressLoop, "collector-trade-event-worker");
        ingressWorker.setDaemon(true);
        ingressWorker.start();
        log.info("TradeEventProcessor ingress queue initialized: capacity={}", capacity);
    }

    @PreDestroy
    public void shutdown() {
        ingressRunning.set(false);
        Thread worker = ingressWorker;
        if (worker != null) {
            worker.interrupt();
            try {
                worker.join(10_000L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                log.warn("Interrupted while waiting for collector ingress drain");
            }
            if (worker.isAlive()) {
                log.error("Collector ingress shutdown timed out with {} queued events",
                        ingressQueue == null ? 0 : ingressQueue.size());
            }
        }
    }

    /**
     * 注入 Kafka 消息发送后回调（DataCollectorService 初始化 CollectorMonitorDaemon 后调用）。
     */
    public void setOnMessageSentCallback(ObjLongConsumer<Long> callback) {
        this.onMessageSentCallback = (callback != null) ? callback : (c, n) -> {};
    }

    /**
     * 注入 Binance 来源符号新鲜度回调（回指 BinanceEndpointManager::markSymbolFresh）。
     */
    public void setOnBinanceFresh(BiConsumer<String, String> callback) {
        this.onBinanceFresh = (callback != null) ? callback : (s, t) -> {};
    }

    /** 获取 MessageCount 引用（CollectorMonitorDaemon 使用同一实例）。*/
    public AtomicLong getMessageCount() {
        return messageCount;
    }

    public long getProcessedEventCount() {
        return processedEventCount.get();
    }

    public long getDroppedEventCount() {
        return droppedEventCount.get();
    }

    /** 兼容旧状态接口；无损背压入口不会主动节流。 */
    public long getThrottledEventCount() {
        return throttledEventCount.get();
    }

    /** 兼容旧状态接口；离散交易不做事件合并。 */
    public long getCoalescedEventCount() {
        return coalescedEventCount.get();
    }

    public int getIngressQueueDepth() {
        BlockingDeque<PendingTrade> queue = ingressQueue;
        return queue == null ? 0 : queue.size();
    }

    public int getIngressQueueCapacity() {
        BlockingDeque<PendingTrade> queue = ingressQueue;
        return queue == null ? Math.max(1, ingressQueueCapacity) : queue.size() + queue.remainingCapacity();
    }

    public boolean isIngressPressureMode() {
        BlockingDeque<PendingTrade> queue = ingressQueue;
        return queue != null && isIngressPressureMode(queue);
    }

    public double getIngressPressureRatio() {
        int capacity = getIngressQueueCapacity();
        if (capacity <= 0) {
            return 0.0d;
        }
        return (double) getIngressQueueDepth() / capacity;
    }

    public List<Map<String, Object>> getIngressHotKeySnapshot() {
        return getIngressHotKeySnapshot(DEFAULT_HOT_KEY_SNAPSHOT_LIMIT);
    }

    public List<Map<String, Object>> getIngressHotKeySnapshot(int limit) {
        int maxItems = Math.max(1, limit);
        long now = System.currentTimeMillis();
        long windowMs = Math.max(1L, ingressHotKeyWindowMs);
        List<Map<String, Object>> snapshot = new ArrayList<>();
        ingressHotKeyTrackers.forEach((hotKey, tracker) -> {
            IngressHotKeySnapshot item = tracker.snapshot(hotKey, now, windowMs);
            if (item != null) {
                Map<String, Object> row = new ConcurrentHashMap<>();
                row.put("key", item.hotKey());
                row.put("acceptedInWindow", item.acceptedInWindow());
                row.put("totalAccepted", item.totalAccepted());
                row.put("throttled", item.throttled());
                row.put("coalesced", item.coalesced());
                row.put("lastAcceptedAt", item.lastAcceptedAt());
                row.put("lastSeenAt", item.lastSeenAt());
                snapshot.add(row);
            }
        });
        snapshot.sort(Comparator
                .comparingLong((Map<String, Object> row) -> ((Number) row.get("acceptedInWindow")).longValue())
                .thenComparingLong(row -> ((Number) row.get("totalAccepted")).longValue())
                .reversed());
        if (snapshot.size() <= maxItems) {
            return snapshot;
        }
        return new ArrayList<>(snapshot.subList(0, maxItems));
    }

    // ── Public API ────────────────────────────────────────────────────────────

    /**
     * 处理交易事件主入口。
     * <p>
     * 调用链：校验 → 标准化 → DQ 分数 → Redis 状态写入 → Kafka 异步发送 → 统计更新。
     * </p>
     *
     * @param tradeEvent 原始交易事件，允许来自 OKX / Binance / Bybit
     */
    public void process(TradeEvent tradeEvent) {
        process(tradeEvent, leadershipGenerationSupplier.getAsLong());
    }

    /** 连接回调显式传入创建时的代次，重获锁不能使旧连接恢复写入权限。 */
    public void process(TradeEvent tradeEvent, long generation) {
        if (tradeEvent == null) {
            return;
        }
        PendingTrade pending = new PendingTrade(tradeEvent, generation, leadershipRunIdSupplier.get());
        BlockingDeque<PendingTrade> queue = ingressQueue;
        if (queue == null || !ingressRunning.get()) {
            processInternal(pending);
            processedEventCount.incrementAndGet();
            return;
        }
        long now = System.currentTimeMillis();
        cleanupIngressHotKeyTrackersIfNeeded(now);
        String hotKey = buildIngressHotKey(tradeEvent);
        boolean interrupted = false;
        for (;;) {
            try {
                // 交易是不可覆盖的离散事实。队列满时阻塞生产者，形成真实背压，
                // 不再以丢最旧、丢最新或热点限流换取表面吞吐。
                queue.putLast(pending);
                markIngressAccepted(hotKey, now);
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
                return;
            } catch (InterruptedException ex) {
                if (!ingressRunning.get()) {
                    // 关闭期间 worker 不再接收新任务，保留当前事实并在调用线程完成一次处理。
                    processInternal(pending);
                    processedEventCount.incrementAndGet();
                    Thread.currentThread().interrupt();
                    return;
                }
                interrupted = true;
            }
        }
    }

    private void runIngressLoop() {
        while (ingressRunning.get() || (ingressQueue != null && !ingressQueue.isEmpty())) {
            try {
                PendingTrade tradeEvent = ingressQueue == null ? null : ingressQueue.pollFirst(1, TimeUnit.SECONDS);
                if (tradeEvent == null) {
                    continue;
                }
                processInternal(tradeEvent);
                processedEventCount.incrementAndGet();
            } catch (InterruptedException ex) {
                // 关闭期间的中断不能丢弃已接收事件；循环会先排空队列再退出工作线程。
                if (ingressRunning.get()) {
                    Thread.currentThread().interrupt();
                    break;
                }
            } catch (Exception ex) {
                log.error("Collector ingress worker error: {}", ex.getMessage(), ex);
            }
        }
    }

    private boolean acceptsOwnership(PendingTrade pending) {
        if (pending.generation() == leadershipGenerationSupplier.getAsLong()
                && Boolean.TRUE.equals(leadershipActiveSupplier.get())) return true;
        droppedEventCount.incrementAndGet();
        return false;
    }

    private void processInternal(PendingTrade pending) {
        try {
            if (!acceptsOwnership(pending)) return;
            TradeEvent tradeEvent = pending.event();
            if (tradeEvent.getEventType() == null || tradeEvent.getEventType().isBlank()) {
                tradeEvent.setEventType("trade");
            }

            // 富化（源归一化、symbol 映射、DQ 评分）统一委托给 TradeEventEnricher。
            // 记录映射前的 sourceSymbol 用于 binance 新鲜度回调。
            String sourceSymbol = tradeEvent.getSourceSymbol();
            boolean enriched = tradeEventEnricher.enrich(tradeEvent);
            if (!enriched) {
                return;
            }
            String source = tradeEvent.getSourceExchange();
            String symbol = tradeEvent.getSymbol();

            String json = JsonUtil.toJson(tradeEvent);
            if (json == null || json.isEmpty()) {
                log.warn("Failed to serialize trade event: {}", tradeEvent);
                return;
            }
            // 富化可能读取映射并阻塞；再次验证，拒绝事件不得污染去重表和来源新鲜度。
            if (!acceptsOwnership(pending)) return;

            // ingest 端 LRU 去重；命中即跳过，避免断线重连导致的重复 tradeId 流入下游
            if (isDuplicateTradeId(source, symbol, tradeEvent.getTradeId())) {
                ingestDedupHits.incrementAndGet();
                if (log.isDebugEnabled()) {
                    log.debug("Drop duplicate trade id source={} symbol={} tradeId={}",
                            source, symbol, tradeEvent.getTradeId());
                }
                return;
            }

            if ("binance".equals(source)) onBinanceFresh.accept(sourceSymbol, symbol);

            try {
                updateSourceMarketState(symbol, source, tradeEvent);
                DqMetricsService metrics = dqMetricsService;
                if (metrics != null) {
                    metrics.updateDqMetrics(symbol, tradeEvent, 1);
                    metrics.markRedisOperationSuccess();
                }
            } catch (Exception e) {
                logRedisOperationFailure("realtime-state-update", source, symbol, e);
            }

            lakehouseArchiveService.append(tradeEvent, json);
            lakehouseParquetArchiveService.append(tradeEvent);

            org.springframework.messaging.support.MessageBuilder<String> mb =
                    org.springframework.messaging.support.MessageBuilder.withPayload(json)
                            .setHeader(org.springframework.kafka.support.KafkaHeaders.TOPIC, KafkaTopics.CRYPTO_TRADES)
                            .setHeader(org.springframework.kafka.support.KafkaHeaders.KEY, symbol);
            String runId = pending.runId();
            if (runId != null && !runId.isBlank()) {
                mb.setHeader("x-leadership-run-id", runId);
            }
            // 出口事件时间滞后（发送发起时刻口径，不含 broker ack 往返）
            io.micrometer.core.instrument.DistributionSummary lagSummary = eventTimeLagSummary(source);
            if (lagSummary != null && tradeEvent.getEventTime() != null && tradeEvent.getEventTime() > 0) {
                long lagMs = System.currentTimeMillis() - tradeEvent.getEventTime();
                if (lagMs >= 0) {
                    lagSummary.record(lagMs);
                }
            }

            try {
                kafkaTemplate.send(mb.build()).whenComplete((result, ex) -> {
                    if (ex != null) {
                        handleKafkaSendFailure(tradeEvent, json, ex);
                    } else {
                        long count = messageCount.incrementAndGet();
                        long now   = System.currentTimeMillis();
                        lastKafkaAckAtMs.set(now);
                        onMessageSentCallback.accept(count, now);
                    }
                });
            } catch (RuntimeException sendFailure) {
                // KafkaTemplate 可能在返回 future 前同步拒绝请求（如序列化或 producer 初始化失败）；
                // 该分支必须进入与异步失败一致的持久恢复合同。
                handleKafkaSendFailure(tradeEvent, json, sendFailure);
            }

            if (log.isDebugEnabled()) {
                log.debug("Trade Event: {} - Price: {}, Quantity: {}",
                        tradeEvent.getSymbol(), tradeEvent.getPrice(), tradeEvent.getQuantity());
            }

        } catch (Exception e) {
            // 关键路径异常完整堆栈直接 error，便于线上排障；不再吞到 debug 级
            log.error("Error processing trade event", e);
        }
    }

    /**
     * 处理 Kafka 生产回调失败：累计 metric、限频打印完整堆栈、
     * 尝试投递到 DLQ topic（best-effort，DLQ 也失败则只计数不递归）。
     * DLQ 使用结构化 {@link TradeDlqEnvelope}，保留原始 topic/key/eventId 与失败上下文，
     * 由人工触发的 {@code DlqReplayJob} 在成功发布原始事件后提交 offset。
     */
    private void handleKafkaSendFailure(TradeEvent tradeEvent, String payloadJson, Throwable ex) {
        String symbol = tradeEvent == null ? "" : tradeEvent.getSymbol();
        String source = tradeEvent == null ? "" : tradeEvent.getSourceExchange();
        long total = kafkaSendFailureCount.incrementAndGet();
        long nowTs = System.currentTimeMillis();
        long lastLog = lastKafkaFailureLogTs.get();
        boolean shouldLog = nowTs - lastLog >= KAFKA_FAILURE_LOG_INTERVAL_MS
                && lastKafkaFailureLogTs.compareAndSet(lastLog, nowTs);
        if (shouldLog) {
            log.error("Kafka send failure symbol={} source={} totalFailures={} payloadBytes={}",
                    symbol, source, total, payloadJson == null ? 0 : payloadJson.length(), ex);
        }
        String dlqTopic = kafkaDlqTopic;
        if (dlqTopic == null || dlqTopic.isBlank()) {
            return;
        }
        try {
            TradeDlqEnvelope envelope = TradeDlqEnvelope.builder()
                    .schemaVersion(TradeDlqEnvelope.SCHEMA_ID)
                    .originalTopic(KafkaTopics.CRYPTO_TRADES)
                    .originalKey(symbol)
                    .eventId(tradeEvent == null ? null : tradeEvent.getEventId())
                    .payload(payloadJson)
                    .failureType(ex == null ? "unknown" : ex.getClass().getName())
                    .failureMessage(safeFailureMessage(ex))
                    .failedAtEpochMs(nowTs)
                    .replayAttempts(0)
                    .build();
            String envelopeJson = JsonUtil.toJson(envelope);
            // 先建立本地持久化屏障，再尝试远端 DLQ；即使 broker 和进程随后不可用，
            // 运维仍可从 lakehouse/dlq/collector-recovery.jsonl 恢复该信封。
            try {
                lakehouseArchiveService.persistDurableRecovery("kafka_send_failure", nowTs, envelope);
            } catch (Exception persistenceError) {
                // 本地磁盘故障不应阻止远端 DLQ 尝试；两条恢复路径相互独立。
                log.error("Kafka failure recovery could not persist locally symbol={} path=lakehouse/dlq",
                        symbol, persistenceError);
            }
            try {
                kafkaTemplate.send(dlqTopic, symbol, envelopeJson).whenComplete((r, dlqEx) -> {
                    if (dlqEx != null && shouldLog) {
                        log.error("Kafka DLQ send also failed symbol={} dlqTopic={}", symbol, dlqTopic, dlqEx);
                    }
                });
            } catch (Exception dlqInvokeErr) {
                if (shouldLog) {
                    log.error("Kafka DLQ template invocation failed symbol={}", symbol, dlqInvokeErr);
                }
            }
        } catch (Exception dlqInvokeErr) {
            if (shouldLog) {
                log.error("Kafka DLQ template invocation failed symbol={}", symbol, dlqInvokeErr);
            }
        }
    }

    private String safeFailureMessage(Throwable failure) {
        if (failure == null || failure.getMessage() == null) {
            return "unknown";
        }
        String message = failure.getMessage().replaceAll("[\\r\\n\\t]+", " ").trim();
        return message.length() <= 500 ? message : message.substring(0, 500);
    }

    public long getLastKafkaAckAtMs() {
        return lastKafkaAckAtMs.get();
    }

    public long getKafkaSendFailureCount() {
        return kafkaSendFailureCount.get();
    }

    // ── Internals ─────────────────────────────────────────────────────────────

    private void markIngressAccepted(String hotKey, long now) {
        if (hotKey == null) {
            return;
        }
        ingressHotKeyTrackers
                .computeIfAbsent(hotKey, ignored -> new IngressHotKeyTracker())
                .recordAccepted(now, Math.max(1L, ingressHotKeyWindowMs));
    }

    private void cleanupIngressHotKeyTrackersIfNeeded(long now) {
        long cleanupIntervalMs = Math.max(5_000L, Math.min(Math.max(1L, ingressHotKeyStateTtlMs), 60_000L));
        long lastCleanup = lastIngressTrackerCleanupTs.get();
        if ((now - lastCleanup) < cleanupIntervalMs || !lastIngressTrackerCleanupTs.compareAndSet(lastCleanup, now)) {
            return;
        }
        long ttlMs = Math.max(cleanupIntervalMs, ingressHotKeyStateTtlMs);
        ingressHotKeyTrackers.entrySet().removeIf(entry -> entry.getValue().isExpired(now, ttlMs));
    }

    private boolean isIngressPressureMode(BlockingDeque<PendingTrade> queue) {
        int capacity = queue == null ? Math.max(1, ingressQueueCapacity) : queue.size() + queue.remainingCapacity();
        if (capacity <= 0) {
            return false;
        }
        double ratio = (double) queue.size() / capacity;
        return ratio >= Math.max(0.0d, ingressPressureThresholdRatio);
    }

    private String buildIngressHotKey(TradeEvent tradeEvent) {
        if (tradeEvent == null) {
            return null;
        }
        String source = tradeEventEnricher.normalizeSource(tradeEvent.getSourceExchange());
        if (source == null) {
            return null;
        }
        String symbol = normalizeIngressSymbol(firstNonBlank(tradeEvent.getSourceSymbol(), tradeEvent.getSymbol()));
        if (symbol == null || symbol.isBlank()) {
            return null;
        }
        return source + "|" + symbol;
    }

    private String normalizeIngressSymbol(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            return null;
        }
        return symbol.trim()
                .replace('/', '-')
                .replace('_', '-')
                .replace(" ", "")
                .toUpperCase();
    }

    private String firstNonBlank(String primary, String secondary) {
        if (primary != null && !primary.isBlank()) {
            return primary;
        }
        if (secondary != null && !secondary.isBlank()) {
            return secondary;
        }
        return null;
    }

    // normalizeSource / computeDqScore 已迁移到 TradeEventEnricher（SSOT）。

    /**
     * 将实时价格、DQ 分数及来源心跳写入 Redis（2min / 5min TTL）。
     */
    private void updateSourceMarketState(String symbol, String source, TradeEvent event) {
        long now = System.currentTimeMillis();

        Map<String, Object> payload = new ConcurrentHashMap<>();
        payload.put("symbol",      symbol);
        payload.put("sourceSymbol",event.getSourceSymbol());
        payload.put("source",      source);
        payload.put("price",       event.getPrice());
        payload.put("dqScore",     event.getDqScore());
        payload.put("latencyMs",   event.getLatencyMs() == null ? 0L : event.getLatencyMs());
        payload.put("eventTime",   event.getEventTime());
        payload.put("ingestTime",  now);

        // 每个 Redis SET 独立 try-catch，避免首个失败让后续 last_seen 缺失，
        // 触发监控系统误判"数据源静默"。失败的具体 key 写 debug，整体由
        // logRedisOperationFailure 限频汇总。
        setRedisQuiet(RedisKeys.buildMarketSourceStateKey(source, symbol), JsonUtil.toJson(payload),
                2, TimeUnit.MINUTES);
        if (event.getPrice() != null) {
            setRedisQuiet(RedisKeys.buildMarketSourcePriceKey(source, symbol), event.getPrice().toPlainString(),
                    2, TimeUnit.MINUTES);
        }
        if (event.getDqScore() != null) {
            setRedisQuiet(RedisKeys.buildMarketSourceDqKey(source, symbol), event.getDqScore().toPlainString(),
                    2, TimeUnit.MINUTES);
        }
        setRedisQuiet(RedisKeys.buildSourceLastSeenKey(source, symbol), String.valueOf(now),
                5, TimeUnit.MINUTES);
        setRedisQuiet(RedisKeys.buildSourceLastSeenKey(source), String.valueOf(now), 5, TimeUnit.MINUTES);
        if (event.getSourceSymbol() != null && !event.getSourceSymbol().isBlank()) {
            setRedisQuiet(RedisKeys.buildSourceLastSeenKey(source, event.getSourceSymbol().trim()),
                    String.valueOf(now), 5, TimeUnit.MINUTES);
        }
    }

    /**
     * LRU dedup：返回 true 表示已经见过，应该丢弃。
     * tradeId 为 null 时不去重（避免合成 ID 误判）。
     */
    private boolean isDuplicateTradeId(String source, String symbol, Long tradeId) {
        if (tradeId == null) {
            return false;
        }
        String key = source + "|" + symbol;
        java.util.LinkedHashMap<Long, Boolean> lru = recentTradeIdsByKey.computeIfAbsent(key, k ->
                new java.util.LinkedHashMap<>(64, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<Long, Boolean> eldest) {
                        return size() > RECENT_TRADE_ID_PER_SYMBOL;
                    }
                });
        synchronized (lru) {
            Boolean prev = lru.put(tradeId, Boolean.TRUE);
            return prev != null;
        }
    }

    public long getIngestDedupHits() {
        return ingestDedupHits.get();
    }

    private void setRedisQuiet(String key, String value, long ttl, TimeUnit unit) {
        if (value == null) {
            return;
        }
        try {
            redisTemplate.opsForValue().set(key, value, ttl, unit);
        } catch (Exception e) {
            if (log.isDebugEnabled()) {
                log.debug("Redis SET failed key={} err={}", key, e.getMessage());
            }
            // 累计计数；首次或限频窗口到才打 warn
            redisFailureCounter.incrementAndGet();
        }
    }

    private void logRedisOperationFailure(String stage, String source, String symbol, Exception e) {
        long now   = System.currentTimeMillis();
        redisFailureCounter.incrementAndGet();
        long last  = lastRedisFailureLogTs.get();
        long interval = Math.max(1000L, redisErrorLogIntervalMs);

        if ((now - last) >= interval && lastRedisFailureLogTs.compareAndSet(last, now)) {
            log.warn("Redis unavailable during {} (source={}, symbol={}), failuresInWindow={}, latestErr={}",
                    stage, source, symbol, redisFailureCounter.getAndSet(0L), e.getMessage());
        } else if (log.isDebugEnabled()) {
            log.debug("Redis failure suppressed during {} (source={}, symbol={}): {}",
                    stage, source, symbol, e.getMessage());
        }
    }

    private static final class IngressHotKeyTracker {
        private long windowStartMs;
        private int acceptedInWindow;
        private long totalAccepted;
        private long lastAcceptedAt;
        private long lastSeenAt;

        synchronized void recordAccepted(long now, long windowMs) {
            lastSeenAt = now;
            if (windowStartMs <= 0 || (now - windowStartMs) >= windowMs) {
                windowStartMs = now;
                acceptedInWindow = 0;
            }
            acceptedInWindow++;
            totalAccepted++;
            lastAcceptedAt = now;
        }

        synchronized boolean isExpired(long now, long ttlMs) {
            return lastSeenAt > 0 && (now - lastSeenAt) > ttlMs;
        }

        synchronized IngressHotKeySnapshot snapshot(String hotKey, long now, long windowMs) {
            if (lastSeenAt <= 0) {
                return null;
            }
            int currentWindowAccepted = acceptedInWindow;
            if (windowStartMs > 0 && (now - windowStartMs) >= windowMs) {
                currentWindowAccepted = 0;
            }
            return new IngressHotKeySnapshot(
                    hotKey,
                    currentWindowAccepted,
                    totalAccepted,
                    0L,
                    0L,
                    lastAcceptedAt,
                    lastSeenAt);
        }
    }

    private record IngressHotKeySnapshot(
            String hotKey,
            int acceptedInWindow,
            long totalAccepted,
            long throttled,
            long coalesced,
            long lastAcceptedAt,
            long lastSeenAt) {
    }
}
