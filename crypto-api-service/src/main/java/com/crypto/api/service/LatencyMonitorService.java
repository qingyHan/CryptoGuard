package com.crypto.api.service;

import com.crypto.api.repository.StorageStatsRepository;
import com.crypto.common.utils.DateTimeUtil;
import com.fasterxml.jackson.annotation.JsonFormat;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 端到端延迟监控服务
 *
 * <p>
 * 定期测量数据管道各阶段的延迟，从数据采集到 ClickHouse 落盘的全链路延迟，
 * 并通过 Micrometer 指标暴露给 Prometheus/Grafana。
 * </p>
 *
 * <h3>监控指标：</h3>
 * <ul>
 * <li><b>pipeline.latency.e2e</b> — ODS 最新数据相对于当前时间的延迟</li>
 * <li><b>pipeline.latency.dws</b> — DWS 层最新数据延迟</li>
 * <li><b>pipeline.latency.kline</b> — K线数据最新时间延迟</li>
 * <li><b>pipeline.freshness.seconds</b> — 各表数据新鲜度（秒）</li>
 * </ul>
 */
@Slf4j
@Service
public class LatencyMonitorService {

    private static final long DEFAULT_HEALTHY_LAG_SECONDS = 120L;
    private static final long DEFAULT_STALE_LAG_SECONDS = 300L;
    private static final long FEATURE_SNAPSHOT_HEALTHY_LAG_SECONDS = 180L;
    private static final long FEATURE_SNAPSHOT_STALE_LAG_SECONDS = 360L;
    private static final long FUNDING_HISTORY_HEALTHY_LAG_SECONDS = 5_400L;
    private static final long FUNDING_HISTORY_STALE_LAG_SECONDS = 9_000L;

    private final StorageStatsRepository storageStatsRepository;
    private final MeterRegistry meterRegistry;
    private final Clock clock;

    @Autowired
    public LatencyMonitorService(StorageStatsRepository storageStatsRepository, MeterRegistry meterRegistry) {
        this(storageStatsRepository, meterRegistry, Clock.systemUTC());
    }

    LatencyMonitorService(StorageStatsRepository storageStatsRepository, MeterRegistry meterRegistry, Clock clock) {
        this.storageStatsRepository = java.util.Objects.requireNonNull(storageStatsRepository);
        this.meterRegistry = java.util.Objects.requireNonNull(meterRegistry);
        this.clock = java.util.Objects.requireNonNull(clock);
    }

    /**
     * Cached latency snapshot for REST API consumption
     */
    private final ConcurrentHashMap<String, LatencySnapshot> latencySnapshots = new ConcurrentHashMap<>();

    /**
     * 各表上一次的新鲜度状态，用于「状态翻转才告警」的日志抑制。
     * 持续 STALE 不再每 30s 刷 WARN（否则 7 表 × 120 次/小时 = 洪流），
     * 仅在 进入 STALE / 从 STALE 恢复 时各打一条，稳定态降 DEBUG。
     */
    private final ConcurrentHashMap<String, String> lastFreshnessStatus = new ConcurrentHashMap<>();

    /**
     * 每 30 秒测量管道延迟
     */
    @Scheduled(fixedRate = 30_000, initialDelay = 10_000)
    public void measurePipelineLatency() {
        measureTableFreshness("trade_details", "event_time");
        measureTableFreshness("ods_trade_raw", "event_time");
        measureTableFreshness("dwd_trade_norm", "event_time");
        measureTableFreshness("kline_data", "close_time");
        measureTableFreshness("dws_kline_1m", "close_time");
        measureTableFreshness("dws_fused_ticker_1s", "ts");
        measureTableFreshness("dws_depth_liquidity_1m", "window_end");
        measureTableFreshness("dws_funding_rate_1h", "bucket_time");
        measureTableFreshness("ads_feature_snapshot_1m", "ts");
        measureTableFreshness("ads_model_active_decision", "decided_at");
    }

    private void measureTableFreshness(String table, String timeColumn) {
        try {
            LocalDateTime maxTime = storageStatsRepository.queryMaxTime(table, timeColumn);
            if (maxTime == null) {
                latencySnapshots.put(table, new LatencySnapshot(table, timeColumn, null, null, "UNOBSERVED"));
                lastFreshnessStatus.put(table, "UNOBSERVED");
                log.debug("No data in table {} yet", table);
                return;
            }

            long lagSeconds = Duration.between(DateTimeUtil.utcDateTimeToInstant(maxTime), clock.instant()).getSeconds();
            lagSeconds = Math.max(lagSeconds, 0);

            // Record to Micrometer
            Timer.builder("pipeline.freshness")
                    .tag("table", table)
                    .description("Data freshness lag in seconds")
                    .register(meterRegistry)
                    .record(lagSeconds, TimeUnit.SECONDS);

            String status = freshnessStatus(table, lagSeconds);

            // Update snapshot cache
            latencySnapshots.put(table, new LatencySnapshot(
                    table, timeColumn, DateTimeUtil.utcDateTimeToInstant(maxTime), lagSeconds, status));

            // 日志抑制：仅状态翻转打日志，稳定态降级，杜绝 WARN 洪流
            String prev = lastFreshnessStatus.put(table, status);
            boolean transitioned = !status.equals(prev);
            if ("STALE".equals(status)) {
                if (transitioned) {
                    // 首次进入 STALE 才告警一次
                    log.warn("Pipeline freshness STALE: table={} lag={}s lastData={}", table, lagSeconds, maxTime);
                } else {
                    // 持续 STALE（如 dev 环境无实时数据）降为 DEBUG，不刷屏
                    log.debug("Pipeline still STALE: table={} lag={}s", table, lagSeconds);
                }
            } else if (transitioned && "STALE".equals(prev)) {
                // 从 STALE 恢复，打一条 INFO 便于追溯
                log.info("Pipeline freshness recovered: table={} now={} lag={}s", table, status, lagSeconds);
            }
        } catch (Exception e) {
            latencySnapshots.put(table, new LatencySnapshot(table, timeColumn, null, null, "UNKNOWN"));
            lastFreshnessStatus.put(table, "UNKNOWN");
            meterRegistry.counter("pipeline.freshness.read.failures", "table", table).increment();
            log.warn("Failed to measure freshness: table={} type={}", table, e.getClass().getSimpleName());
        } finally {
            Gauge.builder("pipeline.freshness.available", latencySnapshots, snapshots -> {
                LatencySnapshot snapshot = snapshots.get(table);
                return snapshot != null && snapshot.lastDataTime() != null ? 1.0d : 0.0d;
            }).tag("table", table).description("Whether the latest table freshness read has a data timestamp")
                    .register(meterRegistry);
        }
    }

    static String freshnessStatus(String table, long lagSeconds) {
        if ("dws_funding_rate_1h".equals(table)) {
            return lagSeconds <= FUNDING_HISTORY_HEALTHY_LAG_SECONDS
                    ? "HEALTHY"
                    : lagSeconds <= FUNDING_HISTORY_STALE_LAG_SECONDS ? "DEGRADED" : "STALE";
        }
        boolean minuteDerivedTable = "ads_feature_snapshot_1m".equals(table)
                || "dws_depth_liquidity_1m".equals(table);
        long healthyLag = minuteDerivedTable
                ? FEATURE_SNAPSHOT_HEALTHY_LAG_SECONDS
                : DEFAULT_HEALTHY_LAG_SECONDS;
        long staleLag = minuteDerivedTable
                ? FEATURE_SNAPSHOT_STALE_LAG_SECONDS
                : DEFAULT_STALE_LAG_SECONDS;
        return lagSeconds <= healthyLag ? "HEALTHY" : lagSeconds <= staleLag ? "DEGRADED" : "STALE";
    }

    /**
     * 获取所有表的延迟快照，供 REST API 使用
     */
    public Map<String, LatencySnapshot> getLatencySnapshots() {
        Instant now = clock.instant();
        Map<String, LatencySnapshot> current = new java.util.LinkedHashMap<>();
        latencySnapshots.forEach((table, snapshot) -> {
            if (snapshot.lastDataTime() == null) {
                current.put(table, snapshot);
            } else {
                // 读取时重新计算年龄，调度停止后不能永久展示上一次的健康状态。
                long lagSeconds = Math.max(0L, Duration.between(snapshot.lastDataTime(), now).getSeconds());
                current.put(table, new LatencySnapshot(table, snapshot.timeColumn(), snapshot.lastDataTime(),
                        lagSeconds, freshnessStatus(table, lagSeconds)));
            }
        });
        return Map.copyOf(current);
    }

    /**
     * Latency snapshot data record
     */
    public record LatencySnapshot(
            String table,
            String timeColumn,
            @JsonFormat(shape = JsonFormat.Shape.STRING)
            Instant lastDataTime,
            Long lagSeconds,
            String status
    ) {}
}
