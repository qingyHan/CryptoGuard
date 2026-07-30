package com.crypto.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.crypto.api.repository.StorageStatsRepository;
import com.crypto.common.utils.MonitoringUtils;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.constants.RedisKeys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * 定时落库源级健康指标（ClickHouse）
 */
@Slf4j
@Service
public class SourceHealthMetricsScheduler {

    private static final String JOB_NAME = "source-health-metrics-persist";

    private final StringRedisTemplate redisTemplate;
    private final JdbcTemplate clickHouseJdbcTemplate;
    private final StorageStatsRepository storageStatsRepository;
    private final ScheduledJobCoordinator scheduledJobCoordinator;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Value("${crypto.monitor.sourcePersistIntervalMs:60000}")
    private long sourcePersistIntervalMs = 60_000L;

    public SourceHealthMetricsScheduler(StringRedisTemplate redisTemplate,
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            StorageStatsRepository storageStatsRepository,
            ScheduledJobCoordinator scheduledJobCoordinator) {
        this.redisTemplate = redisTemplate;
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.storageStatsRepository = storageStatsRepository;
        this.scheduledJobCoordinator = scheduledJobCoordinator;
    }

    @Scheduled(fixedRateString = "${crypto.monitor.sourcePersistIntervalMs:60000}")
    public void persistSnapshot() {
        scheduledJobCoordinator.run(JOB_NAME, this::persistSnapshotInternal);
    }

    private void persistSnapshotInternal() {
        try {
            LocalDateTime bucketTs = floorToInterval(DateTimeUtil.nowUtc(), sourcePersistIntervalMs);
            if (storageStatsRepository.existsRowAtTimestamp("ads_source_health_1m", "ts", bucketTs)) {
                log.debug("Skip source health metrics persistence because current bucket already exists: {}", bucketTs);
                return;
            }
            Map<String, Object> payload = toMap(redisTemplate.opsForValue().get(RedisKeys.SOURCE_HEALTH_GLOBAL));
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
                    bucketTs,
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

    private Map<String, Object> toMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new java.util.LinkedHashMap<>();
            map.forEach((key, item) -> {
                if (key != null) {
                    result.put(String.valueOf(key), item);
                }
            });
            return result;
        }
        if (value instanceof String str && !str.isBlank()) {
            try {
                Map<String, Object> parsed = MAPPER.readValue(str,
                        new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {});
                return parsed == null ? Map.of() : parsed;
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                return Map.of();
            }
        }
        return Map.of();
    }

    private LocalDateTime floorToInterval(LocalDateTime time, long intervalMs) {
        long safeIntervalMs = Math.max(1_000L, intervalMs);
        long epochMillis = time.atZone(DateTimeUtil.UTC_ZONE).toInstant().toEpochMilli();
        long bucketMillis = (epochMillis / safeIntervalMs) * safeIntervalMs;
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(bucketMillis), DateTimeUtil.UTC_ZONE)
                .withNano(0);
    }
}
