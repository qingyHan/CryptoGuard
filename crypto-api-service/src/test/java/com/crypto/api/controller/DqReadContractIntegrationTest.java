package com.crypto.api.controller;

import com.crypto.api.config.GlobalExceptionHandler;
import com.crypto.api.port.outbound.RealtimeEventPublisher;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.service.DataFlowMonitorService;
import com.crypto.api.service.DqAnalysisService;
import com.crypto.api.service.DqAutonomyMonitorService;
import com.crypto.api.service.DqIncidentMonitorService;
import com.crypto.api.service.DqRemediationEvidence;
import com.crypto.api.service.LatencyMonitorService;
import com.crypto.api.service.ReleaseGateService;
import com.crypto.api.service.SourceHealthEvidenceService;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.control.DqRemediationControl;
import com.crypto.common.control.DqRemediationMeasure;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Duration;
import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Real DQ read services and HTTP error mapping; Redis/ClickHouse ports use synthetic facts. */
class DqReadContractIntegrationTest {

    private static final String REMEDIATION_KEY = "control:collector:dq:remediation:current";
    private static final String PRIVATE_DETAIL = "synthetic-private-audit-detail";

    @ParameterizedTest
    @ValueSource(strings = {"/api/analysis/quality-report", "/api/analysis/dq/quarantine"})
    void derivedGapUsesThePlanReturnedByThisRead(String path) throws Exception {
        var fixture = new Fixture();
        when(fixture.values.get(REMEDIATION_KEY)).thenReturn(plan("BTC-USDT"), plan("ETH-USDT"));

        fixture.http.perform(get(path))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.remediation.suppressedSymbols[0]").value("BTC-USDT"))
                .andExpect(jsonPath("$.data.gapReport.suppressedSymbols[0]").value("BTC-USDT"))
                .andExpect(jsonPath("$.data.gapReport.recommendedReplayScope.symbols[0]").value("BTC-USDT"));
        verify(fixture.values, times(1)).get(REMEDIATION_KEY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/analysis/quality-report", "/api/analysis/dq/quarantine",
            "/api/monitor/dq/remediation/history", "/api/monitor/dq/remediation/manual/history",
            "/api/monitor/dq/incident/ack/history", "/api/monitor/dq/incident/lifecycle/history"})
    void unavailableHistoryIsAnUnavailableResponse(String path) throws Exception {
        var fixture = new Fixture();
        when(fixture.lists.range(anyString(), anyLong(), anyLong()))
                .thenThrow(new DataAccessResourceFailureException(PRIVATE_DETAIL));

        fixture.http.perform(get(path))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(503))
                .andExpect(content().string(not(containsString(PRIVATE_DETAIL))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/analysis/quality-report", "/api/analysis/dq/quarantine"})
    void corruptHistoryCannotBeReportedAsSuccessfulEmptyData(String path) throws Exception {
        var fixture = new Fixture();
        when(fixture.lists.range(anyString(), anyLong(), anyLong()))
                .thenReturn(List.of("{\"" + PRIVATE_DETAIL + "\":"));

        fixture.http.perform(get(path))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(content().string(not(containsString(PRIVATE_DETAIL))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/analysis/quality-report", "/api/analysis/dq/quarantine"})
    void genuinelyEmptyHistoryRemainsSuccessful(String path) throws Exception {
        var fixture = new Fixture();

        fixture.http.perform(get(path))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.remediationHistory").isEmpty())
                .andExpect(jsonPath("$.data.manualOverrideHistory").isEmpty())
                .andExpect(jsonPath("$.data.acknowledgementHistory").isEmpty())
                .andExpect(jsonPath("$.data.lifecycleHistory").isEmpty());
    }

    private static String plan(String symbol) throws Exception {
        long now = System.currentTimeMillis();
        long expireAt = now + Duration.ofMinutes(10).toMillis();
        var measure = new DqRemediationMeasure(DqRemediationMeasure.Kind.SUPPRESS_SYMBOLS,
                "OKX", List.of(symbol), now, expireAt);
        var control = new DqRemediationControl(DqRemediationControl.PROTOCOL_VERSION,
                List.of(measure), "synthetic", "ALERT", now, now, expireAt);
        var plan = new DqIncidentMonitorService.DqRemediationPlan(control, "synthetic", 1L,
                "LOW_DQ_SCORE", List.of(), DqIncidentMonitorService.RemediationOrigin.AUTOMATIC,
                new DqRemediationEvidence(DqRemediationEvidence.Pressure.ACTIVE,
                        DqRemediationEvidence.Targets.OBSERVED, "OKX"));
        return new ObjectMapper().writeValueAsString(plan.toMap());
    }

    private static final class Fixture {
        final ValueOperations<String, String> values;
        final ListOperations<String, String> lists;
        final MockMvc http;

        @SuppressWarnings("unchecked")
        Fixture() {
            var redis = mock(StringRedisTemplate.class);
            values = mock(ValueOperations.class);
            lists = mock(ListOperations.class);
            when(redis.opsForValue()).thenReturn(values);
            when(redis.opsForList()).thenReturn(lists);
            when(lists.range(anyString(), anyLong(), anyLong())).thenReturn(List.of());
            var repository = mock(ClickHouseRepository.class);
            var incident = new DqIncidentMonitorService(repository, redis, mock(SourceHealthEvidenceService.class),
                    mock(RealtimeEventPublisher.class), mock(ScheduledJobCoordinator.class),
                    new SimpleMeterRegistry());
            var monitor = new MonitorController(redis, mock(DataFlowMonitorService.class), repository,
                    mock(LatencyMonitorService.class), mock(ReleaseGateService.class), incident,
                    mock(DqAutonomyMonitorService.class), mock(SourceHealthEvidenceService.class));
            var analysis = new DqAnalysisController(new DqAnalysisService(repository, incident));
            http = MockMvcBuilders.standaloneSetup(analysis, monitor)
                    .setControllerAdvice(new GlobalExceptionHandler()).build();
        }
    }
}
