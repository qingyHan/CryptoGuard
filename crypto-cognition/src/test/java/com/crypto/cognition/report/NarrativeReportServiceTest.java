package com.crypto.cognition.report;

import com.crypto.cognition.evidence.model.CaseReader;
import com.crypto.cognition.evidence.model.CaseReference;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;
import com.crypto.cognition.port.outbound.CognitionRequestBudget;
import com.crypto.cognition.port.outbound.NarrativeReportStore;
import com.crypto.cognition.why.WhyEngineService;
import com.crypto.cognition.why.model.WhyResponse;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;

import java.time.Duration;
import java.util.List;
import java.util.stream.IntStream;

import static com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder.Capability.REPORT_AGGREGATE;
import static com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder.ExecutionPath.DETERMINISTIC_FALLBACK;
import static com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder.ExecutionPath.SIDECAR;
import static com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder.Reason;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 报告只能对已确认的可见事实作结论；模型降级与存储/分析失败分别固定。 */
class NarrativeReportServiceTest {
    private final CaseReader reader = new CaseReader(3, 7, false);
    private final WhyEngineService why = mock(WhyEngineService.class);
    private final NarrativeReportStore store = mock(NarrativeReportStore.class);
    private final CognitionSidecarGateway gateway = mock(CognitionSidecarGateway.class);
    private final CognitionSidecarOutcomeRecorder outcomes = mock(CognitionSidecarOutcomeRecorder.class);
    private NarrativeReportService service;

    @BeforeEach
    void setUp() {
        service = new NarrativeReportService(why, store, new ObjectMapper(), gateway, outcomes);
    }

    @ParameterizedTest
    @EnumSource(NarrativeReportType.class)
    void aSuccessfulEmptyQueryIsScopedAndPersistedWithoutClaimingTheMarketIsCalm(NarrativeReportType type) {
        window(List.of(), false);
        var budget = CognitionRequestBudget.start(Duration.ofSeconds(5));
        var result = service.generateReport(type, reader, budget);
        assertEquals(reader, result.getReader());
        assertEquals(type, result.getReportType());
        assertEquals(Duration.ofDays(type == NarrativeReportType.DAILY ? 1 : 7), Duration.between(result.getWindowStart(), result.getWindowEnd()));
        assertEquals(0, result.getAlertCount());
        assertFalse(result.isTruncated());
        assertEquals(NarrativeReportResult.AggregationMode.EMPTY, result.getAggregationMode());
        assertTrue(result.getContent().contains("订阅账户可见"));
        assertTrue(result.getContent().contains("未查到 HIGH/CRITICAL"));
        assertFalse(result.getContent().contains("市场运行符合常态"));
        assertEquals("{\"CRITICAL\":0,\"HIGH\":0}", result.getSeverityDistributionJson());
        verify(store).save(result, budget);
        verifyNoInteractions(why, gateway, outcomes);
    }

    @Test
    void analysesRetainTheReaderAndFactVersionAcrossTheExecutorAndUseTheStructuredSidecarResult() {
        var first = event("first", "HIGH");
        var second = event("second", "CRITICAL");
        window(List.of(first, second), false);
        when(why.analyze(any())).thenAnswer(call -> analysis(call.getArgument(0, MarketEvent.class).getEventId()));
        when(gateway.isEnabled()).thenReturn(true);
        when(gateway.post(anyString(), any(), eq(NarrativeReportService.ReportAggregateResponseDto.class)))
                .thenReturn(new NarrativeReportService.ReportAggregateResponseDto(NarrativeReportResult.CONTRACT_VERSION,
                        "# 已确认的报告", "已确认的摘要", NarrativeReportResult.AggregationMode.SIDECAR));
        var report = service.generateReport(NarrativeReportType.DAILY, reader, CognitionRequestBudget.start(Duration.ofSeconds(5)));
        verify(why).analyze(first);
        verify(why).analyze(second);
        var request = ArgumentCaptor.forClass(NarrativeReportService.ReportAggregateRequestDto.class);
        verify(gateway).post(eq("/api/cognition/report/aggregate"), request.capture(), eq(NarrativeReportService.ReportAggregateResponseDto.class));
        assertEquals(NarrativeReportResult.CONTRACT_VERSION, request.getValue().contractVersion());
        assertEquals(report.getWindowStart(), request.getValue().windowStart());
        assertEquals(report.getWindowEnd(), request.getValue().windowEnd());
        assertEquals("{\"CRITICAL\":1,\"HIGH\":1}", request.getValue().severityDistributionJson());
        assertEquals(List.of("first", "second"), request.getValue().analyses().stream().map(WhyResponse::getCorrelationId).toList());
        assertEquals(NarrativeReportResult.AggregationMode.SIDECAR, report.getAggregationMode());
        verify(outcomes).record(REPORT_AGGREGATE, SIDECAR, Reason.NONE);
        verify(store).save(eq(report), any(CognitionRequestBudget.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"disabled", "call_failed", "invalid", "python_fallback"})
    void modelDegradationIsDisclosedPersistedAndMeasured(String mode) {
        window(List.of(event("event", "HIGH")), false);
        when(why.analyze(any())).thenReturn(analysis("event"));
        when(gateway.isEnabled()).thenReturn(!mode.equals("disabled"));
        if (mode.equals("call_failed")) when(gateway.post(anyString(), any(), eq(NarrativeReportService.ReportAggregateResponseDto.class)))
                .thenThrow(new IllegalStateException("synthetic sidecar failure"));
        if (mode.equals("python_fallback")) when(gateway.post(anyString(), any(), eq(NarrativeReportService.ReportAggregateResponseDto.class)))
                .thenReturn(new NarrativeReportService.ReportAggregateResponseDto(NarrativeReportResult.CONTRACT_VERSION,
                        "模型聚合不可用", "当前订阅范围的降级汇总", NarrativeReportResult.AggregationMode.DETERMINISTIC_FALLBACK));
        var result = service.generateReport(NarrativeReportType.WEEKLY, reader, CognitionRequestBudget.start(Duration.ofSeconds(5)));
        assertEquals(NarrativeReportResult.AggregationMode.DETERMINISTIC_FALLBACK, result.getAggregationMode());
        assertTrue(result.getContent().contains("模型聚合不可用"));
        Reason expected = switch (mode) { case "disabled" -> Reason.DISABLED; case "invalid" -> Reason.INVALID_RESPONSE; default -> Reason.CALL_FAILED; };
        verify(outcomes).record(REPORT_AGGREGATE, DETERMINISTIC_FALLBACK, expected);
        verify(store).save(eq(result), any(CognitionRequestBudget.class));
    }

    @Test
    void alertReadAndReportWriteFailuresPropagateWithoutSuccessfulResults() {
        when(store.readAlerts(any(), any(), any(), anyInt())).thenThrow(new DataAccessResourceFailureException("synthetic read failure"));
        assertThrows(DataAccessResourceFailureException.class, () -> service.generateReport(NarrativeReportType.DAILY, reader, CognitionRequestBudget.start(Duration.ofSeconds(5))));
        verify(store, never()).save(any(), any(CognitionRequestBudget.class));
        verifyNoInteractions(why, gateway);
        reset(store);
        window(List.of(), false);
        doThrow(new DataAccessResourceFailureException("synthetic save failure")).when(store).save(any(), any(CognitionRequestBudget.class));
        assertThrows(DataAccessResourceFailureException.class, () -> service.generateReport(NarrativeReportType.DAILY, reader, CognitionRequestBudget.start(Duration.ofSeconds(5))));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aFailedOrMissingAnalysisCannotBecomeAnEmptyAggregate(boolean throwsFailure) {
        window(List.of(event("event", "HIGH")), false);
        if (throwsFailure) when(why.analyze(any())).thenThrow(new IllegalStateException("synthetic analysis failure"));
        assertThrows(RuntimeException.class, () -> service.generateReport(NarrativeReportType.DAILY, reader, CognitionRequestBudget.start(Duration.ofSeconds(5))));
        verifyNoInteractions(gateway);
        verify(store, never()).save(any(), any(CognitionRequestBudget.class));
    }

    @Test
    void outOfScopeFactsAreRejectedBeforeAnalysis() {
        var wrongOwner = MarketEvent.builder().eventId("foreign").eventType(AlertType.PRICE_SPIKE.name()).severity("HIGH")
                .symbol("BTC-USDT").triggerTime(DateTimeUtil.nowUtc().minusMinutes(5))
                .caseReference(new CaseReference(3, "foreign", 2)).caseOwnerId(8L).caseReader(reader).build();
        window(List.of(wrongOwner), false);
        assertThrows(IllegalStateException.class, () -> service.generateReport(NarrativeReportType.DAILY, reader, CognitionRequestBudget.start(Duration.ofSeconds(5))));
        verifyNoInteractions(why, gateway);
        verify(store, never()).save(any(), any(CognitionRequestBudget.class));
    }

    @Test
    void theFullTwoHundredAlertContractIsRetainedAndTruncationIsVisible() {
        window(IntStream.range(0, NarrativeReportResult.MAX_ALERTS).mapToObj(i -> event("event-" + i, "HIGH")).toList(), true);
        when(why.analyze(any())).thenReturn(analysis("event"));
        var result = service.generateReport(NarrativeReportType.DAILY, reader, CognitionRequestBudget.start(Duration.ofSeconds(5)));
        assertEquals(200, result.getAlertCount());
        assertTrue(result.isTruncated());
        assertTrue(result.getContent().contains("仅纳入窗口内最新的 200 条"));
        verify(why, times(200)).analyze(any());
    }

    private void window(List<MarketEvent> events, boolean truncated) {
        when(store.readAlerts(eq(reader), any(), any(), eq(NarrativeReportResult.MAX_ALERTS)))
                .thenReturn(new NarrativeReportStore.AlertWindow(events, truncated));
    }

    private MarketEvent event(String id, String severity) {
        return MarketEvent.builder().eventId(id).eventType(AlertType.PRICE_SPIKE.name()).severity(severity).symbol("BTC-USDT")
                .triggerTime(DateTimeUtil.nowUtc().minusMinutes(5)).caseReference(new CaseReference(3, id, 2))
                .caseOwnerId(7L).caseReader(reader).build();
    }

    private static WhyResponse analysis(String id) {
        return WhyResponse.builder().correlationId(id).summary("已获得的合成事实").drivers(List.of()).build();
    }
}
