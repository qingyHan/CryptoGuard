package com.crypto.cognition.ops;

import com.crypto.cognition.llm.LlmGateway;
import com.crypto.cognition.llm.LlmRequest;
import com.crypto.cognition.llm.LlmResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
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
 * @author Qingyang Han
 * @since 3.4.0
 */
@ExtendWith(MockitoExtension.class)
@SuppressWarnings("deprecation") // Test intentionally covers the legacy Java ops-copilot fallback.
public class OpsCopilotServiceTest {

    @Mock
    private LlmGateway llmGateway;

    @Mock
    private JdbcTemplate clickHouseJdbcTemplate;

    private OpsCopilotService opsCopilotService;

    @BeforeEach
    public void setUp() {
        opsCopilotService = new OpsCopilotService(llmGateway, clickHouseJdbcTemplate);
    }

    @Test
    public void diagnose_正常诊断流程_返回大模型归因分析与自愈动作() {
        // Arrange
        String serviceName = "crypto-api-service";
        String errorMessage = "java.lang.OutOfMemoryError: Java heap space";
        String stackTrace = "at com.crypto.api.service.OnnxInferenceService.infer(OnnxInferenceService.java:45)\n" +
                "at com.crypto.api.controller.CognitionController.diagnoseDqAnomalies(CognitionController.java:400)";

        String mockLlmJson = "{\n" +
                "  \"cause\": \"JVM 堆内存溢出，疑似由于模型频繁重载且未完全释放 C 堆栈引起。\",\n" +
                "  \"confidence\": 0.95,\n" +
                "  \"suggestedAction\": \"JVM_RESTART\",\n" +
                "  \"remediationSteps\": [\n" +
                "    \"1. 立即触发宿主机服务重启以释放泄漏的句柄。\",\n" +
                "    \"2. 接入 ReentrantReadWriteLock 以防止模型重载冲突。\"\n" +
                "  ]\n" +
                "}";

        LlmResponse mockResponse = new LlmResponse();
        mockResponse.setContent(mockLlmJson);
        mockResponse.setModel("gpt-4o");
        mockResponse.setTokensIn(1200);
        mockResponse.setTokensOut(350);
        mockResponse.setLatencyMs(800L);

        when(llmGateway.complete(any(LlmRequest.class))).thenReturn(mockResponse);

        // Act
        OpsCopilotService.DiagnosisResult result = opsCopilotService.diagnose(serviceName, errorMessage, stackTrace);

        // Assert
        assertNotNull(result);
        assertEquals("JVM 堆内存溢出，疑似由于模型频繁重载且未完全释放 C 堆栈引起。", result.getCause());
        assertEquals(0.95f, result.getConfidence(), 0.001);
        assertEquals("JVM_RESTART", result.getSuggestedAction());
        assertEquals(2, result.getRemediationSteps().size());
        assertEquals("1. 立即触发宿主机服务重启以释放泄漏的句柄。", result.getRemediationSteps().get(0));

        // Verify async persistence is triggered
        verify(clickHouseJdbcTemplate, timeout(1000).times(1)).update(any(String.class), any(PreparedStatementSetter.class));
    }

    @Test
    public void diagnose_大模型故障降级流程_触发常规规则诊断() {
        // Arrange
        String serviceName = "crypto-api-service";
        String errorMessage = "TimeoutException";
        String stackTrace = "java.util.concurrent.TimeoutException: null";

        // 模拟大模型调用异常
        when(llmGateway.complete(any(LlmRequest.class))).thenThrow(new RuntimeException("LLM Gateway Unavailable"));

        // Act
        OpsCopilotService.DiagnosisResult result = opsCopilotService.diagnose(serviceName, errorMessage, stackTrace);

        // Assert
        assertNotNull(result);
        assertTrue(result.getCause().contains("大模型分析失败，降级为常规诊断。"));
        assertEquals(0.5f, result.getConfidence());
        assertEquals("MANUAL_CHECK", result.getSuggestedAction());
        assertEquals(3, result.getRemediationSteps().size());
        assertTrue(result.getRemediationSteps().get(0).contains("请人工排查服务"));
    }
}
