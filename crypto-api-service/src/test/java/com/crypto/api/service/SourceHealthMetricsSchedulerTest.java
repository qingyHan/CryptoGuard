package com.crypto.api.service;

import com.crypto.api.repository.StorageStatsRepository;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings("unchecked")
class SourceHealthMetricsSchedulerTest {

    @Mock
    private RedisTemplate<String, Object> redisTemplate;

    @Mock
    private ValueOperations<String, Object> valueOperations;

    @Mock
    private JdbcTemplate clickHouseJdbcTemplate;

    @Mock
    private StorageStatsRepository storageStatsRepository;

    private final ScheduledJobCoordinator immediateCoordinator = (jobName, action) -> {
        action.run();
        return true;
    };

    @Test
    void persistSnapshotShouldWriteBucketedTimestamp() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("monitor:source:health:global")).thenReturn(Map.of(
                "globalCoverage", 0.98d,
                "healthySymbols", 12,
                "degradedSymbols", 1,
                "activeSymbols", 13,
                "trackedSymbols", 15,
                "sourceActiveSymbols", Map.of(
                        "okx", 5,
                        "binance", 4,
                        "bybit", 4)));
        when(storageStatsRepository.existsRowAtTimestamp(eq("ads_source_health_1m"), eq("ts"), any(LocalDateTime.class)))
                .thenReturn(false);

        SourceHealthMetricsScheduler scheduler = new SourceHealthMetricsScheduler(
                redisTemplate,
                clickHouseJdbcTemplate,
                storageStatsRepository,
                immediateCoordinator);
        ReflectionTestUtils.setField(scheduler, "sourcePersistIntervalMs", 60_000L);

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
