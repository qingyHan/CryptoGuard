package com.crypto.api.cognition.impl;

import com.crypto.cognition.evidence.EvidenceGraphBuilder;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.model.NodeType;
import com.crypto.cognition.evidence.source.KlineSource;
import com.crypto.cognition.evidence.source.OrderbookSource;
import com.crypto.cognition.evidence.source.OnChainEventSource;
import com.crypto.cognition.evidence.source.FeatureSource;
import com.crypto.cognition.evidence.source.CaseLibrarySource;
import com.crypto.cognition.evidence.source.ModelPredictionSource;
import com.crypto.cognition.evidence.source.SuspectSource;
import com.crypto.common.entity.TradeEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.sql.ResultSet;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.ArrayList;
import java.util.UUID;
import java.util.stream.Stream;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class TradeSourceIdentityTest {
    private final ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule());
    private final MarketEvent event = MarketEvent.builder().eventId("identity-probe").symbol("BTC-USDT")
            .triggerTime(LocalDateTime.of(2026, 11, 28, 12, 0)).build();

    static Stream<Arguments> numericCases() {
        return Stream.of(Arguments.of(null, null), Arguments.of("", null), Arguments.of(" ", null),
                Arguments.of("0", 0L), Arguments.of("00123", 123L),
                Arguments.of("9223372036854775807", Long.MAX_VALUE), Arguments.of("9223372036854775808", null));
    }

    @ParameterizedTest
    @MethodSource("numericCases")
    void storedIdentityIsPreservedAndNumericCompatibilityDoesNotInventAValue(String rawId, Long numeric) throws Exception {
        var source = source(Collections.singletonList(rawId));
        var trade = source.burstNear(event, 5000).getFirst();
        assertEquals("stored-event-0", trade.getEventId());
        assertEquals("stored-event-0", trade.resolvedEventId());
        assertEquals(rawId == null || rawId.isBlank() ? null : rawId, trade.getSourceTradeId());
        assertEquals(numeric, trade.getTradeId());
    }

    @Test
    void collidingUuidIdsRemainDistinctThroughActualEvidenceGraphSerialization() throws Exception {
        var pair = json.readTree(getClass().getResourceAsStream("/contracts/trade-id-collision.json"));
        String first = pair.get(0).asText();
        String second = pair.get(1).asText();
        assertNotEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());
        for (String id : List.of(first, second)) {
            assertEquals(4, UUID.fromString(id).version());
            assertEquals(id, UUID.fromString(id).toString());
        }
        var source = source(List.of(first, second));
        var builder = new EvidenceGraphBuilder(mock(KlineSource.class), mock(OrderbookSource.class), source,
                mock(OnChainEventSource.class), mock(FeatureSource.class), mock(CaseLibrarySource.class),
                mock(ModelPredictionSource.class), mock(SuspectSource.class), json);
        try {
            var graph = builder.buildFor(event);
            var nodes = graph.nodesByType(NodeType.TRADE_BURST);
            assertEquals(1, nodes.size());
            var payload = json.readTree(nodes.getFirst().getPayload());
            assertEquals(2, payload.size());
            assertEquals(first, payload.get(0).get("tid").asText());
            assertEquals(second, payload.get(1).get("tid").asText());
            assertEquals("stored-event-0", payload.get(0).get("id").asText());
            assertEquals("stored-event-1", payload.get(1).get("id").asText());
            assertFalse(payload.get(0).hasNonNull("t"));
            assertFalse(payload.get(1).hasNonNull("t"));
        } finally {
            builder.close();
        }
    }

    private TradeSourceImpl source(List<String> ids) throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<TradeEvent>>any(), any(Object[].class)))
                .thenAnswer(call -> {
                    RowMapper<TradeEvent> mapper = call.getArgument(1);
                    List<TradeEvent> rows = new ArrayList<>();
                    for (int i = 0; i < ids.size(); i++) {
                        ResultSet row = mock(ResultSet.class);
                        when(row.getString("trade_id")).thenReturn(ids.get(i));
                        when(row.getString("event_id")).thenReturn("stored-event-" + i);
                        when(row.getObject("event_time", LocalDateTime.class)).thenReturn(event.getTriggerTime());
                        when(row.getString("std_symbol")).thenReturn("BTC-USDT");
                        when(row.getString("exchange")).thenReturn("bybit");
                        when(row.getString("source_symbol")).thenReturn("BTCUSDT");
                        when(row.getBigDecimal("price")).thenReturn(new java.math.BigDecimal("100"));
                        when(row.getBigDecimal("qty")).thenReturn(new java.math.BigDecimal("6000"));
                        when(row.getBigDecimal("dq_score")).thenReturn(java.math.BigDecimal.ONE);
                        rows.add(mapper.mapRow(row, i));
                    }
                    return rows;
                });
        return new TradeSourceImpl(jdbc);
    }
}
