package com.crypto.api.service;

import com.crypto.api.repository.StorageStatsRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import com.crypto.common.utils.DateTimeUtil;
import org.springframework.dao.DataAccessResourceFailureException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LatencyMonitorServiceTest {

    @Test
    void featureSnapshotFreshnessShouldAccountForOneMinuteOpenTimeSemantics() {
        assertEquals("HEALTHY", LatencyMonitorService.freshnessStatus("ads_feature_snapshot_1m", 180));
        assertEquals("DEGRADED", LatencyMonitorService.freshnessStatus("ads_feature_snapshot_1m", 181));
        assertEquals("STALE", LatencyMonitorService.freshnessStatus("ads_feature_snapshot_1m", 361));
    }

    @Test
    void depthLiquidityFreshnessShouldUseOneMinuteDerivedTableSla() {
        assertEquals("HEALTHY", LatencyMonitorService.freshnessStatus("dws_depth_liquidity_1m", 180));
        assertEquals("DEGRADED", LatencyMonitorService.freshnessStatus("dws_depth_liquidity_1m", 181));
        assertEquals("STALE", LatencyMonitorService.freshnessStatus("dws_depth_liquidity_1m", 361));
    }

    @Test
    void fundingHistoryFreshnessShouldAllowHourlyCollectionCadence() {
        assertEquals("HEALTHY", LatencyMonitorService.freshnessStatus("dws_funding_rate_1h", 5_400));
        assertEquals("DEGRADED", LatencyMonitorService.freshnessStatus("dws_funding_rate_1h", 5_401));
        assertEquals("STALE", LatencyMonitorService.freshnessStatus("dws_funding_rate_1h", 9_001));
    }

    @Test
    void otherTablesShouldKeepTheExistingFreshnessSla() {
        assertEquals("HEALTHY", LatencyMonitorService.freshnessStatus("dws_kline_1m", 120));
        assertEquals("DEGRADED", LatencyMonitorService.freshnessStatus("dws_kline_1m", 121));
        assertEquals("STALE", LatencyMonitorService.freshnessStatus("dws_kline_1m", 301));
    }

    @Test
    void measurePipelineLatencyShouldUseCanonicalTableColumns() {
        StorageStatsRepository repository = mock(StorageStatsRepository.class);
        LocalDateTime now = DateTimeUtil.nowUtc().minusSeconds(30);
        when(repository.queryMaxTime("trade_details", "event_time")).thenReturn(now);
        when(repository.queryMaxTime("ods_trade_raw", "event_time")).thenReturn(now);
        when(repository.queryMaxTime("dwd_trade_norm", "event_time")).thenReturn(now);
        when(repository.queryMaxTime("kline_data", "close_time")).thenReturn(now);
        when(repository.queryMaxTime("dws_kline_1m", "close_time")).thenReturn(now);
        when(repository.queryMaxTime("ads_feature_snapshot_1m", "ts")).thenReturn(now);
        when(repository.queryMaxTime("dws_depth_liquidity_1m", "window_end")).thenReturn(now);
        when(repository.queryMaxTime("dws_funding_rate_1h", "bucket_time")).thenReturn(now);

        LatencyMonitorService service = new LatencyMonitorService(repository, new SimpleMeterRegistry());

        service.measurePipelineLatency();

        verify(repository).queryMaxTime("trade_details", "event_time");
        verify(repository).queryMaxTime("ods_trade_raw", "event_time");
        verify(repository).queryMaxTime("dwd_trade_norm", "event_time");
        verify(repository).queryMaxTime("kline_data", "close_time");
        verify(repository).queryMaxTime("dws_kline_1m", "close_time");
        verify(repository).queryMaxTime("ads_feature_snapshot_1m", "ts");
        verify(repository).queryMaxTime("dws_depth_liquidity_1m", "window_end");
        verify(repository).queryMaxTime("dws_funding_rate_1h", "bucket_time");
    }

    @Test
    void latestReadReplacesHealthyFactsWithUnknownOrEmptyAndCanRecover() {
        StorageStatsRepository repository = mock(StorageStatsRepository.class);
        LocalDateTime now = DateTimeUtil.nowUtc().minusSeconds(10);
        when(repository.queryMaxTime("trade_details", "event_time")).thenReturn(now)
                .thenThrow(new DataAccessResourceFailureException("private-query-payload"))
                .thenReturn(null).thenReturn(now);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        LatencyMonitorService service = new LatencyMonitorService(repository, registry);

        service.measurePipelineLatency();
        assertEquals("HEALTHY", service.getLatencySnapshots().get("trade_details").status());
        service.measurePipelineLatency();
        LatencyMonitorService.LatencySnapshot failed = service.getLatencySnapshots().get("trade_details");
        assertEquals("UNKNOWN", failed.status());
        assertNull(failed.lastDataTime());
        assertNull(failed.lagSeconds());
        assertEquals(0.0d, registry.get("pipeline.freshness.available").tag("table", "trade_details").gauge().value());
        assertEquals(1.0d, registry.get("pipeline.freshness.read.failures").tag("table", "trade_details").counter().count());

        service.measurePipelineLatency();
        assertEquals("UNOBSERVED", service.getLatencySnapshots().get("trade_details").status());
        assertNull(service.getLatencySnapshots().get("trade_details").lagSeconds());
        service.measurePipelineLatency();
        assertEquals("HEALTHY", service.getLatencySnapshots().get("trade_details").status());
        assertEquals(1.0d, registry.get("pipeline.freshness.available").tag("table", "trade_details").gauge().value());
    }

    @Test
    void readingAnOldSnapshotRecomputesAgeWithoutAnotherDatabaseQuery() {
        StorageStatsRepository repository = mock(StorageStatsRepository.class);
        Clock clock = mock(Clock.class);
        Instant initial = Instant.parse("2026-11-29T00:00:00Z");
        when(clock.instant()).thenReturn(initial);
        when(repository.queryMaxTime("trade_details", "event_time"))
                .thenReturn(LocalDateTime.ofInstant(initial.minusSeconds(10), ZoneOffset.UTC));
        LatencyMonitorService service = new LatencyMonitorService(repository, new SimpleMeterRegistry(), clock);
        service.measurePipelineLatency();
        assertEquals("HEALTHY", service.getLatencySnapshots().get("trade_details").status());

        when(clock.instant()).thenReturn(initial.plusSeconds(400));

        assertEquals("STALE", service.getLatencySnapshots().get("trade_details").status());
        assertEquals(410L, service.getLatencySnapshots().get("trade_details").lagSeconds());
        verify(repository).queryMaxTime("trade_details", "event_time");
    }
}
