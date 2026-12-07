package com.crypto.api.cognition.impl;

import com.crypto.api.repository.ClickHouseMonitoringTrends;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.api.repository.OnChainAnalyticsRepository;
import com.crypto.cognition.caselib.CaseLibraryService;
import com.crypto.cognition.caselib.FeatureVectorizer;
import com.crypto.cognition.caselib.PgvectorClient;
import com.crypto.cognition.caselib.model.CaseAnchor;
import com.crypto.cognition.config.CognitionProperties;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.model.CaseReference;
import com.crypto.cognition.evidence.model.CaseReader;
import com.crypto.cognition.evidence.source.CaseLibrarySource;
import com.crypto.cognition.evidence.source.KlineSource;
import com.crypto.cognition.port.outbound.ScheduledTaskCoordinator;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 验证 6 个认知证据源实现将存储异常原样传播给调用边界（EvidenceGraphBuilder），
 * 仅在查询正常且无匹配记录时返回空集合。
 */
class EvidenceSourcesFailurePropagationTest {

    private final CaseReader reader = new CaseReader(1, 7, false);
    private final MarketEvent event = MarketEvent.builder()
            .eventId("evt-source-failure").caseReference(new CaseReference(1, "evt-source-failure", 1))
            .caseOwnerId(7L).caseReader(reader)
            .eventType("PRICE_SURGE")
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
        SuspectSourceImpl source = new SuspectSourceImpl(
                new ClickHouseRepository(jdbc, mock(ClickHouseMonitoringTrends.class)));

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
    void caseLibraryPortUsesTheServiceAndSeparatesInvalidInputEmptyAndStorageFailure() {
        PgvectorClient repository = mock(PgvectorClient.class);
        CognitionProperties properties = new CognitionProperties();
        properties.setEnabled(true);
        properties.getCaselib().setEnabled(true);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(PgvectorClient.class, () -> repository);
            context.registerBean(FeatureVectorizer.class, () -> mock(FeatureVectorizer.class));
            context.registerBean(KlineSource.class, () -> mock(KlineSource.class));
            context.registerBean(CognitionProperties.class, () -> properties);
            context.registerBean(ScheduledTaskCoordinator.class, () -> (task, action) -> false);
            context.register(CaseLibraryService.class);
            context.refresh();
            CaseLibrarySource source = context.getBean(CaseLibrarySource.class);
            assertSame(context.getBean(CaseLibraryService.class), source);
            assertThrows(IllegalArgumentException.class, () -> source.recallTop(null, 5));

            when(repository.findAnchor(event.getCaseReference())).thenReturn(Optional.of(
                    new CaseAnchor(event.getCaseReference(), 7L, event.getSymbol(), event.getTriggerTime(), event.getEventType(), event.getMessage(), true)));
            when(repository.findSimilarForCase(event.getCaseReference(), reader, 5)).thenReturn(Optional.of(List.of()));
            assertTrue(source.recallTop(event, 5).isEmpty());

            var failure = new DataAccessResourceFailureException("synthetic case storage outage");
            when(repository.findSimilarForCase(event.getCaseReference(), reader, 5)).thenThrow(failure);
            assertSame(failure, assertThrows(DataAccessResourceFailureException.class,
                    () -> source.recallTop(event, 5)));
        }
    }
}

