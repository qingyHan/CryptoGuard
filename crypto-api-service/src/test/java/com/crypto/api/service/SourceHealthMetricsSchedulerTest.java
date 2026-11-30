package com.crypto.api.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import com.crypto.api.repository.StorageStatsRepository;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import com.crypto.api.config.SourceHealthProperties;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import org.springframework.dao.DataAccessResourceFailureException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SourceHealthMetricsSchedulerTest {

    @Test
    void unavailableEvidenceDoesNotCreateAHealthyHistoricalRow() {
        SourceHealthEvidenceService evidence = mock(SourceHealthEvidenceService.class);
        when(evidence.currentSnapshot()).thenReturn(new SourceHealthEvidenceService.Snapshot(
                Map.of(), Optional.empty(), OptionalLong.empty(),
                SourceHealthEvidenceService.Quality.MISSING_TIMESTAMP, SourceHealthEvidenceService.Status.UNKNOWN, 60_000L));
        SourceHealthMetricsScheduler scheduler = new SourceHealthMetricsScheduler(evidence, clickHouseJdbcTemplate,
                storageStatsRepository, immediateCoordinator, 60_000L);

        scheduler.persistSnapshot();

        verifyNoInteractions(clickHouseJdbcTemplate, storageStatsRepository);
    }

    @Test
    void failedArchiveWriteEscapesToTheCoordinatorInsteadOfBecomingSuccess() {
        SourceHealthEvidenceService evidence = mock(SourceHealthEvidenceService.class);
        when(evidence.currentSnapshot()).thenReturn(new SourceHealthEvidenceService.Snapshot(
                Map.of(), Optional.of(new SourceHealthEvidenceService.Measurements(0.0d, 0.666, 1, 1, 0, 1, 0, 0, 0)),
                OptionalLong.of(60_000L), SourceHealthEvidenceService.Quality.CURRENT,
                SourceHealthEvidenceService.Status.DEGRADED, 60_000L));
        RuntimeException failure = new DataAccessResourceFailureException("archive unavailable");
        when(clickHouseJdbcTemplate.update(any(String.class), any(Object[].class))).thenThrow(failure);
        SourceHealthMetricsScheduler scheduler = new SourceHealthMetricsScheduler(evidence, clickHouseJdbcTemplate,
                storageStatsRepository, immediateCoordinator, 60_000L);

        Assertions.assertSame(failure, Assertions.assertThrows(RuntimeException.class, scheduler::persistSnapshot));
        verify(storageStatsRepository).existsRowAtTimestamp("ads_source_health_1m", "ts",
                LocalDateTime.of(1970, 1, 1, 0, 1));
    }

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Mock
    private JdbcTemplate clickHouseJdbcTemplate;

    @Mock
    private StorageStatsRepository storageStatsRepository;

    private final ScheduledJobCoordinator immediateCoordinator = (jobName, action) -> {
        action.run();
        return true;
    };

    @Test
    void startupWithoutACoverageMeasurementDoesNotArchiveZeroCoverage() {
        SourceHealthEvidenceService evidence = mock(SourceHealthEvidenceService.class);
        when(evidence.currentSnapshot()).thenReturn(new SourceHealthEvidenceService.Snapshot(
                Map.of(), Optional.of(new SourceHealthEvidenceService.Measurements(null, 0.666, 0, 1, 0, 0, 0, 0, 0)),
                OptionalLong.of(60_000L), SourceHealthEvidenceService.Quality.CURRENT,
                SourceHealthEvidenceService.Status.STARTING, 60_000L));
        SourceHealthMetricsScheduler scheduler = new SourceHealthMetricsScheduler(evidence, clickHouseJdbcTemplate,
                storageStatsRepository, immediateCoordinator, 60_000L);

        scheduler.persistSnapshot();

        verifyNoInteractions(clickHouseJdbcTemplate, storageStatsRepository);
    }

    @Test
    void persistSnapshotShouldWriteBucketedTimestamp() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("monitor:source:health:global")).thenReturn("""
                {
                  "globalCoverage": 0.98,
                  "minHealthyCoverage": 0.666,
                  "updatedAt": %d,
                  "healthySymbols": 12,
                  "degradedSymbols": 1,
                  "activeSymbols": 13,
                  "trackedSymbols": 15,
                  "sourceActiveSymbols": {
                    "okx": 5,
                    "binance": 4,
                    "bybit": 4
                  }
                }
                """.formatted(System.currentTimeMillis()));
        when(storageStatsRepository.existsRowAtTimestamp(eq("ads_source_health_1m"), eq("ts"), any(LocalDateTime.class)))
                .thenReturn(false);

        SourceHealthMetricsScheduler scheduler = new SourceHealthMetricsScheduler(
                new SourceHealthEvidenceService(stringRedisTemplate, new SourceHealthProperties(), new SimpleMeterRegistry()),
                clickHouseJdbcTemplate,
                storageStatsRepository,
                immediateCoordinator, 60_000L);

        scheduler.persistSnapshot();

        ArgumentCaptor<Object[]> paramsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(clickHouseJdbcTemplate).update(any(String.class), paramsCaptor.capture());
        Object[] params = paramsCaptor.getValue();
        Assertions.assertNotNull(params);
        Assertions.assertTrue(params.length >= 1);
        Assertions.assertInstanceOf(LocalDateTime.class, params[0]);
        LocalDateTime bucketTs = (LocalDateTime) params[0];
        Assertions.assertEquals(0, bucketTs.getSecond());
        Assertions.assertEquals(0, bucketTs.getNano());
    }
}
