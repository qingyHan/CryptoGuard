package com.crypto.collector.service;

import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.JsonUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import com.crypto.common.constants.KafkaTopics;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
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

    private final KafkaTemplate<String, String>     kafkaTemplate;
    private final RedisTemplate<String, Object>     redisTemplate;
    private final SymbolMappingClient               symbolMappingClient;
    private final LakehouseArchiveService           lakehouseArchiveService;
    private final LakehouseParquetArchiveService    lakehouseParquetArchiveService;

    /** 全局消息计数（也由 CollectorMonitorDaemon 读取）。*/
    private final AtomicLong messageCount            = new AtomicLong(0);
    private final AtomicLong redisFailureCounter     = new AtomicLong(0);
    private final AtomicLong lastRedisFailureLogTs   = new AtomicLong(0);
    private final AtomicBoolean redisUnavailable     = new AtomicBoolean(false);

    @Value("${collector.source-health.redis-error-log-interval-ms:30000}")
    private long redisErrorLogIntervalMs;

    /**
     * Kafka 消息发送回调（count, nowMs）——由 DataCollectorService 在构造 CollectorMonitorDaemon 后注入。
     * 防止对 CollectorMonitorDaemon（POJO）的直接引用导致循环依赖。
     */
    private ObjLongConsumer<Long> onMessageSentCallback = (count, now) -> {};

    /** Binance 来源符号新鲜度回调（回指 BinanceEndpointManager）。*/
    private BiConsumer<String, String> onBinanceFresh = (src, std) -> {};

    public TradeEventProcessor(
            KafkaTemplate<String, String> kafkaTemplate,
            RedisTemplate<String, Object> redisTemplate,
            SymbolMappingClient symbolMappingClient,
            LakehouseArchiveService lakehouseArchiveService,
            LakehouseParquetArchiveService lakehouseParquetArchiveService) {
        this.kafkaTemplate               = kafkaTemplate;
        this.redisTemplate               = redisTemplate;
        this.symbolMappingClient         = symbolMappingClient;
        this.lakehouseArchiveService     = lakehouseArchiveService;
        this.lakehouseParquetArchiveService = lakehouseParquetArchiveService;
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
        try {
            if (tradeEvent == null) {
                return;
            }
            if (tradeEvent.getEventType() == null || tradeEvent.getEventType().isBlank()) {
                tradeEvent.setEventType("trade");
            }

            String json = JsonUtil.toJson(tradeEvent);
            if (json == null || json.isEmpty()) {
                log.warn("Failed to serialize trade event: {}", tradeEvent);
                return;
            }

            String source       = normalizeSource(tradeEvent.getSourceExchange());
            tradeEvent.setSourceExchange(source);
            String sourceSymbol = tradeEvent.getSourceSymbol();
            String stdSymbol    = symbolMappingClient.mapStdSymbol(source, sourceSymbol);
            if (stdSymbol == null || stdSymbol.isBlank()) {
                stdSymbol = symbolMappingClient.mapStdSymbol(source, tradeEvent.getSymbol());
            }
            if (stdSymbol != null && !stdSymbol.isBlank()) {
                tradeEvent.setSymbol(stdSymbol);
            }
            if ("binance".equals(source)) {
                onBinanceFresh.accept(sourceSymbol, tradeEvent.getSymbol());
            }

            String symbol = tradeEvent.getSymbol();
            if (symbol == null || symbol.isEmpty()) {
                log.warn("Trade event has null symbol: {}", tradeEvent);
                return;
            }
            if (tradeEvent.getDqScore() == null) {
                tradeEvent.setDqScore(computeDqScore(tradeEvent));
            }

            try {
                updateSourceMarketState(symbol, source, tradeEvent);
            } catch (Exception e) {
                logRedisOperationFailure("realtime-state-update", source, symbol, e);
            }

            lakehouseArchiveService.append(tradeEvent, json);
            lakehouseParquetArchiveService.append(tradeEvent);

            kafkaTemplate.send(KafkaTopics.CRYPTO_TRADES, symbol, json).whenComplete((result, ex) -> {
                if (ex != null) {
                    log.error("Failed to send message to Kafka: {}", ex.getMessage());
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
            log.error("Error processing trade event: {}", e.getMessage());
            if (log.isDebugEnabled()) {
                log.debug("Trade event exception details", e);
            }
        }
    }

    // ── Internals ─────────────────────────────────────────────────────────────

    private String normalizeSource(String source) {
        if (source == null || source.isBlank()) {
            return "okx";
        }
        String normalized = source.trim().toLowerCase();
        return switch (normalized) {
            case "okx", "binance", "bybit" -> normalized;
            default -> "okx";
        };
    }

    /**
     * 根据事件延迟计算数据质量分数（0~1）。
     * 延迟 >2000ms: -0.30，>1000ms: -0.20，>500ms: -0.10。
     */
    private BigDecimal computeDqScore(TradeEvent event) {
        BigDecimal score = BigDecimal.ONE;
        if (event.getPrice() == null    || event.getPrice().compareTo(BigDecimal.ZERO) <= 0
                || event.getQuantity() == null || event.getQuantity().compareTo(BigDecimal.ZERO) <= 0) {
            return BigDecimal.ZERO;
        }
        long latency = event.getLatencyMs() == null ? 0L : event.getLatencyMs();
        if (latency > 2000) {
            score = score.subtract(new BigDecimal("0.30"));
        } else if (latency > 1000) {
            score = score.subtract(new BigDecimal("0.20"));
        } else if (latency > 500) {
            score = score.subtract(new BigDecimal("0.10"));
        }
        return score.max(BigDecimal.ZERO).setScale(4, RoundingMode.HALF_UP);
    }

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

        redisTemplate.opsForValue().set(
                String.format("market:source:%s:%s",  source, symbol), payload, 2, TimeUnit.MINUTES);
        redisTemplate.opsForValue().set(
                String.format("market:price:%s:%s",   source, symbol), event.getPrice(), 2, TimeUnit.MINUTES);
        redisTemplate.opsForValue().set(
                String.format("market:dq:%s:%s",      source, symbol), event.getDqScore(), 2, TimeUnit.MINUTES);
        redisTemplate.opsForValue().set(
                String.format("monitor:source:last_seen:%s:%s", source, symbol), now, 5, TimeUnit.MINUTES);
        redisTemplate.opsForValue().set(
                String.format("monitor:source:last_seen:%s",    source),           now, 5, TimeUnit.MINUTES);
        if (event.getSourceSymbol() != null && !event.getSourceSymbol().isBlank()) {
            redisTemplate.opsForValue().set(
                    String.format("monitor:source:last_seen:%s:%s", source, event.getSourceSymbol().trim()),
                    now, 5, TimeUnit.MINUTES);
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
}
