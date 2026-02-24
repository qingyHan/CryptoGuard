package com.crypto.api.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 定时落库DQ指标（ClickHouse）
 */
@Slf4j
@Service
public class DqMetricsScheduler {

    private final RedisTemplate<String, Object> redisTemplate;
    private final JdbcTemplate clickHouseJdbcTemplate;

    public DqMetricsScheduler(RedisTemplate<String, Object> redisTemplate,
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.redisTemplate = redisTemplate;
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    @Scheduled(fixedRateString = "${crypto.monitor.dqPersistIntervalMs:60000}")
    public void persistSnapshot() {
        try {
            double avgScore = toDouble(redisTemplate.opsForValue().get("monitor:dq:avg_score"));
            double missingRate = toDouble(redisTemplate.opsForValue().get("monitor:dq:missing_rate"));
            double outlierRate = toDouble(redisTemplate.opsForValue().get("monitor:dq:outlier_rate"));
            long totalEvents = toLong(redisTemplate.opsForValue().get("monitor:dq:total"));
            long outliers = toLong(redisTemplate.opsForValue().get("monitor:dq:outliers"));

            double coverage = 1.0 - missingRate;
            if (coverage < 0) {
                coverage = 0.0;
            } else if (coverage > 1.0) {
                coverage = 1.0;
            }

            String sql = "INSERT INTO ads_dq_metrics_1m " +
                    "(ts, avg_score, missing_rate, outlier_rate, coverage, total_events, outliers) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?)";
            clickHouseJdbcTemplate.update(sql,
                    LocalDateTime.now(),
                    avgScore,
                    missingRate,
                    outlierRate,
                    coverage,
                    totalEvents,
                    outliers);
        } catch (Exception ex) {
            log.warn("Persist DQ metrics failed: {}", ex.getMessage());
        }
    }

    private double toDouble(Object value) {
        if (value == null) {
            return 0.0;
        }
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        try {
            return Double.parseDouble(value.toString());
        } catch (Exception e) {
            return 0.0;
        }
    }

    private long toLong(Object value) {
        if (value == null) {
            return 0L;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(value.toString());
        } catch (Exception e) {
            return 0L;
        }
    }
}
