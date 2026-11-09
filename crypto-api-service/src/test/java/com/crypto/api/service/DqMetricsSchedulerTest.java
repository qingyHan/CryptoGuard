package com.crypto.api.service;

import com.crypto.api.repository.StorageStatsRepository;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DqMetricsSchedulerTest {

    @Mock
    private StringRedisTemplate redisTemplate;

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
    @SuppressWarnings("unchecked")
    void persistSnapshotWritesNoRowWhenNothingWasMeasured() {
        // FR-48：无评分时曾写入 avg_score=0、coverage=1 的「满分」行
        when(storageStatsRepository.existsRowAtTimestamp(eq("ads_dq_metrics_1m"), eq("ts"), any(LocalDateTime.class)))
                .thenReturn(false);
        org.springframework.data.redis.core.HashOperations<String, Object, Object> hash =
                org.mockito.Mockito.mock(org.springframework.data.redis.core.HashOperations.class);
        when(redisTemplate.opsForHash()).thenReturn(hash);
        when(hash.entries(com.crypto.common.constants.RedisKeys.DQ_AVG_SCORE)).thenReturn(java.util.Map.of());

        DqMetricsScheduler scheduler = new DqMetricsScheduler(
                redisTemplate, clickHouseJdbcTemplate, storageStatsRepository, immediateCoordinator);
        ReflectionTestUtils.setField(scheduler, "dqPersistIntervalMs", 60_000L);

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
                immediateCoordinator);
        ReflectionTestUtils.setField(scheduler, "dqPersistIntervalMs", 60_000L);

        scheduler.persistSnapshot();

        verify(clickHouseJdbcTemplate, never()).update(any(String.class), any(Object[].class));
    }
}
