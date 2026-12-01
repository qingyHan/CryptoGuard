package com.crypto.api.service;

import com.crypto.common.control.DqRemediationControl;
import com.crypto.api.testsupport.DqMeasureFixtures;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DqIncidentGapReportPayloadsTest {

    @Test
    void gapReportShouldPreserveReplayScopeAndAutoSuppressionEvidence() {
        long now = 1_700_000_000_000L;
        DqIncidentMonitorService.DqIncidentSnapshot snapshot = incidentSnapshot(now);
        DqIncidentMonitorService.DqRemediationPlan plan = remediationPlan(now);

        Map<String, Object> gapReport = DqIncidentGapReportPayloads.gapReport(snapshot, plan, now + 5_000L);
        Map<String, Object> suppression = DqIncidentGapReportPayloads.autoSuppressionState(
                snapshot,
                plan,
                true,
                0.35d,
                120_000L);

        assertEquals("ALERT", gapReport.get("status"));
        assertEquals(15, gapReport.get("windowMinutes"));
        assertEquals(23L, gapReport.get("recentQuarantinedEvents"));
        assertEquals(2L, gapReport.get("affectedSymbols"));
        assertEquals(1L, gapReport.get("affectedSources"));
        assertEquals("OKX", gapReport.get("topExchange"));
        assertEquals("LOW_DQ_SCORE", gapReport.get("topReasonCode"));
        assertEquals(Instant.ofEpochMilli(now - 30_000L), gapReport.get("latestQuarantinedAt"));
        assertEquals(plan.impactedSymbols(), gapReport.get("impactedSymbols"));
        assertEquals(List.of("BTC-USDT", "ETH-USDT"), gapReport.get("suppressedSymbols"));
        assertEquals(true, gapReport.get("replayRecommended"));
        assertEquals(now + 5_000L, gapReport.get("generatedAt"));

        Map<String, Object> replayScope = nested(gapReport, "recommendedReplayScope");
        assertEquals("OKX", replayScope.get("exchange"));
        assertEquals(List.of("BTC-USDT", "ETH-USDT"), replayScope.get("symbols"));
        assertEquals(15, replayScope.get("windowMinutes"));
        assertEquals("LOW_DQ_SCORE", replayScope.get("reasonCode"));

        assertEquals(true, suppression.get("enabled"));
        assertEquals(true, suppression.get("active"));
        assertEquals(true, suppression.get("scoreTriggered"));
        assertEquals(0.35d, suppression.get("scoreThreshold"));
        assertEquals(0.08d, suppression.get("minRejectedDqScore"));
        assertEquals(120_000L, suppression.get("cooldownMs"));
        assertEquals(now + 300_000L, suppression.get("expireAt"));
    }

    @Test
    void emptyGapReportShouldUseSafeDefaults() {
        Map<String, Object> gapReport = DqIncidentGapReportPayloads.gapReport(null, null, 123L);
        Map<String, Object> suppression = DqIncidentGapReportPayloads.autoSuppressionState(
                null,
                null,
                false,
                0d,
                1L);

        assertEquals("UNKNOWN", gapReport.get("status"));
        assertEquals(0, gapReport.get("windowMinutes"));
        assertEquals(false, gapReport.get("replayRecommended"));
        assertEquals(123L, gapReport.get("generatedAt"));
        assertEquals("", nested(gapReport, "recommendedReplayScope").get("exchange"));
        assertEquals(List.of(), nested(gapReport, "recommendedReplayScope").get("symbols"));

        assertEquals(false, suppression.get("enabled"));
        assertEquals(false, suppression.get("active"));
        assertEquals(false, suppression.get("scoreTriggered"));
        assertEquals(0.01d, suppression.get("scoreThreshold"));
        assertEquals(60_000L, suppression.get("cooldownMs"));
        assertEquals(0L, suppression.get("expireAt"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> nested(Map<String, Object> payload, String key) {
        return (Map<String, Object>) payload.get(key);
    }

    private DqIncidentMonitorService.DqIncidentSnapshot incidentSnapshot(long now) {
        return new DqIncidentMonitorService.DqIncidentSnapshot(
                "ALERT",
                true,
                "P2",
                "source degraded",
                15,
                5L,
                20L,
                23L,
                2L,
                1L,
                Instant.ofEpochMilli(now - 30_000L),
                0.31d,
                0.08d,
                "DEGRADED",
                0.74d,
                0.80d,
                9,
                1,
                10,
                "LOW_DQ_SCORE",
                9L,
                "OKX",
                9L,
                List.of(Map.of("reason_code", "LOW_DQ_SCORE", "rejected_count", 9L)),
                List.of(Map.of("exchange", "OKX", "rejected_count", 9L)),
                List.of("source degraded"),
                now,
                "MITIGATING",
                "phase=MITIGATING,status=ALERT,source degraded",
                now,
                true);
    }

    private DqIncidentMonitorService.DqRemediationPlan remediationPlan(long now) {
        return new DqIncidentMonitorService.DqRemediationPlan(
                new DqRemediationControl(DqRemediationControl.PROTOCOL_VERSION,
                DqMeasureFixtures.measures("OKX", List.of("BTC-USDT", "ETH-USDT"), true, false, now, now + 300_000L), "low score quarantine", "ALERT", now, now, now + 300_000L),
                "source degraded", 9L, "LOW_DQ_SCORE", List.of(Map.of("std_symbol", "BTC-USDT", "rejected_count", 9L)), DqIncidentMonitorService.RemediationOrigin.AUTOMATIC,
                new DqRemediationEvidence(DqRemediationEvidence.Pressure.ACTIVE,
                        DqRemediationEvidence.Targets.NOT_REQUIRED, "OKX"));
    }
}
