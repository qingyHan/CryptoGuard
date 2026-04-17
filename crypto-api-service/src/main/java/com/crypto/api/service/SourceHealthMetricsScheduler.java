package com.crypto.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.crypto.common.utils.MonitoringUtils;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * 定时落库源级健康指标（ClickHouse）
 */
@Slf4j
@Service
public class SourceHealthMetricsScheduler {

    private static final String JOB_NAME = "source-health-metrics-persist";

    private final RedisTemplate<String, Object> redisTemplate;
    private final JdbcTemplate clickHouseJdbcTemplate;
    private final ScheduledJobCoordinator scheduledJobCoordinator;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public SourceHealthMetricsScheduler(RedisTemplate<String, Object> redisTemplate,
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            ScheduledJobCoordinator scheduledJobCoordinator) {
        this.redisTemplate = redisTemplate;
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.scheduledJobCoordinator = scheduledJobCoordinator;
    }

    @Scheduled(fixedRateString = "${crypto.monitor.sourcePersistIntervalMs:60000}")
    public void persistSnapshot() {
        scheduledJobCoordinator.run(JOB_NAME, this::persistSnapshotInternal);
    }

    private void persistSnapshotInternal() {
        try {
            Map<String, Object> payload = toMap(redisTemplate.opsForValue().get("monitor:source:health:global"));
            if (payload.isEmpty()) {
                return;
            }

            Map<String, Object> sourceActive = toMap(payload.get("sourceActiveSymbols"));
            double globalCoverage = MonitoringUtils.toDouble(payload.get("globalCoverage"));
            int healthySymbols = toInt(payload.get("healthySymbols"));
            int degradedSymbols = toInt(payload.get("degradedSymbols"));
            int activeSymbols = toInt(payload.get("activeSymbols"));
            int trackedSymbols = toInt(payload.get("trackedSymbols"));
            int okxActive = toInt(sourceActive.get("okx"));
            int binanceActive = toInt(sourceActive.get("binance"));
            int bybitActive = toInt(sourceActive.get("bybit"));
            String status = degradedSymbols > 0 ? "DEGRADED" : "HEALTHY";

            String sql = "INSERT INTO ads_source_health_1m " +
                    "(ts, global_coverage, healthy_symbols, degraded_symbols, active_symbols, tracked_symbols, " +
                    "source_okx_active, source_binance_active, source_bybit_active, status) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
            clickHouseJdbcTemplate.update(sql,
                    LocalDateTime.now(),
                    globalCoverage,
                    healthySymbols,
                    degradedSymbols,
                    activeSymbols,
                    trackedSymbols,
                    okxActive,
                    binanceActive,
                    bybitActive,
                    status);
        } catch (Exception ex) {
            log.warn("Persist source health metrics failed: {}", ex.getMessage());
        }
    }

    private int toInt(Object value) {
        if (value == null) {
            return 0;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(value.toString());
        } catch (Exception e) {
            return 0;
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> toMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        if (value instanceof String str && !str.isBlank()) {
            try {
                Map<String, Object> parsed = MAPPER.readValue(str,
                        new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {});
                return parsed == null ? Map.of() : parsed;
            } catch (Exception e) {
                return Map.of();
            }
        }
        return Map.of();
    }
}
