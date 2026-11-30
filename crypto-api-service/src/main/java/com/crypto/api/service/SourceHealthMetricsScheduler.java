package com.crypto.api.service;

import com.crypto.api.repository.StorageStatsRepository;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDateTime;

/** 只归档经统一证据边界确认有效的源健康快照。 */
@Slf4j
@Service
public final class SourceHealthMetricsScheduler {
    private static final String JOB_NAME = "source-health-metrics-persist";
    private final SourceHealthEvidenceService sourceHealthEvidenceService;
    private final JdbcTemplate clickHouseJdbcTemplate;
    private final StorageStatsRepository storageStatsRepository;
    private final ScheduledJobCoordinator scheduledJobCoordinator;
    private final long sourcePersistIntervalMs;

    public SourceHealthMetricsScheduler(SourceHealthEvidenceService sourceHealthEvidenceService,
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            StorageStatsRepository storageStatsRepository, ScheduledJobCoordinator scheduledJobCoordinator,
            @Value("${crypto.monitor.sourcePersistIntervalMs:60000}") long sourcePersistIntervalMs) {
        if (sourcePersistIntervalMs < 1000) {
            throw new IllegalArgumentException("Source snapshot interval must be at least one second");
        }
        this.sourceHealthEvidenceService = sourceHealthEvidenceService;
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.storageStatsRepository = storageStatsRepository;
        this.scheduledJobCoordinator = scheduledJobCoordinator;
        this.sourcePersistIntervalMs = sourcePersistIntervalMs;
    }

    @Scheduled(fixedRateString = "${crypto.monitor.sourcePersistIntervalMs:60000}")
    public void persistSnapshot() {
        scheduledJobCoordinator.run(JOB_NAME, this::persistSnapshotInternal);
    }

    private void persistSnapshotInternal() {
        SourceHealthEvidenceService.Snapshot snapshot = sourceHealthEvidenceService.currentSnapshot();
        if (!snapshot.available()) {
            log.debug("Skip source health persistence: snapshot unavailable");
            return;
        }
        SourceHealthEvidenceService.Measurements measurements = snapshot.measurements().orElseThrow();
        if (measurements.globalCoverage() == null) return;
        long bucketMillis = snapshot.observedAt().orElseThrow() / sourcePersistIntervalMs * sourcePersistIntervalMs;
        LocalDateTime bucket = LocalDateTime.ofInstant(Instant.ofEpochMilli(bucketMillis), DateTimeUtil.UTC_ZONE).withNano(0);
        if (storageStatsRepository.existsRowAtTimestamp("ads_source_health_1m", "ts", bucket)) return;
        String sql = "INSERT INTO ads_source_health_1m " +
                "(ts, global_coverage, healthy_symbols, degraded_symbols, active_symbols, tracked_symbols, " +
                "source_okx_active, source_binance_active, source_bybit_active, status) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        clickHouseJdbcTemplate.update(sql, bucket, measurements.globalCoverage(),
                measurements.healthySymbols(), measurements.degradedSymbols(), measurements.activeSymbols(),
                measurements.trackedSymbols(), measurements.okxActive(), measurements.binanceActive(),
                measurements.bybitActive(), snapshot.status().name());
    }
}
