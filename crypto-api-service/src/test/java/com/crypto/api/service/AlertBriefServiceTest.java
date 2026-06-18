package com.crypto.api.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.crypto.api.cognition.sidecar.CognitionPyClient;
import com.crypto.api.entity.AlertRecordPO;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.websocket.WebSocketPushService;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static com.crypto.api.testsupport.MockitoGenericSupport.lambdaUpdateWrapperCaptor;
import static com.crypto.api.testsupport.MockitoGenericSupport.mapCaptor;
import static org.mockito.ArgumentMatchers.any;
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
                cognitionPyClient, alertRecordMapper, webSocketPushService, executor);

        service.submitBriefGeneration(buildAlert());

        assertNotNull(executor.captured);
        verifyNoInteractions(cognitionPyClient);
    }

    @Test
    void submitBriefGenerationShouldPersistMetadataBriefAndPushWebSocket() throws Exception {
        AlertBriefService service = new AlertBriefService(
                cognitionPyClient, alertRecordMapper, webSocketPushService, Runnable::run);
        AlertRecord alert = buildAlert();
        AlertRecordPO existing = AlertRecordPO.fromDTO(alert);
        existing.setMetadata(Map.of("source", "unit"));
        when(cognitionPyClient.generateBrief(any())).thenReturn(Map.of(
                "alertId", "alert-brief-1",
                "symbol", "BTC-USDT",
                "severity", "HIGH",
                "summary", "价差扩大 [e0]。",
                "evidenceRefs", List.of(Map.of("nodeId", "e0", "type", "query_alerts", "provenance", "OBSERVED")),
                "historicalHitRate", Map.of("sampleCount", 2, "winRate", 0.5, "avgReturn30m", 0.008),
                "recommendation", "建议人工复核，不执行交易。",
                "isAdvisoryOnly", true,
                "generatedAt", 1_787_000_000_000L));
        when(alertRecordMapper.selectById(42L)).thenReturn(existing);
        when(alertRecordMapper.update(any(), any())).thenReturn(1);

        service.submitBriefGeneration(alert);

        ArgumentCaptor<LambdaUpdateWrapper<AlertRecordPO>> updateCaptor = lambdaUpdateWrapperCaptor();
        verify(alertRecordMapper).update(any(), updateCaptor.capture());
        assertTrue(updateCaptor.getValue().getSqlSet()
                .contains("typeHandler=com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler"));

        ArgumentCaptor<Map<String, Object>> briefCaptor = mapCaptor();
        verify(webSocketPushService).pushAlertBrief(briefCaptor.capture());
        assertEquals("alert-brief-1", briefCaptor.getValue().get("alertId"));
        assertEquals(true, briefCaptor.getValue().get("isAdvisoryOnly"));
    }

    private static AlertRecord buildAlert() {
        return AlertRecord.builder()
                .id(42L)
                .alertId("alert-brief-1")
                .alertType(AlertType.ARBITRAGE_OPPORTUNITY)
                .severity(AlertSeverity.HIGH)
                .symbol("BTC-USDT")
                .currentPrice(BigDecimal.valueOf(60000))
                .changePercent(BigDecimal.valueOf(0.5))
                .triggerTime(LocalDateTime.of(2026, 6, 12, 8, 0))
                .message("unit brief")
                .metadata(Map.of("directionSignal", "BUY", "netSpreadPct", 0.25))
                .build();
    }

    private static final class CapturingExecutor implements Executor {
        private Runnable captured;

        @Override
        public void execute(Runnable command) {
            this.captured = command;
        }
    }
}
