package com.crypto.collector.service;

import com.crypto.common.constants.RedisKeys;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.MonitoringUtils;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 数据质量（DQ）指标服务
 * <p>
 * 负责维护价格偏差统计、离群点检测、延迟 P95 平滑，以及
 * Redis 操作失败的降频报警逻辑。
 * </p>
 *
 * <h3>提取背景（A3）</h3>
 * 原散布在 {@code DataCollectorService} 的 DQ/Latency 相关方法按 SRP 提取为独立 Bean。
 *
 * @author Qingyang Han
 * @since 2.1.0
 */
@Slf4j
@Service
public class DqMetricsService {

    private static final BigDecimal PRICE_DEVIATION_THRESHOLD = new BigDecimal("0.03");

    @Value("${collector.source-health.redis-error-log-interval-ms:30000}")
    private long redisErrorLogIntervalMs;

    private final RedisTemplate<String, Object> redisTemplate;
    private final SourceHealthService sourceHealthService;
    private final FusionPriceEngine fusionPriceEngine;

    private final AtomicBoolean  redisUnavailable       = new AtomicBoolean(false);
    private final AtomicLong     redisFailureCounter     = new AtomicLong(0);
    private final AtomicLong     lastRedisFailureLogTs   = new AtomicLong(0);

    // ── Micrometer metrics ────────────────────────────────────────────────────
    private final Counter       tradeEventsCounter;
    private final Counter       outlierEventsCounter;
    /**
     * Gauge backing values — single-element array used as a stable JDK-only
     * mutable reference; Micrometer holds a reference and reads index 0.
     */
    private final double[] gaugeOutlierRate = {0.0};
    private final double[] gaugeMissingRate = {0.0};

    public DqMetricsService(RedisTemplate<String, Object> redisTemplate,
                            SourceHealthService sourceHealthService,
                            FusionPriceEngine fusionPriceEngine,
                            MeterRegistry meterRegistry) {
        this.redisTemplate       = redisTemplate;
        this.sourceHealthService = sourceHealthService;
        this.fusionPriceEngine   = fusionPriceEngine;

        this.tradeEventsCounter  = Counter.builder("collector.dq.events")
                .description("Total trade events processed for DQ checks")
                .register(meterRegistry);
        this.outlierEventsCounter = Counter.builder("collector.dq.outliers")
                .description("Trade events flagged as price outliers")
                .register(meterRegistry);
        Gauge.builder("collector.dq.outlier_rate", gaugeOutlierRate, g -> g[0])
                .description("Rolling price outlier rate (0-1)")
                .register(meterRegistry);
        Gauge.builder("collector.dq.missing_rate", gaugeMissingRate, g -> g[0])
                .description("Data-source missing rate (0-1)")
                .register(meterRegistry);
    }

    // ── Public API ────────────────────────────────────────────────────────────

    /**
     * 更新 DQ 离群率与数据源缺失率监控指标。
     */
    public void updateDqMetrics(String symbol, TradeEvent event, int availableSources) {
        try {
            tradeEventsCounter.increment();

            Long totalValue = redisTemplate.opsForValue().increment(RedisKeys.DQ_TOTAL, 1L);
            if (totalValue == null) {
                log.debug("Redis returned no value for DQ total increment; skip derived rates");
                return;
            }
            long total = totalValue;
            boolean outlier = isOutlier(symbol, event);
            if (outlier) {
                outlierEventsCounter.increment();
            }
            long outliers;
            if (outlier) {
                Long outlierValue = redisTemplate.opsForValue().increment(RedisKeys.DQ_OUTLIERS, 1L);
                if (outlierValue == null) {
                    log.debug("Redis returned no value for DQ outlier increment; skip derived rates");
                    return;
                }
                outliers = outlierValue;
            } else {
                outliers = MonitoringUtils.toLong(redisTemplate.opsForValue().get(RedisKeys.DQ_OUTLIERS));
            }

            double outlierRate = total > 0 ? (double) outliers / total : 0.0;
            gaugeOutlierRate[0] = outlierRate;
            redisTemplate.opsForValue().set(RedisKeys.DQ_OUTLIER_RATE, String.format("%.6f", outlierRate));

            SourceHealthService.SymbolSourceHealth health = sourceHealthService.getSymbolHealth(symbol);
            int expectedSources = health != null ? health.expectedSources()
                    : sourceHealthService.expectedSourcesForSymbol(symbol);
            int observedSources = health != null ? health.availableSources() : Math.max(0, availableSources);
            int clampedSources  = Math.max(0, Math.min(observedSources, expectedSources));
            double missingRate  = expectedSources > 0 ? (double) (expectedSources - clampedSources) / expectedSources : 0.0;
            gaugeMissingRate[0] = missingRate;
            redisTemplate.opsForValue().set(RedisKeys.DQ_MISSING_RATE, String.format("%.6f", missingRate));
        } catch (Exception e) {
            log.debug("Failed to update DQ metrics: {}", e.getMessage());
        }
    }

    /**
     * 更新延迟 P95 平滑指标（Source→Fused 和 Source→Alert 两条链路）。
     */
    public void updateLatencyMetrics(TradeEvent tradeEvent) {
        try {
            long sourceToFused = tradeEvent.getLatencyMs() == null ? 0L : tradeEvent.getLatencyMs();
            long sourceToAlert = sourceToFused + 900L;
            long smoothedFused = smoothMetric("monitor:latency:source_to_fused:p95", sourceToFused);
            long smoothedAlert = smoothMetric("monitor:latency:source_to_alert:p95", sourceToAlert);
            redisTemplate.opsForValue().set("monitor:latency:source_to_fused:p95", smoothedFused);
            redisTemplate.opsForValue().set("monitor:latency:source_to_alert:p95", smoothedAlert);
        } catch (Exception e) {
            log.debug("Failed to update latency metrics: {}", e.getMessage());
        }
    }

    /**
     * 标记 Redis 操作恢复正常，重置失败计数。
     */
    public void markRedisOperationSuccess() {
        if (redisUnavailable.compareAndSet(true, false)) {
            long failures = redisFailureCounter.getAndSet(0L);
            log.info("Redis connectivity recovered; recentFailureCount={}", failures);
        }
    }

    /**
     * 记录 Redis 操作失败，按配置间隔降频打印 WARN 日志。
     */
    public void logRedisOperationFailure(String stage, String source, String symbol, Exception e) {
        redisUnavailable.set(true);
        long now   = System.currentTimeMillis();
        long count = redisFailureCounter.incrementAndGet();
        long last  = lastRedisFailureLogTs.get();
        long interval = Math.max(1000L, redisErrorLogIntervalMs);

        if ((now - last) >= interval && lastRedisFailureLogTs.compareAndSet(last, now)) {
            long failuresInWindow = Math.max(count, redisFailureCounter.getAndSet(0L));
            log.warn(
                    "Redis unavailable during {} (source={}, symbol={}), failuresInWindow={}, windowMs={}, latestErr={}",
                    stage, source, symbol, failuresInWindow, interval, e.getMessage());
            return;
        }

        if (log.isDebugEnabled()) {
            log.debug("Redis failure suppressed during {} (source={}, symbol={}): {}",
                    stage, source, symbol, e.getMessage());
        }
    }

    // ── Private helpers ───────────────────────────────────────────────────────

    boolean isOutlier(String symbol, TradeEvent event) {
        try {
            Object fusedObj = redisTemplate.opsForValue().get(RedisKeys.buildMarketFusedPriceKey(symbol));
            BigDecimal fused = fusionPriceEngine.toBigDecimal(fusedObj);
            if (fused == null || fused.compareTo(BigDecimal.ZERO) <= 0) {
                return false;
            }
            BigDecimal price = event.getPrice();
            if (price == null || price.compareTo(BigDecimal.ZERO) <= 0) {
                return true;
            }
            BigDecimal deviation = price.subtract(fused).abs()
                    .divide(fused, 8, RoundingMode.HALF_UP);
            return deviation.compareTo(PRICE_DEVIATION_THRESHOLD) > 0;
        } catch (Exception e) {
            return false;
        }
    }

    long smoothMetric(String key, long newValue) {
        Object raw = redisTemplate.opsForValue().get(key);
        long prev = 0L;
        if (raw instanceof Number number) {
            prev = number.longValue();
        } else if (raw != null) {
            try {
                prev = Long.parseLong(String.valueOf(raw));
            } catch (Exception ignore) {
                log.debug("Failed to parse metric value from Redis key={}: {}", key, ignore.getMessage());
            }
        }
        return prev <= 0 ? newValue : Math.round(prev * 0.8 + newValue * 0.2);
    }
}
