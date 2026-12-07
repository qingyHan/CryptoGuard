package com.crypto.api.repository;

import com.crypto.api.exception.ClickHouseQueryException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import static com.crypto.api.exception.ClickHouseQueryException.FailureKind.TIMEOUT;
import static com.crypto.api.exception.ClickHouseQueryException.FailureKind.UNAVAILABLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ClickHouseMonitoringTrendsTest {

    @Test
    @Timeout(12)
    void aStalledTrendTimesOutAndBoundsQueuedReadsUntilRecovery() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        CountDownLatch queryStarted = new CountDownLatch(1);
        Semaphore releaseQuery = new Semaphore(0);
        when(jdbc.queryForList(contains("ads_dq_metrics_1m"), eq(10))).thenAnswer(invocation -> {
            queryStarted.countDown();
            releaseQuery.acquireUninterruptibly();
            return List.of();
        });
        List<Map<String, Object>> sourceRows = List.of(Map.of("global_coverage", 0.75));
        when(jdbc.queryForList(contains("ads_source_health_1m"), eq(10))).thenReturn(sourceRows);

        try (var trends = new ClickHouseMonitoringTrends(jdbc, 1, Duration.ofSeconds(2))) {
            try {
                var callerTimeout = assertThrows(ClickHouseQueryException.class, () -> trends.queryDqMetrics(10));
                assertEquals(TIMEOUT, callerTimeout.failureKind());
                assertEquals(0L, queryStarted.getCount());

                var queued = new FutureTask<>(() -> assertThrows(ClickHouseQueryException.class,
                        () -> trends.querySourceHealthMetrics(10)).failureKind());
                Thread caller = Thread.ofPlatform().daemon().start(queued);
                while (caller.getState() != Thread.State.TIMED_WAITING && !queued.isDone()) {
                    Thread.sleep(1);
                }
                assertEquals(Thread.State.TIMED_WAITING, caller.getState());
                var saturated = assertThrows(ClickHouseQueryException.class, () -> trends.querySourceHealthMetrics(10));
                assertEquals(UNAVAILABLE, saturated.failureKind());
                assertEquals(TIMEOUT, queued.get(3, TimeUnit.SECONDS));
            } finally {
                releaseQuery.release();
            }

            assertEquals(sourceRows, trends.querySourceHealthMetrics(10));
            verify(jdbc).queryForList(contains("ads_source_health_1m"), eq(10));
        }
    }
}
