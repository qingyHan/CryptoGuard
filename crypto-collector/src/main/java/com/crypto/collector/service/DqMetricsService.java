package com.crypto.collector.service;

import com.crypto.common.constants.RedisKeys;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.monitoring.DqOutlierObservation;
import com.crypto.common.utils.MonitoringUtils;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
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
    private static final DefaultRedisScript<String> RECORD_OUTLIER_OBSERVATION =
            new DefaultRedisScript<>(DqOutlierObservation.UPDATE_SCRIPT, String.class);
    private static final List<String> OUTLIER_OBSERVATION_KEYS = List.of(DqOutlierObservation.KEY);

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
    private volatile double gaugeOutlierRate = Double.NaN;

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
        Gauge.builder("collector.dq.outlier_rate", this, service -> service.gaugeOutlierRate)
                .description("Cumulative price outlier rate for trades with qualified benchmarks (0-1)")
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
     * <p>仅当存在有效融合价格基准时才将事件计入离群检测分母；
     * 无基准事件单独计入 {@code collector.dq.unverifiable}，不稀释已检测离群率。</p>
     */
    public void updateDqMetrics(String symbol, TradeEvent event) {
        tradeEventsCounter.increment();

        try {
            OutlierAssessment assessment = assessOutlier(symbol, event);
            if (assessment == OutlierAssessment.UNVERIFIABLE) {
                unverifiableEventsCounter.increment();
                return;
            }
            boolean outlier = assessment == OutlierAssessment.OUTLIER;
            if (outlier) {
                outlierEventsCounter.increment();
            }
            String reply = redisTemplate.execute(RECORD_OUTLIER_OBSERVATION, OUTLIER_OBSERVATION_KEYS, outlier ? "1" : "0");
            Double rate = MonitoringUtils.toNullableDouble(reply);
            gaugeOutlierRate = rate == null ? Double.NaN : rate;
        } catch (RuntimeException failure) {
            gaugeOutlierRate = Double.NaN;
            // 写入成功后也可能丢失应答。按故障上报，避免重试造成重复计数。
            throw failure;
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

    private enum OutlierAssessment {
        NORMAL,
        OUTLIER,
        UNVERIFIABLE
    }

    private OutlierAssessment assessOutlier(String symbol, TradeEvent event) {
        String fusedObj = redisTemplate.opsForValue().get(RedisKeys.buildMarketFusedPriceKey(symbol));
        try {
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
        } catch (ArithmeticException failure) {
            return OutlierAssessment.UNVERIFIABLE;
        }
    }
}
