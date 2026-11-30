package com.crypto.api.service;

import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DqAutonomyMonitorServiceTest {

    @Test
    void evaluateShouldPassWhenCollectorPausedImpactedExchange() {
        DqIncidentMonitorService incidentMonitorService = mock(DqIncidentMonitorService.class);
        RestTemplate restTemplate = mock(RestTemplate.class);
        when(incidentMonitorService.getCurrentRemediationPlan()).thenReturn(plan(
                "PAUSE_EXCHANGE_AND_REDUCE_LOAD",
                "EXCHANGE",
                "BYBIT",
                List.of("BTC-USDT", "ETH-USDT"),
                true,
                true));
        stubCollectorStatus(restTemplate, Map.of(
                "collectorRole", "LEADER",
                "loadSheddingActive", true,
                "ingressLoadSheddingActive", false,
                "activeBybitSymbols", List.of(),
                "dqRemediation", Map.of(
                        "active", true,
                        "action", "PAUSE_EXCHANGE_AND_REDUCE_LOAD",
                        "scope", "EXCHANGE",
                        "exchange", "BYBIT",
                        "suppressedSymbols", List.of("BTC-USDT", "ETH-USDT"),
                        "forceLoadShedding", true,
                        "pauseExchange", true,
                        "reason", "dqIncident=ALERT,exchange=BYBIT")));

        DqAutonomyMonitorService service = service(incidentMonitorService, restTemplate);

        DqAutonomyMonitorService.DqAutonomySnapshot snapshot = service.evaluate();

        assertTrue(snapshot.ready());
        assertEquals("PASS", snapshot.status());
        assertTrue(snapshot.collectorCompliant());
        assertEquals(List.of(), snapshot.observedActiveSymbols());
        assertEquals("BYBIT", snapshot.expectedExchange());
    }

    @Test
    void evaluateShouldFailWhenSuppressedSymbolIsStillActive() {
        DqIncidentMonitorService incidentMonitorService = mock(DqIncidentMonitorService.class);
        RestTemplate restTemplate = mock(RestTemplate.class);
        when(incidentMonitorService.getCurrentRemediationPlan()).thenReturn(plan(
                "REDUCE_LOAD_AND_SUPPRESS_SYMBOLS",
                "SYMBOL",
                "BINANCE",
                List.of("BTC-USDT"),
                true,
                false));
        stubCollectorStatus(restTemplate, Map.of(
                "collectorRole", "LEADER",
                "loadSheddingActive", true,
                "activeBinanceSymbols", List.of("btcusdt", "ethusdt"),
                "dqRemediation", Map.of(
                        "active", true,
                        "action", "REDUCE_LOAD_AND_SUPPRESS_SYMBOLS",
                        "scope", "SYMBOL",
                        "exchange", "BINANCE",
                        "suppressedSymbols", List.of("BTC-USDT"),
                        "forceLoadShedding", true,
                        "pauseExchange", false)));

        DqAutonomyMonitorService service = service(incidentMonitorService, restTemplate);

        DqAutonomyMonitorService.DqAutonomySnapshot snapshot = service.evaluate();

        assertFalse(snapshot.ready());
        assertEquals("FAIL", snapshot.status());
        assertTrue(snapshot.reasons().contains("suppressedSymbolStillActive=BTC-USDT"));
        assertEquals(List.of("BTC-USDT", "ETH-USDT"), snapshot.observedActiveSymbols());
    }

    @Test
    void evaluateShouldPassWhenNoRemediationIsActiveAndCollectorIsIdle() {
        DqIncidentMonitorService incidentMonitorService = mock(DqIncidentMonitorService.class);
        RestTemplate restTemplate = mock(RestTemplate.class);
        when(incidentMonitorService.getCurrentRemediationPlan()).thenReturn(plan(
                "NONE",
                "NONE",
                "",
                List.of(),
                false,
                false));
        stubCollectorStatus(restTemplate, Map.of(
                "collectorRole", "LEADER",
                "dqRemediation", Map.of(
                        "active", false,
                        "action", "NONE",
                        "exchange", "")));

        DqAutonomyMonitorService service = service(incidentMonitorService, restTemplate);

        DqAutonomyMonitorService.DqAutonomySnapshot snapshot = service.evaluate();

        assertTrue(snapshot.ready());
        assertFalse(snapshot.remediationActive());
        assertTrue(snapshot.collectorCommandObserved());
    }

    private DqAutonomyMonitorService service(
            DqIncidentMonitorService incidentMonitorService,
            RestTemplate restTemplate) {
        DqAutonomyMonitorService service = new DqAutonomyMonitorService(incidentMonitorService, restTemplate);
        ReflectionTestUtils.setField(service, "collectorStatusUrl", "http://collector/status");
        return service;
    }

    private void stubCollectorStatus(RestTemplate restTemplate, Map<String, Object> body) {
        when(restTemplate.exchange(
                eq("http://collector/status"),
                eq(HttpMethod.GET),
                isNull(),
                anyCollectorStatusType())).thenReturn(ResponseEntity.ok(body));
    }

    private ParameterizedTypeReference<Map<String, Object>> anyCollectorStatusType() {
        return any();
    }

    private DqIncidentMonitorService.DqRemediationPlan plan(
            String action,
            String scope,
            String exchange,
            List<String> suppressedSymbols,
            boolean forceLoadShedding,
            boolean pauseExchange) {
        return new DqIncidentMonitorService.DqRemediationPlan(
                !"NONE".equals(action),
                action,
                scope,
                "ALERT",
                exchange,
                suppressedSymbols,
                forceLoadShedding,
                pauseExchange,
                "dqIncident=ALERT,exchange=" + exchange,
                "quarantineBurst=23/20",
                23L,
                "INVALID_PRICE",
                300_000L,
                1_776_420_000_000L,
                1_776_420_300_000L,
                List.of(),
                DqIncidentMonitorService.RemediationOrigin.AUTOMATIC);
    }
}
