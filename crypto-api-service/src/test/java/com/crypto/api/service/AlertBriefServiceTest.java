package com.crypto.api.service;

import com.crypto.api.cognition.outbound.CognitionPyClient;
import com.crypto.api.entity.AlertRecordPO;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.websocket.WebSocketPushService;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

import static com.crypto.api.testsupport.MockitoGenericSupport.lambdaUpdateWrapperCaptor;
import static com.crypto.api.testsupport.MockitoGenericSupport.mapCaptor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AlertBriefServiceTest {

    @Mock
    private CognitionPyClient cognitionPyClient;

    @Mock
    private AlertRecordMapper alertRecordMapper;

    @Mock
    private WebSocketPushService webSocketPushService;

    @Mock
    private KpiEventService kpiEventService;

    @BeforeEach
    void setUpTableInfo() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), "AlertBriefServiceTest"),
                AlertRecordPO.class);
    }

    @Test
    void submitBriefGenerationShouldScheduleSidecarCallOffThread() {
        CapturingExecutor executor = new CapturingExecutor();
        AlertBriefService service = new AlertBriefService(
                cognitionPyClient, alertRecordMapper, webSocketPushService, kpiEventService, executor);

        service.submitBriefGeneration(buildAlert());

        assertNotNull(executor.captured);
        verifyNoInteractions(cognitionPyClient);
    }

    @ParameterizedTest
    @ValueSource(strings = {"AVAILABLE", "EMPTY", "UNAVAILABLE", "NOT_APPLICABLE"})
    void submitBriefGenerationShouldPersistMetadataBriefAndPushWebSocket(String historyStatus) throws Exception {
        AlertBriefService service = new AlertBriefService(
                cognitionPyClient, alertRecordMapper, webSocketPushService, kpiEventService, Runnable::run);
        AlertRecord alert = buildAlert();
        AlertRecordPO existing = AlertRecordPO.fromDTO(alert);
        existing.setMetadata(Map.of("source", "unit"));
        var response = new LinkedHashMap<String, Object>(Map.of(
                "alertId", "alert-brief-1",
                "symbol", "BTC-USDT",
                "severity", "HIGH",
                "summary", "价差扩大 [brief:alert-brief-1:0:query_alerts]。",
                "evidenceRefs", List.of(Map.of(
                        "nodeId", "brief:alert-brief-1:0:query_alerts",
                        "type", "query_alerts",
                        "toolName", "query_alerts",
                        "source", "java-internal-alerts",
                        "provenance", "OBSERVED")),
                "historicalHitRate", Map.of("sampleCount", 2, "winRate", 0.5, "avgReturn30m", 0.008),
                "recommendation", "建议人工复核，不执行交易。",
                "isAdvisoryOnly", true,
                "generatedAt", 1_787_000_000_000L));
        response.put("historicalHitRateStatus", historyStatus);
        if (!"AVAILABLE".equals(historyStatus)) {
            response.put("historicalHitRate", null);
        }
        when(cognitionPyClient.generateBrief(any())).thenReturn(response);
        when(alertRecordMapper.selectById(42L)).thenReturn(existing);
        when(alertRecordMapper.update(any(), any())).thenReturn(1);

        service.submitBriefGeneration(alert);

        ArgumentCaptor<LambdaUpdateWrapper<AlertRecordPO>> updateCaptor = lambdaUpdateWrapperCaptor();
        verify(alertRecordMapper).update(any(), updateCaptor.capture());
        assertTrue(updateCaptor.getValue().getSqlSet()
                .contains("typeHandler=com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler"));

        ArgumentCaptor<Map<String, Object>> briefCaptor = mapCaptor();
        verify(webSocketPushService).pushAlertBrief(eq(7L), eq(alert.getUserId()), briefCaptor.capture());
        assertEquals("alert-brief-1", briefCaptor.getValue().get("alertId"));
        assertEquals(true, briefCaptor.getValue().get("isAdvisoryOnly"));
        assertEquals(historyStatus, briefCaptor.getValue().get("historicalHitRateStatus"));
        assertEquals(response.get("historicalHitRate"), briefCaptor.getValue().get("historicalHitRate"));
        assertTrue(updateCaptor.getValue().getParamNameValuePairs().values().stream()
                .anyMatch(value -> value instanceof Map<?, ?> metadata
                        && briefCaptor.getValue().equals(metadata.get("brief"))));
    }

    @Test
    void briefStaysStoredAndCountedWhenItsPushFails() throws Exception {
        // FR-34：推送失败不能被当作「生成失败」：简报已入库（详情可读），使用事件照常记录
        AlertBriefService service = new AlertBriefService(
                cognitionPyClient, alertRecordMapper, webSocketPushService, kpiEventService, Runnable::run);
        AlertRecord alert = buildAlert();
        when(cognitionPyClient.generateBrief(any())).thenReturn(Map.of("alertId", "alert-brief-1", "summary", "s"));
        AlertRecordPO persisted = AlertRecordPO.fromDTO(alert);
        persisted.setTenantId(31L);
        when(alertRecordMapper.selectById(alert.getId())).thenReturn(persisted);
        when(alertRecordMapper.update(org.mockito.ArgumentMatchers.isNull(), any())).thenReturn(1);
        org.mockito.Mockito.doThrow(new IllegalStateException("alert_brief_broker_publish_failed"))
                .when(webSocketPushService).pushAlertBrief(any(), any(), any());

        service.submitBriefGeneration(alert);

        verify(alertRecordMapper).update(org.mockito.ArgumentMatchers.isNull(), any());
        verify(kpiEventService).recordEvent(any(), any(), any(), any(), any(), any(), eq(31L));
    }

    @Test
    void submitBriefGenerationShouldPersistCompleteEvidenceRefsInMetadata() throws Exception {
        AlertBriefService service = new AlertBriefService(
                cognitionPyClient, alertRecordMapper, webSocketPushService, kpiEventService, Runnable::run);
        AlertRecord alert = buildAlert();
        AlertRecordPO existing = AlertRecordPO.fromDTO(alert);
        when(cognitionPyClient.generateBrief(any())).thenReturn(Map.of(
                "alertId", "alert-brief-1",
                "summary", "价差扩大 [brief:alert-brief-1:0:query_alerts]。",
                "evidenceRefs", List.of(Map.of(
                        "nodeId", "brief:alert-brief-1:0:query_alerts",
                        "type", "query_alerts",
                        "toolName", "query_alerts",
                        "source", "java-internal-alerts",
                        "provenance", "OBSERVED",
                        "observedAt", 1_781_275_860_000L,
                        "windowStart", 1_781_275_800_000L,
                        "windowEnd", 1_781_275_860_000L,
                        "freshnessMs", 250,
                        "payloadHash", "a".repeat(64))),
                "recommendation", "建议人工复核，不执行交易。",
                "generatedAt", 1_787_000_000_000L));
        when(alertRecordMapper.selectById(42L)).thenReturn(existing);
        when(alertRecordMapper.update(any(), any())).thenReturn(1);

        service.submitBriefGeneration(alert);

        ArgumentCaptor<LambdaUpdateWrapper<AlertRecordPO>> updateCaptor = lambdaUpdateWrapperCaptor();
        verify(alertRecordMapper).update(any(), updateCaptor.capture());

        Map<?, ?> metadata = persistedMetadata(updateCaptor.getValue());
        Map<?, ?> brief = requiredMap(metadata.get("brief"));
        List<?> refs = requiredList(brief.get("evidenceRefs"));
        Map<?, ?> ref = requiredMap(refs.get(0));
        assertEquals("brief:alert-brief-1:0:query_alerts", ref.get("nodeId"));
        assertEquals("query_alerts", ref.get("toolName"));
        assertEquals("java-internal-alerts", ref.get("source"));
        assertEquals("OBSERVED", ref.get("provenance"));
        assertEquals(1_781_275_860_000L, ref.get("observedAt"));
        assertEquals(1_781_275_800_000L, ref.get("windowStart"));
        assertEquals(1_781_275_860_000L, ref.get("windowEnd"));
        assertEquals(250, ref.get("freshnessMs"));
        assertEquals("a".repeat(64), ref.get("payloadHash"));
    }

    @Test
    void submitBriefGenerationShouldAddDerivedEvidenceRefWhenSidecarOmitsRefs() throws Exception {
        AlertBriefService service = new AlertBriefService(
                cognitionPyClient, alertRecordMapper, webSocketPushService, kpiEventService, Runnable::run);
        AlertRecord alert = buildAlert();
        AlertRecordPO existing = AlertRecordPO.fromDTO(alert);
        when(cognitionPyClient.generateBrief(any())).thenReturn(Map.of(
                "alertId", "alert-brief-1",
                "summary", "简报降级。",
                "recommendation", "建议人工复核，不执行交易。",
                "generatedAt", 1_787_000_000_000L));
        when(alertRecordMapper.selectById(42L)).thenReturn(existing);
        when(alertRecordMapper.update(any(), any())).thenReturn(1);

        service.submitBriefGeneration(alert);

        ArgumentCaptor<LambdaUpdateWrapper<AlertRecordPO>> updateCaptor = lambdaUpdateWrapperCaptor();
        verify(alertRecordMapper).update(any(), updateCaptor.capture());

        Map<?, ?> metadata = persistedMetadata(updateCaptor.getValue());
        Map<?, ?> brief = requiredMap(metadata.get("brief"));
        List<?> refs = requiredList(brief.get("evidenceRefs"));
        Map<?, ?> ref = requiredMap(refs.get(0));
        assertEquals("brief:alert-brief-1:0:java-alert-brief", ref.get("nodeId"));
        assertEquals("alert_brief_service", ref.get("type"));
        assertEquals("alert_brief_service", ref.get("toolName"));
        assertEquals("java-api", ref.get("source"));
        assertEquals("UNKNOWN", ref.get("provenance"));
        assertEquals(64, String.valueOf(ref.get("payloadHash")).length());
    }

    @Test
    void submitBriefGenerationShouldNormalizeUndeclaredEvidenceProvenance() throws Exception {
        AlertBriefService service = new AlertBriefService(
                cognitionPyClient, alertRecordMapper, webSocketPushService, kpiEventService, Runnable::run);
        AlertRecord alert = buildAlert();
        AlertRecordPO existing = AlertRecordPO.fromDTO(alert);
        when(cognitionPyClient.generateBrief(any())).thenReturn(Map.of(
                "alertId", "alert-brief-1",
                "summary", "价差扩大 [brief:alert-brief-1:0:query_alerts]。",
                "evidenceRefs", List.of(Map.of(
                        "nodeId", "brief:alert-brief-1:0:query_alerts",
                        "type", "query_alerts",
                        "toolName", "query_alerts",
                        "source", "java-internal-alerts",
                        "provenance", "UNDECLARED")),
                "recommendation", "建议人工复核，不执行交易。",
                "generatedAt", 1_787_000_000_000L));
        when(alertRecordMapper.selectById(42L)).thenReturn(existing);
        when(alertRecordMapper.update(any(), any())).thenReturn(1);

        service.submitBriefGeneration(alert);

        ArgumentCaptor<LambdaUpdateWrapper<AlertRecordPO>> updateCaptor = lambdaUpdateWrapperCaptor();
        verify(alertRecordMapper).update(any(), updateCaptor.capture());

        Map<?, ?> metadata = persistedMetadata(updateCaptor.getValue());
        Map<?, ?> brief = requiredMap(metadata.get("brief"));
        List<?> refs = requiredList(brief.get("evidenceRefs"));
        Map<?, ?> ref = requiredMap(refs.get(0));
        assertEquals("brief:alert-brief-1:0:query_alerts", ref.get("nodeId"));
        assertEquals("UNKNOWN", ref.get("provenance"));
        assertEquals("UNDECLARED", ref.get("originalProvenance"));
        assertEquals("INVALID_PROVENANCE_NORMALIZED", ref.get("provenanceWarning"));
    }

    @Test
    void submitBriefGenerationShouldRecordProvenanceWarningKpiEvent() throws Exception {
        AlertBriefService service = new AlertBriefService(
                cognitionPyClient, alertRecordMapper, webSocketPushService, kpiEventService, Runnable::run);
        AlertRecord alert = buildAlert();
        AlertRecordPO existing = AlertRecordPO.fromDTO(alert);
        when(cognitionPyClient.generateBrief(any())).thenReturn(Map.of(
                "alertId", "alert-brief-1",
                "summary", "价差扩大 [brief:alert-brief-1:0:query_alerts]。",
                "evidenceRefs", List.of(
                        Map.of(
                                "nodeId", "brief:alert-brief-1:0:query_alerts",
                                "type", "query_alerts",
                                "toolName", "query_alerts",
                                "source", "java-internal-alerts",
                                "provenance", "UNDECLARED"),
                        Map.of(
                                "nodeId", "brief:alert-brief-1:1:query_kline",
                                "type", "query_kline",
                                "toolName", "query_kline",
                                "source", "java-internal-kline",
                                "provenance", "OBSERVED")),
                "recommendation", "建议人工复核，不执行交易。",
                "generatedAt", 1_787_000_000_000L));
        when(alertRecordMapper.selectById(42L)).thenReturn(existing);
        when(alertRecordMapper.update(any(), any())).thenReturn(1);

        service.submitBriefGeneration(alert);

        ArgumentCaptor<Map<String, Object>> extraCaptor = mapCaptor();
        verify(kpiEventService).recordEvent(
                org.mockito.ArgumentMatchers.eq("alert_brief_generated"),
                org.mockito.ArgumentMatchers.eq("alert-brief-1"),
                org.mockito.ArgumentMatchers.eq("BTC-USDT"),
                org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.eq(1_787_000_000_000L),
                extraCaptor.capture(),
                eq(7L)
        );
        assertEquals(2, extraCaptor.getValue().get("evidenceRefCount"));
        assertEquals(1L, extraCaptor.getValue().get("provenanceWarningCount"));
        assertEquals(true, extraCaptor.getValue().get("hasProvenanceWarning"));
        assertEquals("INVALID_PROVENANCE_NORMALIZED", extraCaptor.getValue().get("provenanceWarning"));
        assertEquals(true, extraCaptor.getValue().get("isAdvisoryOnly"));
        assertEquals("alert:alert-brief-1", extraCaptor.getValue().get("decisionTraceId"));
        assertEquals(DateTimeUtil.utcDateTimeToTimestamp(existing.getTriggerTime()),
                extraCaptor.getValue().get("decisionTriggerTimestamp"));
    }

    @Test
    void submitBriefGenerationShouldRecordMissingEvidenceSemanticsInKpi() throws Exception {
        AlertBriefService service = new AlertBriefService(
                cognitionPyClient, alertRecordMapper, webSocketPushService, kpiEventService, Runnable::run);
        AlertRecord alert = buildAlert();
        AlertRecordPO existing = AlertRecordPO.fromDTO(alert);
        when(cognitionPyClient.generateBrief(any())).thenReturn(Map.of(
                "alertId", "alert-brief-1",
                "summary", "项目内证据不足 [brief:alert-brief-1:0:evidence_unavailable]。",
                "evidenceRefs", List.of(Map.of(
                        "nodeId", "brief:alert-brief-1:0:evidence_unavailable",
                        "type", "evidence_unavailable",
                        "source", "agent-orchestrator",
                        "provenance", "UNKNOWN")),
                "recommendation", "仅供人工复核；系统保持只读分析状态。",
                "grounded", false,
                "evidenceCount", 0,
                "dataMissingReason", "project_evidence_unavailable",
                "generatedAt", 1_787_000_000_000L));
        when(alertRecordMapper.selectById(42L)).thenReturn(existing);
        when(alertRecordMapper.update(any(), any())).thenReturn(1);

        service.submitBriefGeneration(alert);

        ArgumentCaptor<Map<String, Object>> extraCaptor = mapCaptor();
        verify(kpiEventService).recordEvent(
                org.mockito.ArgumentMatchers.eq("alert_brief_generated"),
                org.mockito.ArgumentMatchers.eq("alert-brief-1"),
                org.mockito.ArgumentMatchers.eq("BTC-USDT"),
                org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.eq(1_787_000_000_000L),
                extraCaptor.capture(), eq(7L));
        assertEquals(false, extraCaptor.getValue().get("grounded"));
        assertEquals(0, extraCaptor.getValue().get("evidenceCount"));
        assertEquals("project_evidence_unavailable", extraCaptor.getValue().get("dataMissingReason"));
    }

    @Test
    void submitBriefGenerationShouldNotLogSensitiveSidecarFailurePayload() throws Exception {
        AlertBriefService service = new AlertBriefService(
                cognitionPyClient, alertRecordMapper, webSocketPushService, kpiEventService, Runnable::run);
        when(cognitionPyClient.generateBrief(any())).thenThrow(new IllegalStateException(
                "SELECT * FROM alert_brief WHERE token='must-not-log' AND payload='{secret}'"));

        String logs = captureLogs(() -> service.submitBriefGeneration(buildAlert()));

        assertFalse(logs.contains("must-not-log"));
        assertFalse(logs.contains("SELECT *"));
        assertTrue(logs.contains("IllegalStateException"));
    }

    @Test
    void submitBriefGenerationShouldUseExistingAlertIdForKpiWhenBriefAlertIdIsNull() throws Exception {
        AlertBriefService service = new AlertBriefService(
                cognitionPyClient, alertRecordMapper, webSocketPushService, kpiEventService, Runnable::run);
        AlertRecord alert = buildAlert();
        AlertRecordPO existing = AlertRecordPO.fromDTO(alert);
        Map<String, Object> brief = new LinkedHashMap<>();
        brief.put("alertId", null);
        brief.put("summary", "简报降级。");
        brief.put("evidenceRefs", List.of(Map.of(
                "nodeId", "brief:alert-brief-1:0:query_alerts",
                "type", "query_alerts",
                "toolName", "query_alerts",
                "source", "java-internal-alerts",
                "provenance", "OBSERVED")));
        brief.put("recommendation", "建议人工复核，不执行交易。");
        brief.put("generatedAt", 1_787_000_000_000L);
        when(cognitionPyClient.generateBrief(any())).thenReturn(brief);
        when(alertRecordMapper.selectById(42L)).thenReturn(existing);
        when(alertRecordMapper.update(any(), any())).thenReturn(1);

        service.submitBriefGeneration(alert);

        verify(kpiEventService).recordEvent(
                org.mockito.ArgumentMatchers.eq("alert_brief_generated"),
                org.mockito.ArgumentMatchers.eq("alert-brief-1"),
                org.mockito.ArgumentMatchers.eq("BTC-USDT"),
                org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.eq(1_787_000_000_000L),
                any(),
                eq(7L)
        );
    }

    private static AlertRecord buildAlert() {
        return AlertRecord.builder()
                .id(42L)
                .alertId("alert-brief-1")
                .alertType(AlertType.ARBITRAGE_OPPORTUNITY)
                .severity(AlertSeverity.HIGH)
                .symbol("BTC-USDT")
                .tenantId(7L)
                .currentPrice(BigDecimal.valueOf(60000))
                .changePercent(BigDecimal.valueOf(0.5))
                .triggerTime(LocalDateTime.of(2026, 6, 12, 8, 0))
                .message("unit brief")
                .metadata(Map.of("directionSignal", "BUY", "netSpreadPct", 0.25))
                .build();
    }

    private static Map<?, ?> persistedMetadata(LambdaUpdateWrapper<AlertRecordPO> wrapper) {
        for (Object value : wrapper.getParamNameValuePairs().values()) {
            if (value instanceof Map<?, ?> map && map.containsKey("brief")) {
                return map;
            }
        }
        fail("Expected persisted metadata map with brief entry");
        return Collections.emptyMap();
    }

    private static Map<?, ?> requiredMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            return map;
        }
        fail("Expected map value but got " + value);
        return Collections.emptyMap();
    }

    private static List<?> requiredList(Object value) {
        if (value instanceof List<?> list) {
            return list;
        }
        fail("Expected list value but got " + value);
        return Collections.emptyList();
    }

    private static String captureLogs(Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(AlertBriefService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
            StringBuilder logs = new StringBuilder();
            for (ILoggingEvent event : appender.list) {
                logs.append(event.getFormattedMessage()).append('\n');
            }
            return logs.toString();
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    private static final class CapturingExecutor implements Executor {
        private Runnable captured;

        @Override
        public void execute(Runnable command) {
            this.captured = command;
        }
    }
}
