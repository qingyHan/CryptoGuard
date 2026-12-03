package com.crypto.api.service;

import com.crypto.api.repository.StorageStatsRepository;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.constants.RedisKeys;
import com.crypto.common.monitoring.DqOutlierObservation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DqMetricsSchedulerTest {

    @Test
    void storageFailureEscapesToTheCoordinator() {
        RuntimeException failure = new DataAccessResourceFailureException("storage unavailable");
        when(storageStatsRepository.existsRowAtTimestamp(eq("ads_dq_metrics_1m"), eq("ts"), any(LocalDateTime.class)))
                .thenThrow(failure);
        DqMetricsScheduler scheduler = new DqMetricsScheduler(
                redisTemplate, clickHouseJdbcTemplate, storageStatsRepository, immediateCoordinator, sourceHealthEvidenceService, 60_000L);

        assertSame(failure,
                assertThrows(RuntimeException.class, scheduler::persistSnapshot));
        verifyNoInteractions(redisTemplate, clickHouseJdbcTemplate);
    }

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private SourceHealthEvidenceService sourceHealthEvidenceService;

    @Mock
    private JdbcTemplate clickHouseJdbcTemplate;

    @Mock
    private StorageStatsRepository storageStatsRepository;

    private final ScheduledJobCoordinator immediateCoordinator = (jobName, action) -> {
        action.run();
        return true;
    };

    @Test
    @SuppressWarnings("unchecked")
    void missingCoverageCannotCreateAPerfectHistoricalRow() {
        HashOperations<String, Object, Object> hash =
                mock(HashOperations.class);
        when(redisTemplate.opsForHash()).thenReturn(hash);
        when(hash.entries(RedisKeys.DQ_AVG_SCORE)).thenReturn(Map.of("BTC-USDT", "0.9"));
        when(hash.multiGet(DqOutlierObservation.KEY, DqOutlierObservation.FIELDS)).thenReturn(List.of("10", "0"));
        when(sourceHealthEvidenceService.currentMissingRate()).thenReturn(null);
        DqMetricsScheduler scheduler = new DqMetricsScheduler(redisTemplate, clickHouseJdbcTemplate,
                storageStatsRepository, immediateCoordinator, sourceHealthEvidenceService, 60_000L);

        scheduler.persistSnapshot();

        verify(sourceHealthEvidenceService).currentMissingRate();
        verifyNoInteractions(clickHouseJdbcTemplate);
    }

    @Test
    @SuppressWarnings("unchecked")
    void measuredZeroScoreAndMissingRateRemainValidHistoricalMeasurements() {
        HashOperations<String, Object, Object> hash =
                mock(HashOperations.class);
        when(redisTemplate.opsForHash()).thenReturn(hash);
        when(hash.entries(RedisKeys.DQ_AVG_SCORE)).thenReturn(Map.of("BTC-USDT", "0"));
        when(sourceHealthEvidenceService.currentMissingRate()).thenReturn(0.0d);
        when(hash.multiGet(DqOutlierObservation.KEY, DqOutlierObservation.FIELDS)).thenReturn(List.of("10", "0"));
        DqMetricsScheduler scheduler = new DqMetricsScheduler(redisTemplate, clickHouseJdbcTemplate,
                storageStatsRepository, immediateCoordinator, sourceHealthEvidenceService, 60_000L);

        scheduler.persistSnapshot();

        ArgumentCaptor<Object[]> values = ArgumentCaptor.forClass(Object[].class);
        verify(clickHouseJdbcTemplate).update(any(String.class), values.capture());
        assertEquals(0.0d, values.getValue()[1]);
        assertEquals(0.0d, values.getValue()[2]);
        assertEquals(0.0d, values.getValue()[3]);
        assertEquals(1.0d, values.getValue()[4]);
        assertEquals(10L, values.getValue()[5]);
        assertEquals(0L, values.getValue()[6]);
    }

    @Test
    @SuppressWarnings("unchecked")
    void absentOrInvalidCountsCannotBeArchivedAsMeasuredZero() {
        HashOperations<String, Object, Object> hash = mock(HashOperations.class);
        when(redisTemplate.opsForHash()).thenReturn(hash);
        when(hash.entries(RedisKeys.DQ_AVG_SCORE)).thenReturn(Map.of("BTC-USDT", "0.9"));
        when(sourceHealthEvidenceService.currentMissingRate()).thenReturn(0.1d);
        when(hash.multiGet(DqOutlierObservation.KEY, DqOutlierObservation.FIELDS))
                .thenReturn(Arrays.asList(null, null), Arrays.asList("10", null), List.of("10", "garbage"),
                        List.of("10", "-1"), List.of("10", "11"), List.of("9223372036854775808", "0"));
        var scheduler = new DqMetricsScheduler(redisTemplate, clickHouseJdbcTemplate, storageStatsRepository,
                immediateCoordinator, sourceHealthEvidenceService, 60_000L);

        for (int sample = 0; sample < 6; sample++) {
            scheduler.persistSnapshot();
        }

        verifyNoInteractions(clickHouseJdbcTemplate);
    }

    @Test
    @SuppressWarnings("unchecked")
    void persistSnapshotWritesNoRowWhenNothingWasMeasured() {
        // FR-48：无评分时曾写入 avg_score=0、coverage=1 的「满分」行
        when(storageStatsRepository.existsRowAtTimestamp(eq("ads_dq_metrics_1m"), eq("ts"), any(LocalDateTime.class)))
                .thenReturn(false);
        HashOperations<String, Object, Object> hash =
                mock(HashOperations.class);
        when(redisTemplate.opsForHash()).thenReturn(hash);
        when(hash.entries(RedisKeys.DQ_AVG_SCORE)).thenReturn(Map.of());

        DqMetricsScheduler scheduler = new DqMetricsScheduler(
                redisTemplate, clickHouseJdbcTemplate, storageStatsRepository, immediateCoordinator, sourceHealthEvidenceService, 60_000L);

        scheduler.persistSnapshot();

        verify(clickHouseJdbcTemplate, never()).update(any(String.class), any(Object[].class));
    }

    @Test
    void persistSnapshotShouldSkipWhenCurrentBucketAlreadyExists() {
        when(storageStatsRepository.existsRowAtTimestamp(eq("ads_dq_metrics_1m"), eq("ts"), any(LocalDateTime.class)))
                .thenReturn(true);

        DqMetricsScheduler scheduler = new DqMetricsScheduler(
                redisTemplate,
                clickHouseJdbcTemplate,
                storageStatsRepository,
                immediateCoordinator, sourceHealthEvidenceService, 60_000L);

        scheduler.persistSnapshot();

        verify(clickHouseJdbcTemplate, never()).update(any(String.class), any(Object[].class));
    }
}
