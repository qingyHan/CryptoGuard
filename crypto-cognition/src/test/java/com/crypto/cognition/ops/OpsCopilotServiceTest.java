package com.crypto.cognition.ops;

import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;
import com.crypto.cognition.port.outbound.OpsRuntimeEvidenceProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * OpsCopilotService 单元测试类
 *
 */
@ExtendWith(MockitoExtension.class)
public class OpsCopilotServiceTest {

    @Mock
    private CognitionSidecarGateway sidecarGateway;

    @Mock
    private JdbcTemplate clickHouseJdbcTemplate;

    @Mock
    private OpsRuntimeEvidenceProvider runtimeEvidenceProvider;

    @Mock
    private CognitionSidecarOutcomeRecorder outcomeRecorder;

    private OpsCopilotService opsCopilotService;

    @BeforeEach
    public void setUp() {
        when(runtimeEvidenceProvider.snapshot(any())).thenReturn(new OpsRuntimeEvidenceProvider.RuntimeEvidence(
                "java-runtime-mxbean",
                "OBSERVED",
                1_785_340_060_000L,
                "crypto-api-service",
                "1.0.0",
                "2026-07-30T00:00:00Z",
                "api-1",
                "21",
                "123@api-1",
                1_785_340_000_000L,
                60_000L));
        opsCopilotService = new OpsCopilotService(
                sidecarGateway, clickHouseJdbcTemplate, runtimeEvidenceProvider, outcomeRecorder);
    }

    @Test
    public void diagnose_正常诊断流程_返回大模型归因分析与自愈动作() {
        // Arrange
        String serviceName = "crypto-api-service";
        String errorMessage = "java.lang.OutOfMemoryError: Java heap space";
        String stackTrace = "at com.crypto.api.service.FeatureSnapshotScheduler.buildRecord(FeatureSnapshotScheduler.java:145)\n" +
                "at com.crypto.api.controller.CognitionController.diagnoseDqAnomalies(CognitionController.java:400)";

        OpsCopilotService.DiagnosisResult sidecarResponse = OpsCopilotService.DiagnosisResult.builder()
                .cause("JVM 堆内存溢出，疑似由于模型频繁重载且未完全释放 C 堆栈引起。")
                .confidence(0.95f)
                .suggestedAction("JVM_RESTART")
                .remediationSteps(java.util.List.of(
                        "1. 立即触发宿主机服务重启以释放泄漏的句柄。",
                        "2. 接入 ReentrantReadWriteLock 以防止模型重载冲突。"))
                .build();
        when(sidecarGateway.post(
                eq("/api/cognition/ops/diagnose"),
                any(),
                eq(OpsCopilotService.DiagnosisResult.class))).thenReturn(sidecarResponse);

        // Act
        OpsCopilotService.DiagnosisResult result = opsCopilotService.diagnose(serviceName, errorMessage, stackTrace);

        // Assert
        assertNotNull(result);
        assertEquals("JVM 堆内存溢出，疑似由于模型频繁重载且未完全释放 C 堆栈引起。", result.getCause());
        assertEquals(0.95f, result.getConfidence(), 0.001);
        assertEquals("JVM_RESTART", result.getSuggestedAction());
        assertEquals(2, result.getRemediationSteps().size());
        assertEquals("1. 立即触发宿主机服务重启以释放泄漏的句柄。", result.getRemediationSteps().get(0));

        ArgumentCaptor<Object> requestCaptor = ArgumentCaptor.forClass(Object.class);
        verify(sidecarGateway).post(
                eq("/api/cognition/ops/diagnose"),
                requestCaptor.capture(),
                eq(OpsCopilotService.DiagnosisResult.class));
        String requestText = requestCaptor.getValue().toString();
        assertTrue(requestText.contains("java-runtime-mxbean"));
        assertTrue(requestText.contains("OBSERVED"));
        assertTrue(requestText.contains("1.0.0"));
        assertFalse(requestText.contains("Git Diff"));

        // Verify async persistence is triggered
        verify(clickHouseJdbcTemplate, timeout(1000).times(1))
                .update(contains("runtime_evidence"), any(PreparedStatementSetter.class));
        verify(runtimeEvidenceProvider).snapshot(serviceName);
    }

    @Test
    public void diagnose_大模型故障降级流程_触发常规规则诊断() {
        // Arrange
        String serviceName = "crypto-api-service";
        String errorMessage = "TimeoutException";
        String stackTrace = "java.util.concurrent.TimeoutException: null";

        // 模拟 Sidecar 调用异常。
        when(sidecarGateway.post(
                eq("/api/cognition/ops/diagnose"),
                any(),
                eq(OpsCopilotService.DiagnosisResult.class)))
                .thenThrow(new RuntimeException("Sidecar unavailable"));

        // Act
        OpsCopilotService.DiagnosisResult result = opsCopilotService.diagnose(serviceName, errorMessage, stackTrace);

        // Assert
        assertNotNull(result);
        assertTrue(result.getCause().contains("依赖超时"));
        assertEquals(0.75f, result.getConfidence());
        assertEquals("LIMIT_TRAFFIC_AND_INSPECT", result.getSuggestedAction());
        assertEquals(2, result.getRemediationSteps().size());
    }
}
