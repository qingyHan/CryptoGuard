package com.crypto.cognition.why;

import com.crypto.cognition.evidence.EvidenceGraphBuilder;
import com.crypto.cognition.evidence.EvidenceRanker;
import com.crypto.cognition.evidence.model.EvidenceGraph;
import com.crypto.cognition.evidence.model.EvidenceNode;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.model.NodeType;
import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;
import com.crypto.cognition.why.model.WhyResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 验证 Why 证据编排、Sidecar 主路径和确定性降级。 */
@ExtendWith(MockitoExtension.class)
class WhyEngineServiceTest {

    @Mock
    private EvidenceGraphBuilder graphBuilder;

    @Mock
    private CognitionSidecarGateway sidecarGateway;

    @Mock
    private CognitionSidecarOutcomeRecorder outcomeRecorder;

    private WhyEngineService service;
    private MarketEvent trigger;
    private EvidenceGraph graph;

    @BeforeEach
    void setUp() {
        service = new WhyEngineService(
                graphBuilder,
                new EvidenceRanker(),
                new TemplateNarrative(),
                sidecarGateway,
                outcomeRecorder);
        trigger = MarketEvent.builder()
                .eventId("evt-1")
                .eventType("PRICE_DROP")
                .symbol("BTC-USDT")
                .triggerTime(LocalDateTime.now())
                .message("price drop")
                .payloadJson("{}")
                .build();
        graph = new EvidenceGraph("g-1", "evt-1", "MARKET_EVENT", "BTC-USDT");
        graph.recordCollectionStatus(com.crypto.cognition.evidence.model.NodeType.CASE_HISTORY, "UNAVAILABLE");
        graph.addNode(EvidenceNode.builder()
                .nodeId("trigger-evt-1")
                .nodeType(NodeType.MARKET_EVENT)
                .relevanceScore(1.0f)
                .build());
        when(graphBuilder.buildFor(trigger)).thenReturn(graph);
    }

    @Test
    void sidecarSuccessReturnsStructuredAnalysisAndRepairsMetadata() {
        when(sidecarGateway.isEnabled()).thenReturn(true);
        WhyResponse response = WhyResponse.builder()
                .summary("市场下跌 [trigger-evt-1]")
                .drivers(List.of(WhyResponse.Driver.builder()
                        .claim("触发事件记录了价格下跌 [trigger-evt-1]")
                        .evidenceIds(List.of("trigger-evt-1"))
                        .confidence(1.0)
                        .build()))
                .model("test-model")
                .collectionStatus(java.util.Map.of("CASE_HISTORY", "RETURNED"))
                .build();
        when(sidecarGateway.post(
                eq("/api/cognition/why/analyze"),
                any(),
                eq(WhyResponse.class))).thenReturn(response);

        WhyResponse result = service.analyze(trigger);

        assertEquals("test-model", result.getModel());
        assertEquals("UNAVAILABLE", result.getCollectionStatus().get("CASE_HISTORY"));
        assertEquals("SIDECAR", result.getExecutionPath());
        assertEquals(null, result.getDegradedReason());
        assertEquals("why-evt-1", result.getCorrelationId());
        assertEquals(1, result.getNodes().size());
        ArgumentCaptor<Object> request = ArgumentCaptor.forClass(Object.class);
        verify(sidecarGateway).post(
                eq("/api/cognition/why/analyze"), request.capture(), eq(WhyResponse.class));
        assertTrue(request.getValue().toString().contains("why-evt-1"));
        assertEquals("UNAVAILABLE", ((WhyEngineService.WhyRequestDto) request.getValue())
                .getCollectionStatus().get("CASE_HISTORY"));
        verify(outcomeRecorder).record(
                CognitionSidecarOutcomeRecorder.Capability.WHY_ANALYSIS,
                CognitionSidecarOutcomeRecorder.ExecutionPath.SIDECAR,
                CognitionSidecarOutcomeRecorder.Reason.NONE);
    }

    @Test
    void sidecarDeterministicTemplatePreservesFallbackExecutionPathAndOutcome() {
        when(sidecarGateway.isEnabled()).thenReturn(true);
        WhyResponse response = WhyResponse.builder()
                .summary("[本地规则摘要] 本次收到以下待核验节点：MARKET_EVENT（来源未知）[trigger-evt-1]。")
                .drivers(List.of())
                .counterEvidence(List.of())
                .analogies(List.of())
                .model("local-template")
                .executionPath("DETERMINISTIC_FALLBACK")
                .degradedReason("llm_unavailable")
                .build();
        when(sidecarGateway.post(
                eq("/api/cognition/why/analyze"),
                any(),
                eq(WhyResponse.class))).thenReturn(response);

        WhyResponse result = service.analyze(trigger);

        assertEquals("DETERMINISTIC_FALLBACK", result.getExecutionPath());
        assertEquals("llm_unavailable", result.getDegradedReason());
        assertEquals("UNAVAILABLE", result.getCollectionStatus().get("CASE_HISTORY"));
        verify(outcomeRecorder).record(
                CognitionSidecarOutcomeRecorder.Capability.WHY_ANALYSIS,
                CognitionSidecarOutcomeRecorder.ExecutionPath.DETERMINISTIC_FALLBACK,
                CognitionSidecarOutcomeRecorder.Reason.CALL_FAILED);
    }

    @Test
    void disabledSidecarUsesDeterministicTemplate() {
        when(sidecarGateway.isEnabled()).thenReturn(false);

        WhyResponse result = service.analyze(trigger);

        assertEquals("local_template_fallback", result.getModel());
        assertEquals("UNAVAILABLE", result.getCollectionStatus().get("CASE_HISTORY"));
        assertEquals("DETERMINISTIC_FALLBACK", result.getExecutionPath());
        assertEquals("Python engine disabled by configuration", result.getDegradedReason());
        verify(sidecarGateway, never()).post(any(), any(), any());
        verify(outcomeRecorder).record(
                CognitionSidecarOutcomeRecorder.Capability.WHY_ANALYSIS,
                CognitionSidecarOutcomeRecorder.ExecutionPath.DETERMINISTIC_FALLBACK,
                CognitionSidecarOutcomeRecorder.Reason.DISABLED);
    }

    @Test
    void sidecarFailureUsesDeterministicTemplateWithoutLeakingMessage() {
        when(sidecarGateway.isEnabled()).thenReturn(true);
        when(sidecarGateway.post(any(), any(), eq(WhyResponse.class)))
                .thenThrow(new RuntimeException("secret payload"));

        WhyResponse result = service.analyze(trigger);

        assertNotNull(result);
        assertEquals("local_template_fallback", result.getModel());
        assertEquals("DETERMINISTIC_FALLBACK", result.getExecutionPath());
        assertTrue(result.getDegradedReason().contains("Python sidecar failure"));
        assertTrue(result.getSummary().contains("[本地规则摘要]"));
    }

    @Test
    void evidenceBuildFailureStillReturnsSafeTemplate() {
        when(graphBuilder.buildFor(trigger)).thenThrow(new IllegalStateException("database unavailable"));

        WhyResponse result = service.analyze(trigger);

        assertNotNull(result);
        assertEquals("local_template_fallback", result.getModel());
    }
}
