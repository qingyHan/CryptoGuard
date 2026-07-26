package com.crypto.cognition.why;

import com.crypto.cognition.config.CognitionProperties;
import com.crypto.cognition.evidence.EvidenceGraphBuilder;
import com.crypto.cognition.evidence.EvidenceRanker;
import com.crypto.cognition.evidence.model.*;
import com.crypto.cognition.testsupport.MockitoGenericSupport;
import com.crypto.cognition.why.model.WhyResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * {@link WhyEngineService} 单元测试类。
 * 覆盖基于“纯认知 Python 策略”进行重构后的代理调用及 Double-Defense 高可用降级逻辑：
 * 1. Happy Path 正常代理调用 Python 微服务
 * 2. 局部配置关闭 Python 微服务自动兜底降级
 * 3. Python 端返回非 200 (如 500) 自动兜底降级
 * 4. 物理网络通信异常 (如 IOException) 自动兜底降级
 * 5. JVM 本地构建图谱崩溃等未知严重异常 (RuntimeException) 的底层安全网兜底降级
 *
 * @author Qingyang Han
 * @since 3.0.0
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("WhyEngineService — 认知分析核心服务代理")
@SuppressWarnings("deprecation") // Tests intentionally cover the legacy Java fallback wrapper around Python Why analysis.
class WhyEngineServiceTest {

    @Mock
    private EvidenceGraphBuilder graphBuilder;

    private EvidenceRanker ranker;
    private TemplateNarrative templateNarrative;
    private ObjectMapper objectMapper;
    private CognitionProperties cognitionProperties;

    @Mock
    private HttpClient httpClient;

    private WhyEngineService whyEngineService;

    private MarketEvent triggerEvent;
    private EvidenceGraph testGraph;

    @BeforeEach
    void setUp() {
        ranker = new EvidenceRanker();
        templateNarrative = new TemplateNarrative();
        objectMapper = new ObjectMapper();
        objectMapper.registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());
        
        cognitionProperties = new CognitionProperties();
        cognitionProperties.setEnabled(true);
        cognitionProperties.setPythonEngineUrl("http://localhost:8000");

        // 构造专门用于单元测试的 WhyEngineService 实例，注入 Mock HttpClient
        whyEngineService = new WhyEngineService(
                graphBuilder,
                ranker,
                templateNarrative,
                objectMapper,
                cognitionProperties,
                httpClient
        );

        // 初始化通用测试变量
        triggerEvent = MarketEvent.builder()
                .eventId("evt-12345")
                .eventType("ALERT")
                .symbol("ETH")
                .triggerTime(java.time.LocalDateTime.now())
                .message("ETH price drop")
                .payloadJson("{}")
                .build();

        testGraph = new EvidenceGraph("g-12345", "evt-12345", "MARKET_EVENT", "ETH");
        testGraph.addNode(EvidenceNode.builder().nodeId("trigger-evt-12345").nodeType(NodeType.MARKET_EVENT).relevanceScore(1.0f).build());
        testGraph.addNode(EvidenceNode.builder().nodeId("whale-move").nodeType(NodeType.ON_CHAIN_EVENT).relevanceScore(0.85f).build());
        testGraph.addNode(EvidenceNode.builder().nodeId("trade-burst").nodeType(NodeType.TRADE_BURST).relevanceScore(0.9f).build());
    }

    @Test
    @DisplayName("analyze — Happy Path (Python 正常响应 200，成功代理反序列化)")
    void testHappyPath() throws Exception {
        // Arrange
        when(graphBuilder.buildFor(triggerEvent)).thenReturn(testGraph);

        WhyResponse expectedResponse = WhyResponse.builder()
                .summary("市场发生波动 [trigger-evt-12345]。链上巨鲸移动 [whale-move]，配合极速交易爆发 [trade-burst]。")
                .drivers(List.of(
                        WhyResponse.Driver.builder()
                                .claim("巨鲸大额交易 [whale-move]。")
                                .evidenceIds(List.of("whale-move"))
                                .confidence(0.85)
                                .build()
                ))
                .model("claude-3-5-sonnet")
                .correlationId("why-evt-12345")
                .latencyMs(150L)
                .build();

        String responseJson = objectMapper.writeValueAsString(expectedResponse);

        java.net.http.HttpResponse<String> mockResponse = MockitoGenericSupport.httpResponse(200, responseJson);

        when(httpClient.send(any(HttpRequest.class), MockitoGenericSupport.<String>anyBodyHandler()))
                .thenReturn(mockResponse);

        // Act
        WhyResponse result = whyEngineService.analyze(triggerEvent);

        // Assert
        assertNotNull(result);
        assertEquals("claude-3-5-sonnet", result.getModel());
        assertEquals("why-evt-12345", result.getCorrelationId());
        assertTrue(result.getSummary().contains("[whale-move]"));
        assertEquals(1, result.getDrivers().size());

        // 验证发送的 HTTP 请求
        ArgumentCaptor<HttpRequest> requestCaptor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(requestCaptor.capture(), MockitoGenericSupport.<String>anyBodyHandler());
        HttpRequest capturedRequest = requestCaptor.getValue();
        assertEquals("POST", capturedRequest.method());
        assertEquals("http://localhost:8000/api/cognition/why/analyze", capturedRequest.uri().toString());
    }

    @Test
    @DisplayName("analyze — 配置了内部 token 时，代理请求必须携带 X-Internal-Token")
    void testProxyRequestCarriesInternalToken() throws Exception {
        // Arrange：Python sidecar 的 security 中间件对 /api/cognition/** 强制校验 X-Internal-Token，
        // 缺失该头会被 401 拒绝，进而让本类静默降级到模板叙事——用户看到的是"降级"，而不是真实推理。
        cognitionProperties.getPy().setInternalToken("test-internal-token");
        when(graphBuilder.buildFor(triggerEvent)).thenReturn(testGraph);
        when(httpClient.send(any(HttpRequest.class), MockitoGenericSupport.<String>anyBodyHandler()))
                .thenReturn(MockitoGenericSupport.httpResponse(200,
                        objectMapper.writeValueAsString(WhyResponse.builder()
                                .summary("市场发生波动 [trigger-evt-12345]。")
                                .drivers(List.of())
                                .model("m")
                                .correlationId("why-evt-12345")
                                .build())));

        // Act
        whyEngineService.analyze(triggerEvent);

        // Assert
        ArgumentCaptor<HttpRequest> requestCaptor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(requestCaptor.capture(), MockitoGenericSupport.<String>anyBodyHandler());
        assertEquals(
                java.util.Optional.of("test-internal-token"),
                requestCaptor.getValue().headers().firstValue("X-Internal-Token"),
                "代理到 Python sidecar 的请求必须携带 X-Internal-Token，否则会被 401 静默降级");
    }

    @Test
    @DisplayName("analyze — 未配置内部 token 时不发送空头（保持本地无鉴权部署可用）")
    void testProxyRequestOmitsInternalTokenWhenUnset() throws Exception {
        // Arrange
        when(graphBuilder.buildFor(triggerEvent)).thenReturn(testGraph);
        when(httpClient.send(any(HttpRequest.class), MockitoGenericSupport.<String>anyBodyHandler()))
                .thenReturn(MockitoGenericSupport.httpResponse(200,
                        objectMapper.writeValueAsString(WhyResponse.builder()
                                .summary("市场发生波动 [trigger-evt-12345]。")
                                .drivers(List.of())
                                .model("m")
                                .correlationId("why-evt-12345")
                                .build())));

        // Act
        whyEngineService.analyze(triggerEvent);

        // Assert
        ArgumentCaptor<HttpRequest> requestCaptor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(requestCaptor.capture(), MockitoGenericSupport.<String>anyBodyHandler());
        assertTrue(requestCaptor.getValue().headers().firstValue("X-Internal-Token").isEmpty(),
                "未配置 token 时不应发送空的 X-Internal-Token 头");
    }

    @Test
    @DisplayName("analyze — 本地配置关闭 Python 认知层，触发 Double-Defense 优雅降级")
    void testPythonDisabledFallback() {
        // Arrange
        cognitionProperties.setEnabled(false);
        when(graphBuilder.buildFor(triggerEvent)).thenReturn(testGraph);

        // Act
        WhyResponse result = whyEngineService.analyze(triggerEvent);

        // Assert
        assertNotNull(result);
        assertEquals("local_template_fallback", result.getModel());
        assertTrue(result.getSummary().contains("[本地规则摘要]"));
        verifyNoInteractions(httpClient);
    }

    @Test
    @DisplayName("analyze — Python 服务故障返回 500，触发 Double-Defense 优雅降级")
    void testPythonServer500Fallback() throws Exception {
        // Arrange
        when(graphBuilder.buildFor(triggerEvent)).thenReturn(testGraph);

        java.net.http.HttpResponse<String> mockResponse = MockitoGenericSupport.httpResponse(500, "");

        when(httpClient.send(any(HttpRequest.class), MockitoGenericSupport.<String>anyBodyHandler()))
                .thenReturn(mockResponse);

        // Act
        WhyResponse result = whyEngineService.analyze(triggerEvent);

        // Assert
        assertNotNull(result);
        assertEquals("local_template_fallback", result.getModel());
        assertTrue(result.getSummary().contains("[本地规则摘要]"));
        verify(httpClient, times(1)).send(any(HttpRequest.class), MockitoGenericSupport.<String>anyBodyHandler());
    }

    @Test
    @DisplayName("analyze — 网络连接或 I/O 通信异常，触发 Double-Defense 优雅自愈降级")
    void testPythonNetworkExceptionFallback() throws Exception {
        // Arrange
        when(graphBuilder.buildFor(triggerEvent)).thenReturn(testGraph);
        when(httpClient.send(any(HttpRequest.class), MockitoGenericSupport.<String>anyBodyHandler()))
                .thenThrow(new IOException("Connection timed out"));

        // Act
        WhyResponse result = whyEngineService.analyze(triggerEvent);

        // Assert
        assertNotNull(result);
        assertEquals("local_template_fallback", result.getModel());
        assertTrue(result.getSummary().contains("[本地规则摘要]"));
    }

    @Test
    @DisplayName("analyze — 本地构建图谱等意外抛出 RuntimeException，底层安全网防护兜底自愈")
    void testUnexpectedLocalExceptionSafetyNet() {
        // Arrange
        when(graphBuilder.buildFor(triggerEvent)).thenThrow(new NullPointerException("Database Offline"));

        // Act
        WhyResponse result = whyEngineService.analyze(triggerEvent);

        // Assert
        assertNotNull(result);
        assertEquals("local_template_fallback", result.getModel());
        assertTrue(result.getSummary().contains("证据数据源异常，无法构建分析摘要。"));
        verifyNoInteractions(httpClient);
    }
}
