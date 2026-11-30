package com.crypto.collector.service;

import com.crypto.common.constants.RedisKeys;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.MonitoringUtils;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 数据质量（DQ）指标服务
 * <p>
 * 负责维护价格偏差统计、离群点检测，以及 Redis 操作失败的降频报警逻辑。
 * </p>
 *
     * <h3>提取背景</h3>
 * 原散布在 {@code DataCollectorService} 的 DQ/Latency 相关方法按 SRP 提取为独立 Bean。
 *
 */
@Slf4j
@Service
public class DqMetricsService {

    private static final BigDecimal PRICE_DEVIATION_THRESHOLD = new BigDecimal("0.03");

    @Value("${collector.source-health.redis-error-log-interval-ms:30000}")
    private long redisErrorLogIntervalMs;

    private final StringRedisTemplate redisTemplate;
    private final FusionPriceEngine fusionPriceEngine;

    private final AtomicBoolean  redisUnavailable       = new AtomicBoolean(false);
    private final AtomicLong     redisFailureCounter     = new AtomicLong(0);
    private final AtomicLong     lastRedisFailureLogTs   = new AtomicLong(0);

    // ── Micrometer metrics ────────────────────────────────────────────────────
    private final Counter       tradeEventsCounter;
    private final Counter       outlierEventsCounter;
    private final Counter       unverifiableEventsCounter;
    /**
     * Gauge backing values — single-element array used as a stable JDK-only
     * mutable reference; Micrometer holds a reference and reads index 0.
     */
    private final double[] gaugeOutlierRate = {0.0};

    public DqMetricsService(StringRedisTemplate redisTemplate,
                            SourceHealthService sourceHealthService,
                            FusionPriceEngine fusionPriceEngine,
                            MeterRegistry meterRegistry) {
        this.redisTemplate       = redisTemplate;
        this.fusionPriceEngine   = fusionPriceEngine;

        this.tradeEventsCounter  = Counter.builder("collector.dq.events")
                .description("Total trade events processed for DQ checks")
                .register(meterRegistry);
        this.outlierEventsCounter = Counter.builder("collector.dq.outliers")
                .description("Trade events flagged as price outliers")
                .register(meterRegistry);
        this.unverifiableEventsCounter = Counter.builder("collector.dq.unverifiable")
                .description("Trade events without a qualified fused price benchmark for outlier evaluation")
                .register(meterRegistry);
        Gauge.builder("collector.dq.outlier_rate", gaugeOutlierRate, g -> g[0])
                .description("Rolling price outlier rate (0-1)")
                .register(meterRegistry);
        Gauge.builder("collector.dq.missing_rate", sourceHealthService, source -> {
                    Double rate = source.currentMissingRate();
                    return rate == null ? Double.NaN : rate;
                })
                .description("Mean missing-source rate across current subscription-plan coverage observations (0-1)")
                .register(meterRegistry);
        Gauge.builder("collector.dq.coverage.available", sourceHealthService,
                        source -> source.currentMissingRate() == null ? 0.0d : 1.0d)
                .description("Whether current subscription-plan coverage has qualified observations")
                .register(meterRegistry);
    }

    // ── Public API ────────────────────────────────────────────────────────────

    /**
     * 更新交易事件的离群统计；来源缺失率独立读取合格的全局覆盖观测。
     * <p>仅当存在有效融合价格基准时才将事件计入离群检测分母（{@code monitor:dq:total}）；
     * 无基准事件单独计入 {@code collector.dq.unverifiable}，不稀释已检测离群率。</p>
     */
    public void updateDqMetrics(String symbol, TradeEvent event) {
        try {
            tradeEventsCounter.increment();

            OutlierAssessment assessment = assessOutlier(symbol, event);
            if (assessment == OutlierAssessment.UNVERIFIABLE) {
                unverifiableEventsCounter.increment();
            } else {
                Long totalValue = redisTemplate.opsForValue().increment(RedisKeys.DQ_TOTAL, 1L);
                if (totalValue == null) {
                    log.debug("Redis returned no value for DQ total increment; skip derived rates");
                    return;
                }
                long total = totalValue;
                boolean outlier = assessment == OutlierAssessment.OUTLIER;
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
            }

        } catch (Exception e) {
            log.debug("Failed to update DQ metrics: {}", e.getMessage());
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

    enum OutlierAssessment {
        NORMAL,
        OUTLIER,
        UNVERIFIABLE
    }

    OutlierAssessment assessOutlier(String symbol, TradeEvent event) {
        try {
            String fusedObj = redisTemplate.opsForValue().get(RedisKeys.buildMarketFusedPriceKey(symbol));
            BigDecimal fused = fusionPriceEngine.toBigDecimal(fusedObj);
            if (fused == null || fused.compareTo(BigDecimal.ZERO) <= 0) {
                return OutlierAssessment.UNVERIFIABLE;
            }
            BigDecimal price = event == null ? null : event.getPrice();
            if (price == null || price.compareTo(BigDecimal.ZERO) <= 0) {
                return OutlierAssessment.OUTLIER;
            }
            BigDecimal deviation = price.subtract(fused).abs()
                    .divide(fused, 8, RoundingMode.HALF_UP);
            return deviation.compareTo(PRICE_DEVIATION_THRESHOLD) > 0
                    ? OutlierAssessment.OUTLIER
                    : OutlierAssessment.NORMAL;
        } catch (Exception e) {
            return OutlierAssessment.UNVERIFIABLE;
        }
    }

    boolean isOutlier(String symbol, TradeEvent event) {
        return assessOutlier(symbol, event) == OutlierAssessment.OUTLIER;
    }

}
