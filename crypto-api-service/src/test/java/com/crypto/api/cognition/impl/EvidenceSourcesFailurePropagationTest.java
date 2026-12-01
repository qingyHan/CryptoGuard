package com.crypto.api.cognition.impl;

import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.api.repository.OnChainAnalyticsRepository;
import com.crypto.cognition.caselib.CaseLibraryService;
import com.crypto.cognition.evidence.model.MarketEvent;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 验证 6 个认知证据源实现将存储异常原样传播给调用边界（EvidenceGraphBuilder），
 * 仅在查询正常且无匹配记录时返回空集合。
 */
class EvidenceSourcesFailurePropagationTest {

    private final MarketEvent event = MarketEvent.builder()
            .eventId("evt-source-failure")
            .symbol("BTC-USDT")
            .triggerTime(LocalDateTime.parse("2026-09-16T08:00:00"))
            .build();

    @Test
    void klineSourcePropagatesStorageFailureAndReturnsEmptyOnNoRows() {
        ClickHouseRepository repository = mock(ClickHouseRepository.class);
        KlineSourceImpl source = new KlineSourceImpl(repository);

        when(repository.queryCanonicalKlineData(anyString(), anyString(), any(), any(), any()))
                .thenReturn(List.of());
        assertTrue(source.windowAround(event, 60, 30).isEmpty());

        when(repository.queryCanonicalKlineData(anyString(), anyString(), any(), any(), any()))
                .thenThrow(new DataAccessResourceFailureException("clickhouse offline"));
        assertThrows(DataAccessResourceFailureException.class,
                () -> source.windowAround(event, 60, 30));
    }

    @Test
    void tradeSourcePropagatesStorageFailureAndReturnsEmptyOnNoRows() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TradeSourceImpl source = new TradeSourceImpl(jdbc);

        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<com.crypto.common.entity.TradeEvent>>any(),
                any(Object[].class))).thenReturn(List.of());
        assertTrue(source.burstNear(event, 5000L).isEmpty());

        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<com.crypto.common.entity.TradeEvent>>any(),
                any(Object[].class))).thenThrow(new DataAccessResourceFailureException("clickhouse offline"));
        assertThrows(DataAccessResourceFailureException.class,
                () -> source.burstNear(event, 5000L));
    }

    @Test
    void featureSourcePropagatesStorageFailureAndReturnsEmptyOnNoRows() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        FeatureSourceImpl source = new FeatureSourceImpl(new FeatureModelRepository(jdbc));

        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<java.util.Map<String, Object>>>any(),
                any(Object[].class))).thenReturn(List.of());
        assertTrue(source.snapshotAt(event).isEmpty());

        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<java.util.Map<String, Object>>>any(),
                any(Object[].class))).thenThrow(new DataAccessResourceFailureException("clickhouse offline"));
        assertThrows(DataAccessResourceFailureException.class,
                () -> source.snapshotAt(event));
    }

    @Test
    void onChainEventSourcePropagatesStorageFailureAndReturnsEmptyOnNoRows() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OnChainEventSourceImpl source = new OnChainEventSourceImpl(new OnChainAnalyticsRepository(jdbc));

        when(jdbc.query(anyString(),
                org.mockito.ArgumentMatchers.<RowMapper<com.crypto.common.entity.OnChainTransferEvent>>any(),
                any(Object[].class))).thenReturn(List.of());
        assertTrue(source.eventsNear(event, Duration.ofMinutes(5)).isEmpty());

        when(jdbc.query(anyString(),
                org.mockito.ArgumentMatchers.<RowMapper<com.crypto.common.entity.OnChainTransferEvent>>any(),
                any(Object[].class))).thenThrow(new DataAccessResourceFailureException("clickhouse offline"));
        assertThrows(DataAccessResourceFailureException.class,
                () -> source.eventsNear(event, Duration.ofMinutes(5)));
    }

    @Test
    void suspectSourcePropagatesStorageFailureAndReturnsEmptyOnNoRows() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        SuspectSourceImpl source = new SuspectSourceImpl(new ClickHouseRepository(jdbc));

        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<java.util.Map<String, Object>>>any(),
                any(Object[].class))).thenReturn(List.of());
        assertTrue(source.suspectNear(event).isEmpty());

        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<java.util.Map<String, Object>>>any(),
                any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("clickhouse offline"));
        assertThrows(DataAccessResourceFailureException.class,
                () -> source.suspectNear(event));
    }

    @Test
    void caseLibrarySourcePropagatesServiceFailureAndReturnsEmptyOnNoMatches() {
        CaseLibraryService service = mock(CaseLibraryService.class);
        CaseLibrarySourceImpl source = new CaseLibrarySourceImpl(service);

        when(service.recallTop(any(), anyInt())).thenReturn(List.of());
        assertTrue(source.recallTop(event, 5).isEmpty());

        when(service.recallTop(any(), anyInt()))
                .thenThrow(new IllegalStateException("case_recall_unavailable"));
        assertThrows(IllegalStateException.class,
                () -> source.recallTop(event, 5));
    }
}

