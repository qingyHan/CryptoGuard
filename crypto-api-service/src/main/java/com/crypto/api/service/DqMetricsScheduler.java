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
import org.springframework.dao.DataRetrievalFailureException;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * 定时落库DQ指标（ClickHouse）
 */
@Slf4j
@Service
public final class DqMetricsScheduler {

    private static final String JOB_NAME = "dq-metrics-persist";

    private final StringRedisTemplate redisTemplate;
    private final JdbcTemplate clickHouseJdbcTemplate;
    private final StorageStatsRepository storageStatsRepository;
    private final ScheduledJobCoordinator scheduledJobCoordinator;
    private final SourceHealthEvidenceService sourceHealthEvidenceService;

    private final long dqPersistIntervalMs;

    public DqMetricsScheduler(StringRedisTemplate redisTemplate,
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            StorageStatsRepository storageStatsRepository,
            ScheduledJobCoordinator scheduledJobCoordinator,
            SourceHealthEvidenceService sourceHealthEvidenceService,
            @Value("${crypto.monitor.dqPersistIntervalMs:60000}") long dqPersistIntervalMs) {
        if (dqPersistIntervalMs < 1000) {
            throw new IllegalArgumentException("DQ snapshot interval must be at least one second");
        }
        this.dqPersistIntervalMs = dqPersistIntervalMs;
        this.redisTemplate = redisTemplate;
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.storageStatsRepository = storageStatsRepository;
        this.scheduledJobCoordinator = scheduledJobCoordinator;
        this.sourceHealthEvidenceService = sourceHealthEvidenceService;
    }

    @Scheduled(fixedRateString = "${crypto.monitor.dqPersistIntervalMs:60000}")
    public void persistSnapshot() {
        scheduledJobCoordinator.run(JOB_NAME, this::persistSnapshotInternal);
    }

    private void persistSnapshotInternal() {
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
        if (scoreAverage.isEmpty()) return;
        Double missingRate = sourceHealthEvidenceService.currentMissingRate();
        Double outlierRate = MonitoringUtils.toNullableDouble(redisTemplate.opsForValue().get(RedisKeys.DQ_OUTLIER_RATE));
        // 没有评分或比率时本分钟未测量：不写行，趋势中留空，不能写入 avg_score=0、coverage=1。
        if (missingRate == null || outlierRate == null) {
            log.debug("Skip DQ metrics persistence for {}: no measurement in Redis", bucketTs);
            return;
        }
        double avgScore = scoreAverage.getAsDouble();
        Long totalEvents = MonitoringUtils.toNullableLong(redisTemplate.opsForValue().get(RedisKeys.DQ_TOTAL));
        Long outliers = MonitoringUtils.toNullableLong(redisTemplate.opsForValue().get(RedisKeys.DQ_OUTLIERS));
        if (totalEvents == null || outliers == null) return;
        if (avgScore < 0 || avgScore > 1 || missingRate < 0 || missingRate > 1
                || outlierRate < 0 || outlierRate > 1 || totalEvents < 0 || outliers < 0) {
            throw new DataRetrievalFailureException("DQ snapshot contains invalid measurements");
        }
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
    }

    private LocalDateTime floorToInterval(LocalDateTime time, long intervalMs) {
        long epochMillis = time.atZone(DateTimeUtil.UTC_ZONE).toInstant().toEpochMilli();
        long bucketMillis = (epochMillis / intervalMs) * intervalMs;
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(bucketMillis), DateTimeUtil.UTC_ZONE)
                .withNano(0);
    }

}
