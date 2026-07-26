package com.crypto.api.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SourceHealthEvidenceServiceTest {

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Test
    void getSourceHealthShouldParseJsonStringAndEnrichSelectedSources() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("monitor:source:health:global")).thenReturn("""
                {
                  "trackedSymbols": 4,
                  "activeSymbols": 4,
                  "expectedSources": 3,
                  "healthySymbols": 3,
                  "degradedSymbols": 1,
                  "globalCoverage": 0.75,
                  "minHealthyCoverage": 0.666,
                  "sourceActiveSymbols": {"okx": 4, "binance": 0, "bybit": 2}
                }
                """);
        when(valueOperations.get("monitor:source:last_seen:okx")).thenReturn(String.valueOf(System.currentTimeMillis()));
        when(valueOperations.get("monitor:source:last_seen:binance")).thenReturn(null);

        SourceHealthEvidenceService service = new SourceHealthEvidenceService(stringRedisTemplate);

        Map<String, Object> payload = service.getSourceHealth("okx,binance");

        assertEquals("DEGRADED", payload.get("status"));
        assertEquals("coverage-or-ratio-threshold-exceeded", payload.get("statusReason"));
        assertEquals(0.25d, (Double) payload.get("degradedRatio"), 1e-9);
        assertEquals(List.of("okx", "binance"), payload.get("selectedSources"));
        assertEquals(List.of("okx"), payload.get("connectedSources"));
        assertEquals(0.5d, (Double) payload.get("selectedSourceCoverage"), 1e-9);
        Map<?, ?> connectivity = (Map<?, ?>) payload.get("selectedSourceConnectivity");
        Map<?, ?> okx = (Map<?, ?>) connectivity.get("okx");
        Map<?, ?> binance = (Map<?, ?>) connectivity.get("binance");
        assertTrue((Boolean) okx.get("connected"));
        assertFalse((Boolean) okx.get("stale"));
        assertFalse((Boolean) binance.get("connected"));
        assertTrue((Boolean) binance.get("stale"));
        assertEquals(-1L, binance.get("lastSeenAgeMs"));
    }

    @Test
    void getSourceHealthShouldReturnStartingFallbackWhenGlobalPayloadIsMissing() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("monitor:source:health:global")).thenReturn(null);
        when(valueOperations.get("monitor:source:coverage:global")).thenReturn("0.42");

        SourceHealthEvidenceService service = new SourceHealthEvidenceService(stringRedisTemplate);

        Map<String, Object> payload = service.getSourceHealth(null);

        assertEquals("STARTING", payload.get("status"));
        assertEquals(0, payload.get("trackedSymbols"));
        assertEquals(0, payload.get("activeSymbols"));
        assertEquals(0.42d, (Double) payload.get("globalCoverage"), 1e-9);
        assertEquals(List.of("okx", "binance", "bybit"), payload.get("selectedSources"));
        assertEquals(0.0d, (Double) payload.get("selectedSourceCoverage"), 1e-9);
        assertEquals("selectedSources", payload.get("qualityMode"));
    }
}
