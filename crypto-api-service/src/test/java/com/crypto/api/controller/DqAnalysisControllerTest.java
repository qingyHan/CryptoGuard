package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.service.DqAnalysisService;
import com.crypto.api.service.DqIncidentMonitorService;
import com.crypto.api.service.DqRemediationEvidence;
import com.crypto.api.testsupport.DqMeasureFixtures;
import com.crypto.common.control.DqRemediationControl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DqAnalysisControllerTest {

    @Test
    void qualityReportIncludesMeasuredZeroAndLeavesMissingAveragesUnknown() {
        ClickHouseRepository repository = mock(ClickHouseRepository.class);
        when(repository.queryDqMetrics(120)).thenReturn(List.of(
                Map.of("avg_score", 0, "missing_rate", 0, "coverage", 0),
                Map.of("avg_score", "1", "outlier_rate", Double.NaN),
                Map.of("avg_score", "invalid", "missing_rate", Double.POSITIVE_INFINITY)));
        DqAnalysisController controller = new DqAnalysisController(
                new DqAnalysisService(repository, mock(DqIncidentMonitorService.class)));

        Map<String, Object> report = controller.qualityReport(120).getData();

        assertEquals(0.5d, report.get("avgDqScore"));
        assertEquals(0.0d, report.get("avgMissingRate"));
        assertEquals(0.0d, report.get("avgCoverage"));
        assertNull(report.get("avgOutlierRate"));
        assertNull(report.get("avgSourceCoverage"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_OPS", "ROLE_ADMIN"})
    @SuppressWarnings("unchecked")
    void qualityReportRestrictsOperatorDetails(String operatorRole) {
        DqIncidentMonitorService dqIncidentMonitorService = mock(DqIncidentMonitorService.class);
        when(dqIncidentMonitorService.getCurrentAcknowledgement()).thenReturn(new DqIncidentMonitorService.DqIncidentAcknowledgement(
                true, "ops-ben", "acked", "INC-42", "ALERT", "degraded", 1L, 2L));
        when(dqIncidentMonitorService.getRecentManualOverrideAudits(10)).thenReturn(List.of(Map.of(
                "changeType", "ACTIVATED", "operator", "ops-amy", "next", Map.of("note", "n", "ticketId", "INC-1"))));
        when(dqIncidentMonitorService.getRecentRemediationAudits(10)).thenReturn(List.of(Map.of(
                "changeType", "UPDATED", "manualOverrideOperator", "ops-amy",
                "manualOverrideNote", "manual containment", "manualOverrideTicketId", "INC-42")));
        DqAnalysisController controller = new DqAnalysisController(
                new DqAnalysisService(mock(ClickHouseRepository.class), dqIncidentMonitorService));

        try {
            signIn("ROLE_USER");
            Map<String, Object> asUser = controller.qualityReport(120).getData();
            assertNotNull(asUser);
            Map<String, Object> ack = (Map<String, Object>) asUser.get("acknowledgement");
            assertEquals("ALERT", ack.get("incidentStatus"));
            assertFalse(ack.containsKey("operator"));
            assertFalse(ack.containsKey("note"));
            assertFalse(ack.containsKey("ticketId"));
            Map<String, Object> audit = ((List<Map<String, Object>>) asUser.get("manualOverrideHistory")).get(0);
            assertFalse(audit.containsKey("operator"));
            assertFalse(((Map<String, Object>) audit.get("next")).containsKey("ticketId"));
            Map<String, Object> remediation = ((List<Map<String, Object>>) asUser.get("remediationHistory")).getFirst();
            assertFalse(remediation.containsKey("manualOverrideOperator"));
            assertFalse(remediation.containsKey("manualOverrideNote"));
            assertFalse(remediation.containsKey("manualOverrideTicketId"));

            signIn(operatorRole);
            Map<String, Object> asOps = controller.qualityReport(120).getData();
            assertNotNull(asOps);
            assertInstanceOf(DqIncidentMonitorService.DqIncidentAcknowledgement.class, asOps.get("acknowledgement"));
            assertEquals("ops-ben", ((DqIncidentMonitorService.DqIncidentAcknowledgement) asOps.get("acknowledgement")).operator());
            Map<String, Object> opsRemediation = ((List<Map<String, Object>>) asOps.get("remediationHistory")).getFirst();
            assertEquals("ops-amy", opsRemediation.get("manualOverrideOperator"));
            assertEquals("manual containment", opsRemediation.get("manualOverrideNote"));
            assertEquals("INC-42", opsRemediation.get("manualOverrideTicketId"));
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    void qualityReportShouldExposeAveragesAndLatestSnapshots() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        DqIncidentMonitorService dqIncidentMonitorService = mock(DqIncidentMonitorService.class);
        DqAnalysisController controller = new DqAnalysisController(
                new DqAnalysisService(clickHouseRepository, dqIncidentMonitorService));
        when(dqIncidentMonitorService.getCurrentSnapshot()).thenReturn(new DqIncidentMonitorService.DqIncidentSnapshot(
                "WATCH", true, "MEDIUM", "quarantineWarning=7/5", 15, 5L, 20L, 7L,
                2L, 1L, null, 0.42d, 0.12d, "DEGRADED", 0.76d, 0.666d, 9, 1, 10,
                "LOW_DQ_SCORE", 5L, "OKX", 4L, List.of(), List.of(), List.of("quarantineWarning=7/5"),
                1_713_600_000_000L));
        when(dqIncidentMonitorService.getCurrentManualOverride()).thenReturn(
                DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("auto-only"));
        when(dqIncidentMonitorService.getRecentManualOverrideAudits(10)).thenReturn(List.of());
        when(dqIncidentMonitorService.getCurrentAcknowledgement()).thenReturn(
                DqIncidentMonitorService.DqIncidentAcknowledgement.inactive("pending-ack"));
        when(dqIncidentMonitorService.getRecentAcknowledgementAudits(10)).thenReturn(List.of());
        when(dqIncidentMonitorService.getRecentRemediationAudits(10)).thenReturn(List.of());
        when(dqIncidentMonitorService.getCurrentRemediationPlan()).thenReturn(new DqIncidentMonitorService.DqRemediationPlan(
                new DqRemediationControl(DqRemediationControl.PROTOCOL_VERSION,
                DqMeasureFixtures.measures("OKX", List.of("BTC-USDT"), false, false, 1_713_600_000_000L, 1_713_600_300_000L), "dqIncident=WATCH,exchange=OKX", "WATCH", 1_713_600_000_000L, 1_713_600_000_000L, 1_713_600_300_000L),
                "quarantineWarning=7/5", 7L, "LOW_DQ_SCORE", List.of(), DqIncidentMonitorService.RemediationOrigin.AUTOMATIC,
                new DqRemediationEvidence(DqRemediationEvidence.Pressure.ACTIVE,
                        DqRemediationEvidence.Targets.NOT_REQUIRED, "OKX")));

        when(clickHouseRepository.queryDqMetrics(120)).thenReturn(List.of(
                Map.of(
                        "ts", "2026-04-20 12:00:00",
                        "avg_score", 0.97d,
                        "missing_rate", 0.01d,
                        "outlier_rate", 0.02d,
                        "coverage", 0.99d)));
        when(clickHouseRepository.querySourceHealthMetrics(120)).thenReturn(List.of(
                Map.of(
                        "ts", "2026-04-20 12:00:00",
                        "global_coverage", 0.92d,
                        "healthy_symbols", 9,
                        "degraded_symbols", 1,
                        "active_symbols", 10,
                        "status", "HEALTHY")));
        when(clickHouseRepository.queryDqQuarantineSummary(24)).thenReturn(Map.of(
                "total_quarantined", 12L,
                "quarantined_last_24h", 4L,
                "affected_symbols", 2L,
                "latest_quarantined_at", "2026-04-20 11:58:00"));
        when(clickHouseRepository.queryDqQuarantineReasonSummary(24, 5)).thenReturn(List.of(
                Map.of("reason_code", "LOW_DQ_SCORE", "rejected_count", 3L)));

        ApiResponse<Map<String, Object>> response = controller.qualityReport(120);

        assertEquals(200, response.getCode());
        Map<String, Object> data = response.getData();
        assertNotNull(data);
        assertEquals(0.97d, (Double) data.get("avgDqScore"));
        assertEquals(0.01d, (Double) data.get("avgMissingRate"));
        assertEquals(0.02d, (Double) data.get("avgOutlierRate"));
        assertEquals(0.99d, (Double) data.get("avgCoverage"));
        assertEquals(0.92d, (Double) data.get("avgSourceCoverage"));

        Object latestSourceHealth = data.get("latestSourceHealth");
        assertInstanceOf(Map.class, latestSourceHealth);
        Map<?, ?> latestSourceMap = (Map<?, ?>) latestSourceHealth;
        assertEquals(1, ((Number) latestSourceMap.get("degraded_symbols")).intValue());
        assertEquals(10, ((Number) latestSourceMap.get("active_symbols")).intValue());
        assertInstanceOf(Map.class, data.get("quarantineSummary"));
        assertInstanceOf(List.class, data.get("quarantineReasons"));
        assertInstanceOf(DqIncidentMonitorService.DqIncidentSnapshot.class, data.get("incident"));
        assertInstanceOf(DqIncidentMonitorService.DqRemediationPlan.class, data.get("remediation"));
        assertInstanceOf(List.class, data.get("remediationHistory"));
    }

    @Test
    void dqQuarantineShouldExposeItemsAndTopReasons() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        DqIncidentMonitorService dqIncidentMonitorService = mock(DqIncidentMonitorService.class);
        DqAnalysisController controller = new DqAnalysisController(
                new DqAnalysisService(clickHouseRepository, dqIncidentMonitorService));
        when(dqIncidentMonitorService.getCurrentSnapshot()).thenReturn(new DqIncidentMonitorService.DqIncidentSnapshot(
                "ALERT", true, "HIGH", "quarantineBurst=9/8", 15, 5L, 8L, 9L,
                2L, 2L, null, 0.31d, 0.11d, "DEGRADED", 0.72d, 0.666d, 8, 2, 10,
                "LOW_DQ_SCORE", 5L, "OKX", 6L, List.of(), List.of(), List.of("quarantineBurst=9/8"),
                1_713_600_100_000L));
        when(dqIncidentMonitorService.getCurrentManualOverride()).thenReturn(
                new DqIncidentMonitorService.DqManualOverrideSnapshot(
                        true, "PAUSE_EXCHANGE_AND_REDUCE_LOAD", "EXCHANGE", "OKX", List.of("BTC-USDT"),
                        true, true, "ops-amy", "manual containment", "INC-42", 1_713_600_100_000L, 1_713_600_400_000L));
        when(dqIncidentMonitorService.getRecentManualOverrideAudits(10)).thenReturn(List.of(
                Map.of("changeType", "MANUAL_APPLIED", "operator", "ops-amy")));
        when(dqIncidentMonitorService.getCurrentAcknowledgement()).thenReturn(
                new DqIncidentMonitorService.DqIncidentAcknowledgement(
                        true, "ops-bob", "triaged", "INC-43", "ALERT", "quarantineBurst=9/8",
                        1_713_600_100_000L, 1_713_600_400_000L));
        when(dqIncidentMonitorService.getRecentAcknowledgementAudits(10)).thenReturn(List.of(
                Map.of("changeType", "ACKNOWLEDGED", "operator", "ops-bob")));
        when(dqIncidentMonitorService.getRecentRemediationAudits(10)).thenReturn(List.of(
                Map.of("changeType", "ACTIVATED", "action", "REDUCE_LOAD_AND_SUPPRESS_SYMBOLS")));
        when(dqIncidentMonitorService.getCurrentRemediationPlan()).thenReturn(new DqIncidentMonitorService.DqRemediationPlan(
                new DqRemediationControl(DqRemediationControl.PROTOCOL_VERSION,
                DqMeasureFixtures.measures("OKX", List.of("BTC-USDT"), true, false, 1_713_600_100_000L, 1_713_600_400_000L), "dqIncident=ALERT,exchange=OKX", "ALERT", 1_713_600_100_000L, 1_713_600_100_000L, 1_713_600_400_000L),
                "quarantineBurst=9/8", 9L, "LOW_DQ_SCORE", List.of(), DqIncidentMonitorService.RemediationOrigin.AUTOMATIC,
                new DqRemediationEvidence(DqRemediationEvidence.Pressure.ACTIVE,
                        DqRemediationEvidence.Targets.NOT_REQUIRED, "OKX")));

        when(clickHouseRepository.queryDqQuarantineEvents("BTC-USDT", "OKX", "LOW_DQ_SCORE", 120)).thenReturn(List.of(
                Map.of("std_symbol", "BTC-USDT", "reason_code", "LOW_DQ_SCORE", "exchange", "OKX")));
        when(clickHouseRepository.queryDqQuarantineSummary(24)).thenReturn(Map.of("quarantined_last_24h", 7L));
        when(clickHouseRepository.queryDqQuarantineReasonSummary(24, 5)).thenReturn(List.of(
                Map.of("reason_code", "LOW_DQ_SCORE", "rejected_count", 5L)));

        ApiResponse<Map<String, Object>> response = controller.quarantine("BTC-USDT", "OKX", "LOW_DQ_SCORE", 120);

        assertEquals(200, response.getCode());
        Map<String, Object> data = response.getData();
        assertNotNull(data);
        assertEquals("BTC-USDT", data.get("symbol"));
        assertEquals("OKX", data.get("exchange"));
        assertEquals("LOW_DQ_SCORE", data.get("reasonCode"));
        assertInstanceOf(List.class, data.get("items"));
        assertInstanceOf(Map.class, data.get("summary"));
        assertInstanceOf(List.class, data.get("topReasons"));
        assertInstanceOf(DqIncidentMonitorService.DqIncidentSnapshot.class, data.get("incident"));
        assertInstanceOf(DqIncidentMonitorService.DqRemediationPlan.class, data.get("remediation"));
        assertInstanceOf(List.class, data.get("remediationHistory"));
    }

    @Test
    void emptyQualityReportDoesNotInventMeasuredZero() {
        DqAnalysisController controller = new DqAnalysisController(new DqAnalysisService(
                mock(ClickHouseRepository.class), mock(DqIncidentMonitorService.class)));

        Map<String, Object> report = controller.qualityReport(120).getData();

        for (String field : List.of("avgDqScore", "avgMissingRate", "avgCoverage", "avgOutlierRate", "avgSourceCoverage")) {
            assertNull(report.get(field), field);
        }
        assertEquals(List.of(), report.get("dqTrend"));
        assertEquals(List.of(), report.get("sourceTrend"));
    }

    private static void signIn(String role) {
        com.crypto.api.security.AuthContext context = com.crypto.api.security.AuthContext.builder()
                .userId(2001L).tenantId(1L).username("tester").roles(List.of(role)).build();
        org.springframework.security.authentication.UsernamePasswordAuthenticationToken authentication =
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("tester", "N/A",
                        List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority(role)));
        authentication.setDetails(context);
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(authentication);
    }
}
