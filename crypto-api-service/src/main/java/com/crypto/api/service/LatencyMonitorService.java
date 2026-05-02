package com.crypto.api.service;

import com.crypto.api.repository.StorageStatsRepository;
import com.crypto.common.utils.DateTimeUtil;
import com.fasterxml.jackson.annotation.JsonFormat;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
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
 *   <li><b>pipeline.latency.e2e</b> — ODS 最新数据相对于当前时间的延迟</li>
 *   <li><b>pipeline.latency.dws</b> — DWS 层最新数据延迟</li>
 *   <li><b>pipeline.latency.kline</b> — K线数据最新时间延迟</li>
 *   <li><b>pipeline.freshness.seconds</b> — 各表数据新鲜度（秒）</li>
 * </ul>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LatencyMonitorService {

    private final StorageStatsRepository storageStatsRepository;
    private final MeterRegistry meterRegistry;

    /**
     * Cached latency snapshot for REST API consumption
     */
    private final ConcurrentHashMap<String, LatencySnapshot> latencySnapshots = new ConcurrentHashMap<>();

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
        measureTableFreshness("ads_feature_snapshot_1m", "ts");
        measureTableFreshness("ads_model_signal_active_1m", "ts");
    }

    private void measureTableFreshness(String table, String timeColumn) {
        try {
            LocalDateTime maxTime = storageStatsRepository.queryMaxTime(table, timeColumn);
            if (maxTime == null) {
                log.debug("No data in table {} yet", table);
                return;
            }

            long lagSeconds = Duration.between(maxTime, DateTimeUtil.nowUtc()).getSeconds();
            lagSeconds = Math.max(lagSeconds, 0);

            // Record to Micrometer
            Timer.builder("pipeline.freshness")
                    .tag("table", table)
                    .description("Data freshness lag in seconds")
                    .register(meterRegistry)
                    .record(lagSeconds, TimeUnit.SECONDS);

            // Update snapshot cache
            latencySnapshots.put(table, new LatencySnapshot(
                    table, timeColumn, DateTimeUtil.utcDateTimeToInstant(maxTime), lagSeconds,
                    lagSeconds <= 120 ? "HEALTHY" : lagSeconds <= 300 ? "DEGRADED" : "STALE"
            ));

            if (lagSeconds > 300) {
                log.warn("Pipeline freshness STALE: table={} lag={}s lastData={}", table, lagSeconds, maxTime);
            }
        } catch (Exception e) {
            log.debug("Failed to measure freshness for {}: {}", table, e.getMessage());
        }
    }

    /**
     * 获取所有表的延迟快照，供 REST API 使用
     */
    public Map<String, LatencySnapshot> getLatencySnapshots() {
        return Map.copyOf(latencySnapshots);
    }

    /**
     * Latency snapshot data record
     */
    public record LatencySnapshot(
            String table,
            String timeColumn,
            @JsonFormat(shape = JsonFormat.Shape.STRING)
            Instant lastDataTime,
            long lagSeconds,
            String status
    ) {}
}
