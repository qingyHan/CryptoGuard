package com.crypto.api.service;

import com.crypto.api.testsupport.DqMeasureFixtures;
import com.crypto.common.control.DqRemediationControl;
import com.crypto.common.control.DqRemediationMeasure;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DqAutonomyMonitorServiceTest {
    private static final long ISSUED_AT = System.currentTimeMillis() - 1_000L;
    private static final long DEADLINE = ISSUED_AT + 600_000L;

    @Test
    void anAppliedOldControlCannotConfirmANewManualIntentOrItsRelease() {
        var automatic = plan("BINANCE", List.of("BTC-USDT"), true, false);
        var manual = new DqIncidentMonitorService.DqManualOverrideSnapshot(true, "REDUCE_LOAD_AND_SUPPRESS_SYMBOLS",
                "SYMBOL", "BINANCE", List.of("BTC-USDT"), true, false, "ops", "synthetic", "CASE-1", ISSUED_AT, DEADLINE);
        var status = Map.<String, Object>of("dqRemediation", automatic.control().toMap(),
                "loadSheddingActive", true, "activeBinanceSymbols", List.of("ETH-USDT"));
        assertTrue(evaluate(automatic, manual, status).reasons().contains("manualIntentMismatch"));
        var owned = new DqIncidentMonitorService.DqRemediationPlan(automatic.control(), automatic.incidentReason(),
                automatic.recentQuarantinedEvents(), automatic.topReasonCode(), automatic.impactedSymbols(),
                DqIncidentMonitorService.RemediationOrigin.MANUAL, automatic.evidence());
        assertTrue(evaluate(owned, manual, status).ready());
        assertTrue(evaluate(owned, DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("released"), status)
                .reasons().contains("manualIntentMismatch"));
        var changed = new DqIncidentMonitorService.DqManualOverrideSnapshot(true, "REDUCE_LOAD_AND_SUPPRESS_SYMBOLS",
                "SYMBOL", "BINANCE", List.of("SOL-USDT"), true, false, "ops", "synthetic", "CASE-2", ISSUED_AT, DEADLINE);
        assertTrue(evaluate(owned, changed, status).reasons().contains("manualIntentMismatch"));
    }

    @Test
    void evaluateShouldPassWhenCollectorPausedImpactedExchange() {
        var plan = plan("BYBIT", List.of("BTC-USDT", "ETH-USDT"), true, true);
        var result = evaluate(plan, Map.of("collectorRole", "LEADER", "loadSheddingActive", true,
                "activeBybitSymbols", List.of(), "dqRemediation", plan.control().toMap()));
        assertTrue(result.ready());
        assertEquals("PASS", result.status());
        assertTrue(result.collectorCompliant());
        assertTrue(result.observedActiveSymbols().isEmpty());
        assertEquals("", result.expectedExchange());
        assertEquals(plan.measures(), result.observedDqRemediation().get("measures"));
        assertEquals(DEADLINE, result.observedDqRemediation().get("expireAt"));
        assertEquals(ISSUED_AT, result.observedDqRemediation().get("updatedAt"));
        assertEquals(ISSUED_AT, result.observedDqRemediation().get("evaluatedAt"));
    }

    @Test
    void evaluateShouldFailWhenSuppressedSymbolIsStillActive() {
        var plan = plan("BINANCE", List.of("BTC-USDT"), true, false);
        var result = evaluate(plan, Map.of("loadSheddingActive", true,
                "activeBinanceSymbols", List.of("btcusdt", "ethusdt"), "dqRemediation", plan.control().toMap()));
        assertFalse(result.ready());
        assertEquals("FAIL", result.status());
        assertTrue(result.reasons().contains("suppressedSymbolStillActive=BTC-USDT,exchange=BINANCE"));
        assertEquals(List.of("BTC-USDT", "ETH-USDT"), result.observedActiveSymbols());
    }

    @Test
    void evaluateShouldPassWhenNoRemediationIsActiveAndCollectorIsIdle() {
        var plan = plan("", List.of(), false, false);
        var result = evaluate(plan, Map.of("dqRemediation", plan.control().toMap()));
        assertTrue(result.ready());
        assertFalse(result.remediationActive());
        assertTrue(result.collectorCommandObserved());
    }

    @Test
    void matchingDisplayFieldsCannotConcealADifferentMeasureDeadline() {
        var plan = plan("OKX", List.of("BTC-USDT"), false, false);
        var observedMeasure = new DqRemediationMeasure(DqRemediationMeasure.Kind.SUPPRESS_SYMBOLS, "OKX",
                List.of("BTC-USDT"), ISSUED_AT, DEADLINE + 60_000L);
        var observed = new DqRemediationControl(2, List.of(observedMeasure), "same-display", "WATCH",
                ISSUED_AT, ISSUED_AT, observedMeasure.expireAt()).toMap();
        var result = evaluate(plan, Map.of("dqRemediation", observed, "activeOkxSymbols", List.of("ETH-USDT")));
        assertFalse(result.ready());
        assertTrue(result.reasons().contains("measureMismatch"));
    }

    @Test
    void globalSuppressionChecksAllSourcesAndMissingSourceEvidenceCannotPass() {
        var plan = plan("", List.of("BTC-USDT"), false, false);
        var body = new LinkedHashMap<String, Object>();
        body.put("dqRemediation", plan.control().toMap());
        body.put("activeOkxSymbols", List.of("ETH-USDT"));
        body.put("activeBinanceSymbols", List.of("ethusdt"));
        var missing = evaluate(plan, body);
        assertFalse(missing.ready());
        assertTrue(missing.reasons().contains("activeSymbolsUnavailable exchange=BYBIT"));
        body.put("activeBybitSymbols", List.of("BTC-USDT"));
        assertTrue(evaluate(plan, body).reasons().contains("suppressedSymbolStillActive=BTC-USDT,exchange=BYBIT"));
        body.put("activeBybitSymbols", List.of("ETH-USDT"));
        assertTrue(evaluate(plan, body).ready());
    }

    @Test
    void incompleteObservedRecordsAndFailedReadsDoNotPassAsSuccessfulExecution() {
        var plan = plan("", List.of(), false, false);
        var incomplete = evaluate(plan, Map.of("dqRemediation", Map.of("active", false)));
        assertFalse(incomplete.ready());
        assertTrue(incomplete.reasons().contains("invalidObservedControl"));
        var unavailable = plan.control().toMap();
        unavailable.put("readStatus", "UNAVAILABLE");
        assertTrue(evaluate(plan, Map.of("dqRemediation", unavailable)).reasons().contains("collectorControlReadUnavailable"));
    }

    @Test
    void onlyValidatedObservedTimesArePublishedIncludingAnExplicitInactiveZero() {
        var plan = plan("", List.of(), false, false);
        var inactive = new DqRemediationControl(2, List.of(), "inactive", "PASS", 0L, ISSUED_AT, 0L).toMap();
        var valid = evaluate(plan, Map.of("dqRemediation", inactive));
        assertTrue(valid.ready());
        assertEquals(0L, valid.observedDqRemediation().get("expireAt"));
        assertEquals(0L, valid.observedDqRemediation().get("updatedAt"));

        var missingTime = new LinkedHashMap<>(inactive);
        missingTime.remove("expireAt");
        var invalidTime = new LinkedHashMap<>(inactive);
        invalidTime.put("updatedAt", "0");
        var futureTime = new LinkedHashMap<>(inactive);
        futureTime.put("evaluatedAt", DEADLINE);
        for (var command : List.of(missingTime, invalidTime, futureTime)) {
            var invalid = evaluate(plan, Map.of("dqRemediation", command));
            assertFalse(invalid.ready());
            assertTrue(invalid.reasons().contains("invalidObservedControl"));
            for (String field : List.of("updatedAt", "evaluatedAt", "expireAt")) {
                assertTrue(invalid.observedDqRemediation().containsKey(field));
                assertNull(invalid.observedDqRemediation().get(field));
            }
        }
    }

    @Test
    void releasedOrReducedRestrictionsCannotPassWhenTheSubscriptionChangeRolledBack() {
        for (List<String> symbols : List.of(List.<String>of(), List.of("BTC-USDT"))) {
            var expected = plan("BINANCE", symbols, false, false);
            var result = evaluate(expected, Map.of("dqRemediation", expected.control().toMap(),
                    "activeBinanceSymbols", List.of("solusdt"), "loadProfileApply", Map.of(
                            "outcome", "rolled_back", "runtimeConsistent", true, "desiredApplied", false,
                            "originalFailureStage", "target_switch", "rollbackFailureStage", "", "observedAt", System.currentTimeMillis())));
            assertFalse(result.ready());
            assertTrue(result.reasons().contains("collectorDesiredProfileNotApplied"));
        }
    }

    @Test
    void expiredObservedMeasuresStillNeedActualRestorationRatherThanOnlyTimeProjection() {
        long now = System.currentTimeMillis();
        var expired = new DqRemediationControl(2, List.of(new DqRemediationMeasure(
                DqRemediationMeasure.Kind.SUPPRESS_SYMBOLS, "BINANCE", List.of("BTC-USDT"), now - 60_000L, now - 1L)),
                "previous containment", "WATCH", now - 60_000L, now - 60_000L, now - 1L);
        var result = evaluate(plan("", List.of(), false, false), Map.of("dqRemediation", expired.toMap(),
                "activeBinanceSymbols", List.of("ethusdt")));
        assertFalse(result.ready());
        assertTrue(result.reasons().contains("measureMismatch"));
    }

    @Test
    void stoppedCollectorCannotConfirmExecutionUsingAnOldSuccessfulReceipt() {
        var expected = plan("", List.of(), false, false);
        var result = evaluate(expected, Map.of("dqRemediation", expected.control().toMap(), "collectorRuntimeActive", false));
        assertFalse(result.ready());
        assertTrue(result.reasons().contains("collectorRuntimeNotActive"));
    }

    @Test
    void aCrossRuntimeObservationCannotPassEvenWithMatchingMeasuresAndASuccessfulOldReceipt() {
        var expected = plan("", List.of(), false, false);
        var result = evaluate(expected, Map.of("dqRemediation", expected.control().toMap(),
                "collectorRuntimeActive", true, "loadProfileObservationCurrent", false));
        assertFalse(result.ready());
        assertTrue(result.reasons().contains("collectorExecutionObservationUnavailable"));
    }

    private DqAutonomyMonitorService.DqAutonomySnapshot evaluate(DqIncidentMonitorService.DqRemediationPlan plan,
            Map<String, Object> body) {
        return evaluate(plan, DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("not-configured"), body);
    }

    private DqAutonomyMonitorService.DqAutonomySnapshot evaluate(DqIncidentMonitorService.DqRemediationPlan plan,
            DqIncidentMonitorService.DqManualOverrideSnapshot manual, Map<String, Object> body) {
        Map<String, Object> status = new LinkedHashMap<>(body);
        status.putIfAbsent("collectorRuntimeActive", true);
        status.putIfAbsent("loadProfileObservationCurrent", true);
        if (!status.containsKey("loadProfileApply")) status.put("loadProfileApply", Map.of(
                "outcome", "applied", "runtimeConsistent", true, "desiredApplied", true,
                "originalFailureStage", "", "rollbackFailureStage", "", "observedAt", System.currentTimeMillis()));
        if (status.get("dqRemediation") instanceof Map<?, ?> raw) {
            Map<String, Object> command = new LinkedHashMap<>();
            raw.forEach((key, value) -> command.put(String.valueOf(key), value));
            command.putIfAbsent("readStatus", "CURRENT");
            status.put("dqRemediation", command);
        }
        var monitor = mock(DqIncidentMonitorService.class);
        var http = mock(RestTemplate.class);
        when(monitor.getCurrentRemediationPlan()).thenReturn(plan);
        when(monitor.getCurrentManualOverride()).thenReturn(manual);
        when(http.exchange(eq("http://collector/status"), eq(org.springframework.http.HttpMethod.GET),
                isNull(), org.mockito.ArgumentMatchers.<org.springframework.core.ParameterizedTypeReference<Map<String, Object>>>any()))
                .thenReturn(ResponseEntity.ok(status));
        var service = new DqAutonomyMonitorService(monitor, http);
        ReflectionTestUtils.setField(service, "collectorStatusUrl", "http://collector/status");
        return service.evaluate();
    }

    private static DqIncidentMonitorService.DqRemediationPlan plan(String exchange, List<String> symbols,
            boolean reduceLoad, boolean pause) {
        return new DqIncidentMonitorService.DqRemediationPlan(new DqRemediationControl(2,
                DqMeasureFixtures.measures(exchange, symbols, reduceLoad, pause, ISSUED_AT, DEADLINE),
                "containment", "ALERT", ISSUED_AT, ISSUED_AT, DEADLINE), "quarantine burst", 23L,
                "INVALID_PRICE", List.of(), DqIncidentMonitorService.RemediationOrigin.AUTOMATIC,
                new DqRemediationEvidence(DqRemediationEvidence.Pressure.ACTIVE,
                        DqRemediationEvidence.Targets.NOT_REQUIRED, exchange));
    }
}
