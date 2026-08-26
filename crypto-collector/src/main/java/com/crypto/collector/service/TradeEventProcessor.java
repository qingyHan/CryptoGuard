package com.crypto.collector.service;

import com.crypto.common.constants.RedisKeys;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.JsonUtil;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import com.crypto.common.constants.KafkaTopics;

// BigDecimal / RoundingMode 已随 computeDqScore 迁移到 TradeEventEnricher 后不再使用
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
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
 * 按单一职责原则（A3）提取至本类，职责包含：
 * <ul>
 *   <li>事件合法性校验与 DQ 分数计算；</li>
 *   <li>标准化交易所来源标识；</li>
 *   <li>Redis 实时市场状态写入（market:source:*）；</li>
 *   <li>Kafka 异步发送及吞吐量统计；</li>
 *   <li>Redis 操作失败降级与限流日志。</li>
 * </ul>
 * </p>
 *
 * @author Qingyang Han
 * @since 2.1.0
 */
@Slf4j
@Component
public class TradeEventProcessor {

    private static final int INGRESS_COALESCE_SCAN_LIMIT = 128;
    private static final int DEFAULT_HOT_KEY_SNAPSHOT_LIMIT = 5;

    private final KafkaTemplate<String, String>     kafkaTemplate;
    private final StringRedisTemplate               redisTemplate;
    private final SymbolMappingClient               symbolMappingClient;
    private final LakehouseArchiveService           lakehouseArchiveService;
    private final LakehouseParquetArchiveService    lakehouseParquetArchiveService;
    /** [H-C4] DQ score / source 归一化的 SSOT；本类不再维护私有实现。 */
    private final TradeEventEnricher                tradeEventEnricher;

    /** 全局消息计数（也由 CollectorMonitorDaemon 读取）。*/
    private final AtomicLong messageCount            = new AtomicLong(0);
    private final AtomicLong processedEventCount     = new AtomicLong(0);
    private final AtomicLong droppedEventCount       = new AtomicLong(0);
    private final AtomicLong throttledEventCount     = new AtomicLong(0);
    private final AtomicLong coalescedEventCount     = new AtomicLong(0);
    private final AtomicLong redisFailureCounter     = new AtomicLong(0);
    /** [H-C2] Kafka 生产失败累计；可由 CollectorMonitorDaemon 暴露到 Prometheus。 */
    private final AtomicLong kafkaSendFailureCount   = new AtomicLong(0);

    /**
     * [P0-1 可观测性] 采集出口事件时间滞后：Kafka 发送时刻 − 交易所事件时间。
     * 端到端延迟链的第一段（后续段：Flink KafkaSource 自带 currentEmitEventTimeLag、
     * API http_server_requests 直方图、WS ws_push_event_time_lag_ms）。
     * 经 setter 可选注入（手工构造的测试无 MeterRegistry 时静默跳过）。
     */
    private volatile io.micrometer.core.instrument.DistributionSummary eventTimeLagSummary;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMeterRegistry(io.micrometer.core.instrument.MeterRegistry meterRegistry) {
        if (meterRegistry != null) {
            this.eventTimeLagSummary = io.micrometer.core.instrument.DistributionSummary
                    .builder("collector.event.time.lag.ms")
                    .description("Collector egress lag: kafka-send time minus exchange event time (ms)")
                    .publishPercentileHistogram()
                    .maximumExpectedValue(60_000.0)
                    .register(meterRegistry);
        }
    }
    private final AtomicLong lastKafkaFailureLogTs   = new AtomicLong(0);
    private static final long KAFKA_FAILURE_LOG_INTERVAL_MS = 10_000L;
    private final AtomicLong lastRedisFailureLogTs   = new AtomicLong(0);
    private final AtomicLong lastIngressDropLogTs    = new AtomicLong(0);
    private final AtomicLong lastIngressGuardLogTs   = new AtomicLong(0);
    private final AtomicLong lastIngressTrackerCleanupTs = new AtomicLong(0);
    private final AtomicBoolean redisUnavailable     = new AtomicBoolean(false);
    private final AtomicBoolean ingressRunning       = new AtomicBoolean(false);
    private final Map<String, IngressHotKeyTracker> ingressHotKeyTrackers = new ConcurrentHashMap<>();

    /**
     * [M-C4] ingest 端 trade-id 级 LRU 去重：每 (source|symbol) 维护最近 N 个 tradeId，
     * 命中即丢弃。覆盖 WebSocket 断线重连导致交易所重放近 N 秒消息的场景。
     * 单线程 ingress worker，故无须加同步；Map 大小受 source*symbol 数控制。
     */
    private static final int RECENT_TRADE_ID_PER_SYMBOL = 4096;
    private final Map<String, java.util.LinkedHashMap<Long, Boolean>> recentTradeIdsByKey = new ConcurrentHashMap<>();
    private final AtomicLong ingestDedupHits = new AtomicLong(0);

    private BlockingDeque<TradeEvent> ingressQueue;
    private Thread ingressWorker;

    @Value("${collector.source-health.redis-error-log-interval-ms:30000}")
    private long redisErrorLogIntervalMs;
    @Value("${collector.ingress.queue-capacity:10000}")
    private int ingressQueueCapacity;
    @Value("${collector.ingress.drop-log-interval-ms:30000}")
    private long ingressDropLogIntervalMs;
    @Value("${collector.ingress.pressure-threshold-ratio:0.8}")
    private double ingressPressureThresholdRatio;
    @Value("${collector.ingress.hot-key-window-ms:1000}")
    private long ingressHotKeyWindowMs;
    @Value("${collector.ingress.hot-key-max-events-per-window:200}")
    private int ingressHotKeyMaxEventsPerWindow;
    @Value("${collector.ingress.hot-key-min-spacing-ms-under-pressure:100}")
    private long ingressHotKeyMinSpacingMsUnderPressure;
    @Value("${collector.ingress.hot-key-state-ttl-ms:300000}")
    private long ingressHotKeyStateTtlMs;
    @Value("${collector.ingress.hot-key-log-interval-ms:30000}")
    private long ingressHotKeyLogIntervalMs;

    /**
     * Kafka 消息发送回调（count, nowMs）——由 DataCollectorService 在构造 CollectorMonitorDaemon 后注入。
     * 防止对 CollectorMonitorDaemon（POJO）的直接引用导致循环依赖。
     */
    private ObjLongConsumer<Long> onMessageSentCallback = (count, now) -> {};

    /** Binance 来源符号新鲜度回调（回指 BinanceEndpointManager）。*/
    private BiConsumer<String, String> onBinanceFresh = (src, std) -> {};

    /**
     * [H-C3] Fencing 入口：由 DataCollectorService 在 PostConstruct 后注入。
     * 默认值为"始终是 leader"，仅在单实例/未配置 leadership 场景使用；
     * 一旦 DataCollectorService 注册了真正的 supplier，旧 leader 在 GC 唤醒后
     * 由于 leadershipActive=false 不会再向 Kafka 写入，避免 split-brain 双写。
     */
    private java.util.function.Supplier<Boolean> leadershipActiveSupplier = () -> Boolean.TRUE;
    /** 当前 leader 的 runId，附在 Kafka header 用于下游去重；可为空。 */
    private java.util.function.Supplier<String> leadershipRunIdSupplier = () -> null;

    public void setLeadershipGate(java.util.function.Supplier<Boolean> activeSupplier,
                                   java.util.function.Supplier<String> runIdSupplier) {
        if (activeSupplier != null) {
            this.leadershipActiveSupplier = activeSupplier;
        }
        if (runIdSupplier != null) {
            this.leadershipRunIdSupplier = runIdSupplier;
        }
    }

    public TradeEventProcessor(
            KafkaTemplate<String, String> kafkaTemplate,
            StringRedisTemplate redisTemplate,
            SymbolMappingClient symbolMappingClient,
            LakehouseArchiveService lakehouseArchiveService,
            LakehouseParquetArchiveService lakehouseParquetArchiveService,
            TradeEventEnricher tradeEventEnricher) {
        this.kafkaTemplate               = kafkaTemplate;
        this.redisTemplate               = redisTemplate;
        this.symbolMappingClient         = symbolMappingClient;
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

    public long getThrottledEventCount() {
        return throttledEventCount.get();
    }

    public long getCoalescedEventCount() {
        return coalescedEventCount.get();
    }

    public int getIngressQueueDepth() {
        BlockingDeque<TradeEvent> queue = ingressQueue;
        return queue == null ? 0 : queue.size();
    }

    public int getIngressQueueCapacity() {
        BlockingDeque<TradeEvent> queue = ingressQueue;
        return queue == null ? Math.max(1, ingressQueueCapacity) : queue.size() + queue.remainingCapacity();
    }

    public boolean isIngressPressureMode() {
        BlockingDeque<TradeEvent> queue = ingressQueue;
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
        if (tradeEvent == null) {
            return;
        }
        BlockingDeque<TradeEvent> queue = ingressQueue;
        if (queue == null || !ingressRunning.get()) {
            processInternal(tradeEvent);
            processedEventCount.incrementAndGet();
            return;
        }
        long now = System.currentTimeMillis();
        cleanupIngressHotKeyTrackersIfNeeded(now);
        String hotKey = buildIngressHotKey(tradeEvent);
        boolean pressureMode = isIngressPressureMode(queue);

        if (shouldThrottleIngress(hotKey, pressureMode, now, tradeEvent)) {
            return;
        }

        if (pressureMode && tryCoalesceQueuedEvent(queue, hotKey, tradeEvent, now)) {
            markIngressAccepted(hotKey, now);
            return;
        }

        if (queue.offerLast(tradeEvent)) {
            markIngressAccepted(hotKey, now);
            return;
        }

        if (pressureMode && tryCoalesceQueuedEvent(queue, hotKey, tradeEvent, now)) {
            markIngressAccepted(hotKey, now);
            return;
        }

        TradeEvent dropped = queue.pollFirst();
        if (dropped != null) {
            if (queue.offerLast(tradeEvent)) {
                markIngressAccepted(hotKey, now);
                droppedEventCount.incrementAndGet();
                logIngressDrop("drop_oldest_and_keep_latest", tradeEvent);
                return;
            }
            if (!queue.offerFirst(dropped)) {
                log.warn("Collector ingress queue failed to restore dropped event after contention: depth={}, capacity={}, symbol={}, source={}",
                        getIngressQueueDepth(),
                        getIngressQueueCapacity(),
                        dropped.getSymbol(),
                        dropped.getSourceExchange());
            }
        }

        droppedEventCount.incrementAndGet();
        logIngressDrop("drop_latest", tradeEvent);
    }

    private void runIngressLoop() {
        while (ingressRunning.get() || (ingressQueue != null && !ingressQueue.isEmpty())) {
            try {
                TradeEvent tradeEvent = ingressQueue == null ? null : ingressQueue.pollFirst(1, TimeUnit.SECONDS);
                if (tradeEvent == null) {
                    continue;
                }
                processInternal(tradeEvent);
                processedEventCount.incrementAndGet();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                if (!ingressRunning.get()) {
                    break;
                }
            } catch (Exception ex) {
                log.error("Collector ingress worker error: {}", ex.getMessage(), ex);
            }
        }
    }

    private void processInternal(TradeEvent tradeEvent) {
        try {
            if (tradeEvent.getEventType() == null || tradeEvent.getEventType().isBlank()) {
                tradeEvent.setEventType("trade");
            }

            // [H-C4] 富化（源归一化、symbol 映射、DQ 评分）统一委托给 TradeEventEnricher。
            // 记录映射前的 sourceSymbol 用于 binance 新鲜度回调。
            String sourceSymbol = tradeEvent.getSourceSymbol();
            boolean enriched = tradeEventEnricher.enrich(tradeEvent);
            if (!enriched) {
                return;
            }
            String source = tradeEvent.getSourceExchange();
            if ("binance".equals(source)) {
                onBinanceFresh.accept(sourceSymbol, tradeEvent.getSymbol());
            }
            String symbol = tradeEvent.getSymbol();

            // [M-C4] ingest 端 LRU 去重；命中即跳过，避免断线重连导致的重复 tradeId 流入下游
            if (isDuplicateTradeId(source, symbol, tradeEvent.getTradeId())) {
                ingestDedupHits.incrementAndGet();
                if (log.isDebugEnabled()) {
                    log.debug("Drop duplicate trade id source={} symbol={} tradeId={}",
                            source, symbol, tradeEvent.getTradeId());
                }
                return;
            }

            String json = JsonUtil.toJson(tradeEvent);
            if (json == null || json.isEmpty()) {
                log.warn("Failed to serialize trade event: {}", tradeEvent);
                return;
            }

            try {
                updateSourceMarketState(symbol, source, tradeEvent);
            } catch (Exception e) {
                logRedisOperationFailure("realtime-state-update", source, symbol, e);
            }

            lakehouseArchiveService.append(tradeEvent, json);
            lakehouseParquetArchiveService.append(tradeEvent);

            // [H-C3] Leadership fencing：旧 leader GC 唤醒后 leadershipActive 已为 false，
            // 在此切断 Kafka 写入路径，避免双写造成下游乱序。
            if (!Boolean.TRUE.equals(leadershipActiveSupplier.get())) {
                droppedEventCount.incrementAndGet();
                if (log.isDebugEnabled()) {
                    log.debug("Skip Kafka send: leadership not active, symbol={}", symbol);
                }
                return;
            }

            org.springframework.messaging.support.MessageBuilder<String> mb =
                    org.springframework.messaging.support.MessageBuilder.withPayload(json)
                            .setHeader(org.springframework.kafka.support.KafkaHeaders.TOPIC, KafkaTopics.CRYPTO_TRADES)
                            .setHeader(org.springframework.kafka.support.KafkaHeaders.KEY, symbol);
            String runId = leadershipRunIdSupplier.get();
            if (runId != null && !runId.isBlank()) {
                mb.setHeader("x-leadership-run-id", runId);
            }
            // [P0-1] 出口事件时间滞后（发送发起时刻口径，不含 broker ack 往返）
            io.micrometer.core.instrument.DistributionSummary lagSummary = eventTimeLagSummary;
            if (lagSummary != null && tradeEvent.getEventTime() != null && tradeEvent.getEventTime() > 0) {
                long lagMs = System.currentTimeMillis() - tradeEvent.getEventTime();
                if (lagMs >= 0) {
                    lagSummary.record(lagMs);
                }
            }

            kafkaTemplate.send(mb.build()).whenComplete((result, ex) -> {
                if (ex != null) {
                    handleKafkaSendFailure(symbol, source, json, ex);
                } else {
                    long count = messageCount.incrementAndGet();
                    long now   = System.currentTimeMillis();
                    onMessageSentCallback.accept(count, now);
                }
            });

            if (log.isDebugEnabled()) {
                log.debug("Trade Event: {} - Price: {}, Quantity: {}",
                        tradeEvent.getSymbol(), tradeEvent.getPrice(), tradeEvent.getQuantity());
            }

        } catch (Exception e) {
            // [M-C3] 关键路径异常完整堆栈直接 error，便于线上排障；不再吞到 debug 级
            log.error("Error processing trade event", e);
        }
    }

    /**
     * [H-C2] 处理 Kafka 生产回调失败：累计 metric、限频打印完整堆栈、
     * 尝试投递到 DLQ topic（best-effort，DLQ 也失败则只计数不递归）。
     * 当前未引入持久化 DLQ topic，先做"完整堆栈 + metric"，
     * DLQ topic 由运维侧通过 KAFKA_DLQ_TOPIC 环境变量启用。
     */
    private void handleKafkaSendFailure(String symbol, String source, String payloadJson, Throwable ex) {
        long total = kafkaSendFailureCount.incrementAndGet();
        long nowTs = System.currentTimeMillis();
        long lastLog = lastKafkaFailureLogTs.get();
        boolean shouldLog = nowTs - lastLog >= KAFKA_FAILURE_LOG_INTERVAL_MS
                && lastKafkaFailureLogTs.compareAndSet(lastLog, nowTs);
        if (shouldLog) {
            log.error("Kafka send failure symbol={} source={} totalFailures={} payloadBytes={}",
                    symbol, source, total, payloadJson == null ? 0 : payloadJson.length(), ex);
        }
        String dlqTopic = System.getenv("KAFKA_DLQ_TOPIC");
        if (dlqTopic == null || dlqTopic.isBlank()) {
            return;
        }
        try {
            kafkaTemplate.send(dlqTopic, symbol, payloadJson).whenComplete((r, dlqEx) -> {
                if (dlqEx != null && shouldLog) {
                    log.error("Kafka DLQ send also failed symbol={} dlqTopic={}", symbol, dlqTopic, dlqEx);
                }
            });
        } catch (Exception dlqInvokeErr) {
            if (shouldLog) {
                log.error("Kafka DLQ template invocation failed symbol={}", symbol, dlqInvokeErr);
            }
        }
    }

    public long getKafkaSendFailureCount() {
        return kafkaSendFailureCount.get();
    }

    // ── Internals ─────────────────────────────────────────────────────────────

    private void logIngressDrop(String reason, TradeEvent event) {
        long now = System.currentTimeMillis();
        long last = lastIngressDropLogTs.get();
        long interval = Math.max(1000L, ingressDropLogIntervalMs);
        if ((now - last) >= interval && lastIngressDropLogTs.compareAndSet(last, now)) {
            log.warn("Collector ingress queue overloaded: reason={}, depth={}, capacity={}, droppedTotal={}, symbol={}, source={}",
                    reason,
                    getIngressQueueDepth(),
                    getIngressQueueCapacity(),
                    droppedEventCount.get(),
                    event == null ? "" : event.getSymbol(),
                    event == null ? "" : event.getSourceExchange());
        }
    }

    private void logIngressGuard(String reason, String hotKey, TradeEvent event) {
        long now = System.currentTimeMillis();
        long last = lastIngressGuardLogTs.get();
        long interval = Math.max(1000L, ingressHotKeyLogIntervalMs);
        if ((now - last) >= interval && lastIngressGuardLogTs.compareAndSet(last, now)) {
            log.warn("Collector ingress guard engaged: reason={}, hotKey={}, depth={}, capacity={}, pressureMode={}, throttledTotal={}, coalescedTotal={}, droppedTotal={}, symbol={}, source={}",
                    reason,
                    hotKey,
                    getIngressQueueDepth(),
                    getIngressQueueCapacity(),
                    isIngressPressureMode(),
                    throttledEventCount.get(),
                    coalescedEventCount.get(),
                    droppedEventCount.get(),
                    event == null ? "" : event.getSymbol(),
                    event == null ? "" : event.getSourceExchange());
        }
    }

    private boolean shouldThrottleIngress(String hotKey, boolean pressureMode, long now, TradeEvent tradeEvent) {
        if (hotKey == null) {
            return false;
        }
        IngressHotKeyTracker tracker = ingressHotKeyTrackers.computeIfAbsent(hotKey, ignored -> new IngressHotKeyTracker());
        String reason = tracker.shouldThrottle(
                now,
                pressureMode,
                Math.max(1L, ingressHotKeyWindowMs),
                Math.max(1, ingressHotKeyMaxEventsPerWindow),
                Math.max(0L, ingressHotKeyMinSpacingMsUnderPressure));
        if (reason == null) {
            return false;
        }
        throttledEventCount.incrementAndGet();
        tracker.recordThrottle(now);
        logIngressGuard(reason, hotKey, tradeEvent);
        return true;
    }

    private void markIngressAccepted(String hotKey, long now) {
        if (hotKey == null) {
            return;
        }
        ingressHotKeyTrackers
                .computeIfAbsent(hotKey, ignored -> new IngressHotKeyTracker())
                .recordAccepted(now, Math.max(1L, ingressHotKeyWindowMs));
    }

    private boolean tryCoalesceQueuedEvent(BlockingDeque<TradeEvent> queue, String hotKey, TradeEvent latestEvent, long now) {
        if (queue == null || hotKey == null || queue.isEmpty()) {
            return false;
        }
        TradeEvent matched = null;
        Iterator<TradeEvent> iterator = queue.descendingIterator();
        int scanned = 0;
        while (iterator.hasNext() && scanned < INGRESS_COALESCE_SCAN_LIMIT) {
            TradeEvent queuedEvent = iterator.next();
            scanned++;
            if (hotKey.equals(buildIngressHotKey(queuedEvent))) {
                matched = queuedEvent;
                break;
            }
        }
        if (matched == null || !queue.remove(matched)) {
            return false;
        }
        if (queue.offerLast(latestEvent)) {
            coalescedEventCount.incrementAndGet();
            ingressHotKeyTrackers
                    .computeIfAbsent(hotKey, ignored -> new IngressHotKeyTracker())
                    .recordCoalesced(now);
            logIngressGuard("coalesced_hot_key", hotKey, latestEvent);
            return true;
        }
        if (!queue.offerFirst(matched)) {
            log.warn("Collector ingress queue failed to restore coalesced event: hotKey={}, depth={}, capacity={}",
                    hotKey, getIngressQueueDepth(), getIngressQueueCapacity());
        }
        return false;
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

    private boolean isIngressPressureMode(BlockingDeque<TradeEvent> queue) {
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

    // [H-C4] normalizeSource / computeDqScore 已迁移到 TradeEventEnricher（SSOT）。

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

        // [M-C2] 每个 Redis SET 独立 try-catch，避免首个失败让后续 last_seen 缺失，
        // 触发监控系统误判"数据源静默"。失败的具体 key 写 debug，整体由
        // logRedisOperationFailure 限频汇总。
        setRedisQuiet(RedisKeys.buildMarketSourceStateKey(source, symbol), JsonUtil.toJson(payload),
                2, TimeUnit.MINUTES);
        setRedisQuiet(RedisKeys.buildMarketSourcePriceKey(source, symbol), event.getPrice().toPlainString(),
                2, TimeUnit.MINUTES);
        setRedisQuiet(RedisKeys.buildMarketSourceDqKey(source, symbol), event.getDqScore().toPlainString(),
                2, TimeUnit.MINUTES);
        setRedisQuiet(RedisKeys.buildSourceLastSeenKey(source, symbol), String.valueOf(now),
                5, TimeUnit.MINUTES);
        setRedisQuiet(RedisKeys.buildSourceLastSeenKey(source), String.valueOf(now), 5, TimeUnit.MINUTES);
        if (event.getSourceSymbol() != null && !event.getSourceSymbol().isBlank()) {
            setRedisQuiet(RedisKeys.buildSourceLastSeenKey(source, event.getSourceSymbol().trim()),
                    String.valueOf(now), 5, TimeUnit.MINUTES);
        }
    }

    /**
     * [M-C4] LRU dedup：返回 true 表示已经见过，应该丢弃。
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
            redisUnavailable.set(true);
            redisFailureCounter.incrementAndGet();
        }
    }

    private void logRedisOperationFailure(String stage, String source, String symbol, Exception e) {
        redisUnavailable.set(true);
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
        private long throttled;
        private long coalesced;
        private long lastAcceptedAt;
        private long lastSeenAt;

        synchronized String shouldThrottle(
                long now,
                boolean pressureMode,
                long windowMs,
                int maxEventsPerWindow,
                long minSpacingMsUnderPressure) {
            lastSeenAt = now;
            if (windowStartMs <= 0 || (now - windowStartMs) >= windowMs) {
                windowStartMs = now;
                acceptedInWindow = 0;
            }
            // 正常态下队列仍有处理余量，不能仅因为单 key 交易活跃就丢弃真实成交；
            // 热 key 窗口上限是背压保护，只在 ingress 已进入压力态时生效。
            if (pressureMode && acceptedInWindow >= maxEventsPerWindow) {
                return "hot_key_window_limit";
            }
            if (pressureMode
                    && minSpacingMsUnderPressure > 0
                    && lastAcceptedAt > 0
                    && (now - lastAcceptedAt) < minSpacingMsUnderPressure) {
                return "hot_key_min_spacing_under_pressure";
            }
            return null;
        }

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

        synchronized void recordThrottle(long now) {
            lastSeenAt = now;
            throttled++;
        }

        synchronized void recordCoalesced(long now) {
            lastSeenAt = now;
            coalesced++;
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
                    throttled,
                    coalesced,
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
