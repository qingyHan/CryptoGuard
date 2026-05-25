package com.crypto.cognition.agent.multiagent;

import com.crypto.cognition.config.CognitionProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 联邦编排主脑智能体 {@link CoordinatingAgent} 单元测试类。
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
public class CoordinatingAgentTest {

    private AnalystAgent analystAgent;
    private RiskAgent riskAgent;
    private OperatorAgent operatorAgent;
    private CognitionProperties cognitionProperties;
    private ObjectMapper objectMapper;
    private HttpClient httpClient;
    private CoordinatingAgent coordinatingAgent;

    @BeforeEach
    public void setUp() {
        analystAgent = mock(AnalystAgent.class);
        riskAgent = mock(RiskAgent.class);
        operatorAgent = mock(OperatorAgent.class);
        cognitionProperties = new CognitionProperties();
        cognitionProperties.setEnabled(true);
        cognitionProperties.setPythonEngineUrl("http://localhost:8000");

        objectMapper = new ObjectMapper();
        objectMapper.registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());

        httpClient = mock(HttpClient.class);

        coordinatingAgent = new CoordinatingAgent(
                analystAgent,
                riskAgent,
                operatorAgent,
                cognitionProperties,
                objectMapper,
                httpClient
        );
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testFederate_全链路正常会商与联邦大模型融合() throws Exception {
        // Arrange
        long userId = 10001L;
        String symbol = "BTC_USDT";
        String query = "市场闪崩，网格是否安全？";
        double positionSize = 50000.0;

        RiskAgent.RiskResponse riskResponse = RiskAgent.RiskResponse.builder()
                .currentExposure(2500.0)
                .valueAtRisk5Pct(-0.05)
                .maxHistoricalDrawdown(0.12)
                .riskVerdict("HIGH")
                .riskAnalysisMarkdown("### 风险详情\n30分钟尾部极值风险为 -5%，最大价格回撤达 12%。")
                .similarCases(List.of())
                .build();
        when(riskAgent.analyzeRisk(eq(userId), eq(symbol), eq(positionSize))).thenReturn(riskResponse);

        CoordinatingAgent.FederatedAgentResponse expectedResponse = CoordinatingAgent.FederatedAgentResponse.builder()
                .symbol(symbol)
                .marketTrend("BULLISH_BIAS")
                .confidence(0.85)
                .currentExposure(2500.0)
                .valueAtRisk5Pct(-0.05)
                .maxHistoricalDrawdown(0.12)
                .riskVerdict("HIGH")
                .actionType("MITIGATE_EXPOSURE")
                .signature("mock_sha256_signature_hash")
                .timestamp(1234567890L)
                .consolidatedAnalysisMarkdown("# 联邦协同最终分析决策报告\n\n## 综述\n趋势看涨但存在极值风险，建议按签名 MITIGATE_EXPOSURE 执行减仓对冲。")
                .build();

        String responseJson = objectMapper.writeValueAsString(expectedResponse);

        HttpResponse<String> mockResponse = mock(HttpResponse.class);
        when(mockResponse.statusCode()).thenReturn(200);
        when(mockResponse.body()).thenReturn(responseJson);

        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(mockResponse);

        // Act
        CoordinatingAgent.FederatedAgentResponse federatedResponse = coordinatingAgent.federate(userId, symbol, query, positionSize);

        // Assert
        assertNotNull(federatedResponse);
        assertEquals(symbol, federatedResponse.getSymbol());
        assertEquals("BULLISH_BIAS", federatedResponse.getMarketTrend());
        assertEquals(0.85, federatedResponse.getConfidence());
        assertEquals(2500.0, federatedResponse.getCurrentExposure());
        assertEquals(-0.05, federatedResponse.getValueAtRisk5Pct());
        assertEquals(0.12, federatedResponse.getMaxHistoricalDrawdown());
        assertEquals("HIGH", federatedResponse.getRiskVerdict());
        assertEquals("MITIGATE_EXPOSURE", federatedResponse.getActionType());
        assertEquals("mock_sha256_signature_hash", federatedResponse.getSignature());
        assertEquals(1234567890L, federatedResponse.getTimestamp());
        assertTrue(federatedResponse.getConsolidatedAnalysisMarkdown().contains("联邦协同最终分析决策报告"));

        verify(riskAgent, times(1)).analyzeRisk(eq(userId), eq(symbol), eq(positionSize));
        verify(httpClient, times(1)).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
    }

    @Test
    public void testFederate_子智能体运行异常时主脑优雅捕获保底降级() {
        // Arrange
        long userId = 10002L;
        String symbol = "ETH_USDT";
        String query = "以太坊波动原因";
        double positionSize = 10000.0;

        // 强制关闭 Python，触发 Java 本地保底协同
        cognitionProperties.setEnabled(false);

        // 模拟子智能体运行时抛出严重运行时异常
        when(analystAgent.analyze(anyString(), anyString())).thenThrow(new RuntimeException("Analyst db connection fail"));
        when(riskAgent.analyzeRisk(anyLong(), anyString(), anyDouble())).thenThrow(new RuntimeException("Risk compute timeout"));

        OperatorAgent.OperatorResponse operatorResponse = OperatorAgent.OperatorResponse.builder()
                .actionType("WIDEN_GRID_INTERVAL")
                .signature("fallback_sig")
                .timestamp(9876543210L)
                .explanationMarkdown("降级操作说明")
                .build();
        // 捕获降级时的入参 riskVerdict = "MEDIUM", maxHistoricalDrawdown = 0.10
        when(operatorAgent.analyzeAction(eq(userId), eq(symbol), eq("MEDIUM"), eq(0.10))).thenReturn(operatorResponse);

        // Act
        CoordinatingAgent.FederatedAgentResponse federatedResponse = coordinatingAgent.federate(userId, symbol, query, positionSize);

        // Assert
        assertNotNull(federatedResponse);
        assertEquals(symbol, federatedResponse.getSymbol());
        assertEquals("SIDEWAYS", federatedResponse.getMarketTrend()); // 触发保底降级市场趋势为 SIDEWAYS
        assertEquals("MEDIUM", federatedResponse.getRiskVerdict());     // 触发保底降级风险级别为 MEDIUM
        assertEquals("WIDEN_GRID_INTERVAL", federatedResponse.getActionType());
        assertEquals("fallback_sig", federatedResponse.getSignature());
        assertTrue(federatedResponse.getConsolidatedAnalysisMarkdown().contains("联邦决策协调会商报告 (集成降级)"));

        verify(operatorAgent, times(1)).analyzeAction(eq(userId), eq(symbol), eq("MEDIUM"), eq(0.10));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testFederate_Python服务异常返回500时自愈触发本地保底() throws Exception {
        // Arrange
        long userId = 10003L;
        String symbol = "SOL_USDT";
        String query = "SOL 波动很大，怎么处理？";
        double positionSize = 20000.0;

        // Python 启用，但返回 500
        cognitionProperties.setEnabled(true);

        RiskAgent.RiskResponse riskResponse = RiskAgent.RiskResponse.builder()
                .currentExposure(4000.0)
                .valueAtRisk5Pct(-0.20)
                .maxHistoricalDrawdown(0.30)
                .riskVerdict("CRITICAL")
                .riskAnalysisMarkdown("崩盘风险")
                .similarCases(List.of())
                .build();
        when(riskAgent.analyzeRisk(eq(userId), eq(symbol), eq(positionSize))).thenReturn(riskResponse);

        AnalystAgent.AnalystResponse analystResponse = AnalystAgent.AnalystResponse.builder()
                .marketTrend("BEARISH")
                .confidence(0.70)
                .analysisMarkdown("下跌分析")
                .build();
        when(analystAgent.analyze(eq(symbol), eq(query))).thenReturn(analystResponse);

        OperatorAgent.OperatorResponse operatorResponse = OperatorAgent.OperatorResponse.builder()
                .actionType("GRID_MELTDOWN")
                .signature("critical_sig_hash")
                .timestamp(999999999L)
                .explanationMarkdown("熔断动作指南")
                .build();
        when(operatorAgent.analyzeAction(eq(userId), eq(symbol), eq("CRITICAL"), eq(0.30))).thenReturn(operatorResponse);

        // 模拟 HTTP 返回 500
        HttpResponse<String> mockResponse = mock(HttpResponse.class);
        when(mockResponse.statusCode()).thenReturn(500);

        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(mockResponse);

        // Act
        CoordinatingAgent.FederatedAgentResponse federatedResponse = coordinatingAgent.federate(userId, symbol, query, positionSize);

        // Assert
        assertNotNull(federatedResponse);
        assertEquals(symbol, federatedResponse.getSymbol());
        assertEquals("BEARISH", federatedResponse.getMarketTrend());
        assertEquals("CRITICAL", federatedResponse.getRiskVerdict());
        assertEquals("GRID_MELTDOWN", federatedResponse.getActionType());
        assertEquals("critical_sig_hash", federatedResponse.getSignature());
        // 验证最终的 Markdown 包含保底模板内容
        assertTrue(federatedResponse.getConsolidatedAnalysisMarkdown().contains("联邦决策协调会商报告 (集成降级)"));
        assertTrue(federatedResponse.getConsolidatedAnalysisMarkdown().contains("GRID_MELTDOWN"));
        assertTrue(federatedResponse.getConsolidatedAnalysisMarkdown().contains("critical_sig_hash"));

        verify(riskAgent, times(2)).analyzeRisk(eq(userId), eq(symbol), eq(positionSize)); // 正常流程一次，保底流程一次
        verify(analystAgent, times(1)).analyze(eq(symbol), eq(query));
        verify(operatorAgent, times(1)).analyzeAction(eq(userId), eq(symbol), eq("CRITICAL"), eq(0.30));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testFederate_Python服务连接超时抛出异常时自愈触发本地保底() throws Exception {
        // Arrange
        long userId = 10004L;
        String symbol = "SOL_USDT";
        String query = "SOL 波动很大，怎么处理？";
        double positionSize = 20000.0;

        // Python 启用，但 HTTP send 抛出异常
        cognitionProperties.setEnabled(true);

        RiskAgent.RiskResponse riskResponse = RiskAgent.RiskResponse.builder()
                .currentExposure(4000.0)
                .valueAtRisk5Pct(-0.20)
                .maxHistoricalDrawdown(0.30)
                .riskVerdict("CRITICAL")
                .riskAnalysisMarkdown("崩盘风险")
                .similarCases(List.of())
                .build();
        when(riskAgent.analyzeRisk(eq(userId), eq(symbol), eq(positionSize))).thenReturn(riskResponse);

        AnalystAgent.AnalystResponse analystResponse = AnalystAgent.AnalystResponse.builder()
                .marketTrend("BEARISH")
                .confidence(0.70)
                .analysisMarkdown("下跌分析")
                .build();
        when(analystAgent.analyze(eq(symbol), eq(query))).thenReturn(analystResponse);

        OperatorAgent.OperatorResponse operatorResponse = OperatorAgent.OperatorResponse.builder()
                .actionType("GRID_MELTDOWN")
                .signature("critical_sig_hash")
                .timestamp(999999999L)
                .explanationMarkdown("熔断动作指南")
                .build();
        when(operatorAgent.analyzeAction(eq(userId), eq(symbol), eq("CRITICAL"), eq(0.30))).thenReturn(operatorResponse);

        // 模拟 HTTP 发送抛出异常（网络连接超时）
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenThrow(new IOException("Connection timed out"));

        // Act
        CoordinatingAgent.FederatedAgentResponse federatedResponse = coordinatingAgent.federate(userId, symbol, query, positionSize);

        // Assert
        assertNotNull(federatedResponse);
        assertEquals(symbol, federatedResponse.getSymbol());
        assertEquals("BEARISH", federatedResponse.getMarketTrend());
        assertEquals("CRITICAL", federatedResponse.getRiskVerdict());
        assertEquals("GRID_MELTDOWN", federatedResponse.getActionType());
        assertEquals("critical_sig_hash", federatedResponse.getSignature());
        assertTrue(federatedResponse.getConsolidatedAnalysisMarkdown().contains("联邦决策协调会商报告 (集成降级)"));

        verify(riskAgent, times(2)).analyzeRisk(eq(userId), eq(symbol), eq(positionSize)); // 正常流程一次，保底流程一次
        verify(analystAgent, times(1)).analyze(eq(symbol), eq(query));
        verify(operatorAgent, times(1)).analyzeAction(eq(userId), eq(symbol), eq("CRITICAL"), eq(0.30));
    }
}
