package com.crypto.api.cognition.impl;

import com.crypto.cognition.evidence.model.MarketEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ModelPredictionSourceImplTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ModelPredictionSourceImpl source = new ModelPredictionSourceImpl(jdbc);
    private final MarketEvent event = MarketEvent.builder().symbol("BTC-USDT")
            .triggerTime(LocalDateTime.parse("2026-09-16T08:00:00")).build();

    @Test
    void serializesTheSamePredictionFixtureConsumedByVue() throws Exception {
        ObjectMapper json = new ObjectMapper();
        var expected = json.readTree(getClass().getResourceAsStream("/contracts/model-prediction.json"));
        ResultSet row = mock(ResultSet.class);
        for (String field : List.of("model_name", "signal", "gate_status", "gate_action",
                "recommendation_status", "model_version", "feature_version", "timeframe")) {
            when(row.getString(field)).thenReturn(expected.path(field).asText());
        }
        when(row.getBigDecimal("score")).thenReturn(new BigDecimal("0.000000"));
        // N-17：时间以 LocalDateTime（库中的 UTC）读取，不经 getTimestamp
        when(row.getObject("ts", java.time.LocalDateTime.class)).thenReturn(java.time.LocalDateTime.ofInstant(
                Instant.parse(expected.path("ts").asText()), java.time.ZoneOffset.UTC));
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<Map<String, Object>>>any(),
                eq("BTC-USDT"), eq("2026-09-16 08:00:00"))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            assertTrue(sql.contains("FROM ads_model_signal_active_1m"));
            assertTrue(sql.contains("ts <= toDateTime(?)"));
            assertTrue(sql.contains("ORDER BY ts DESC, updated_at DESC"));
            RowMapper<Map<String, Object>> mapper = invocation.getArgument(1);
            return List.of(mapper.mapRow(row, 0));
        });
        assertEquals(expected, json.readTree(json.writeValueAsString(source.predictionAt(event))));
    }

    @Test
    void distinguishesNoSampleFromSourceFailure() {
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<Map<String, Object>>>any(),
                any(Object[].class))).thenReturn(List.of());
        assertTrue(source.predictionAt(event).isEmpty());
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<Map<String, Object>>>any(),
                any(Object[].class))).thenThrow(new DataAccessResourceFailureException("offline"));
        assertThrows(DataAccessResourceFailureException.class, () -> source.predictionAt(event));
    }
}
