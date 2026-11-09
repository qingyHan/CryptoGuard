package com.crypto.api.service;

import com.crypto.common.utils.MonitoringUtils;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.api.repository.StorageStatsRepository;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.constants.RedisKeys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * 定时落库DQ指标（ClickHouse）
 */
@Slf4j
@Service
public class DqMetricsScheduler {

    private static final String JOB_NAME = "dq-metrics-persist";

    private final StringRedisTemplate redisTemplate;
    private final JdbcTemplate clickHouseJdbcTemplate;
    private final StorageStatsRepository storageStatsRepository;
    private final ScheduledJobCoordinator scheduledJobCoordinator;

    @Value("${crypto.monitor.dqPersistIntervalMs:60000}")
    private long dqPersistIntervalMs = 60_000L;

    public DqMetricsScheduler(StringRedisTemplate redisTemplate,
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            StorageStatsRepository storageStatsRepository,
            ScheduledJobCoordinator scheduledJobCoordinator) {
        this.redisTemplate = redisTemplate;
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.storageStatsRepository = storageStatsRepository;
        this.scheduledJobCoordinator = scheduledJobCoordinator;
    }

    @Scheduled(fixedRateString = "${crypto.monitor.dqPersistIntervalMs:60000}")
    public void persistSnapshot() {
        scheduledJobCoordinator.run(JOB_NAME, this::persistSnapshotInternal);
    }

    private void persistSnapshotInternal() {
        try {
            LocalDateTime bucketTs = floorToInterval(DateTimeUtil.nowUtc(), dqPersistIntervalMs);
            if (storageStatsRepository.existsRowAtTimestamp("ads_dq_metrics_1m", "ts", bucketTs)) {
                log.debug("Skip DQ metrics persistence because current bucket already exists: {}", bucketTs);
                return;
            }
            Map<Object, Object> scoreEntries = redisTemplate.opsForHash().entries(RedisKeys.DQ_AVG_SCORE);
            java.util.OptionalDouble scoreAverage = scoreEntries.values().stream()
                    .map(MonitoringUtils::toNullableDouble)
                    .filter(java.util.Objects::nonNull)
                    .mapToDouble(Double::doubleValue)
                    .average();
            Double missingRate = MonitoringUtils.toNullableDouble(redisTemplate.opsForValue().get(RedisKeys.DQ_MISSING_RATE));
            Double outlierRate = MonitoringUtils.toNullableDouble(redisTemplate.opsForValue().get(RedisKeys.DQ_OUTLIER_RATE));
            // 没有评分或比率时本分钟未测量：不写行，趋势中留空，不能写入 avg_score=0、coverage=1（FR-48）。
            if (scoreAverage.isEmpty() || missingRate == null || outlierRate == null) {
                log.debug("Skip DQ metrics persistence for {}: no measurement in Redis", bucketTs);
                return;
            }
            double avgScore = scoreAverage.getAsDouble();
            long totalEvents = MonitoringUtils.toLong(redisTemplate.opsForValue().get(RedisKeys.DQ_TOTAL));
            long outliers = MonitoringUtils.toLong(redisTemplate.opsForValue().get(RedisKeys.DQ_OUTLIERS));
            double coverage = Math.max(0.0, Math.min(1.0, 1.0 - missingRate));

            String sql = "INSERT INTO ads_dq_metrics_1m " +
                    "(ts, avg_score, missing_rate, outlier_rate, coverage, total_events, outliers) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?)";
            clickHouseJdbcTemplate.update(sql,
                    bucketTs,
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

    private LocalDateTime floorToInterval(LocalDateTime time, long intervalMs) {
        long safeIntervalMs = Math.max(1_000L, intervalMs);
        long epochMillis = time.atZone(DateTimeUtil.UTC_ZONE).toInstant().toEpochMilli();
        long bucketMillis = (epochMillis / safeIntervalMs) * safeIntervalMs;
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(bucketMillis), DateTimeUtil.UTC_ZONE)
                .withNano(0);
    }

}
