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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Why-Engine 端到端 (E2E) 鲁棒性与故障隔离稳定性评测测试。
 * <p>
 * 基于“纯认知 Python 策略”重构，移除了过时的 LlmGateway 依赖。
 * 测试覆盖在各种物理/网络/通信故障异常场景下的系统容错闭环与 Double-Defense 本地高可用降级机制。
 * </p>
 *
 * @author Qingyang Han
 * @since 3.0.0
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("WhyEngine — 代理端到端鲁棒性与故障隔离评测")
@SuppressWarnings("deprecation") // E2E intentionally exercises the legacy Java Why fallback wrapper.
class WhyEngineE2ETest {

    @Mock private EvidenceGraphBuilder graphBuilder;
    @Mock private HttpClient httpClient;

    private EvidenceRanker ranker;
    private TemplateNarrative templateNarrative;
    private ObjectMapper objectMapper;
    private CognitionProperties cognitionProperties;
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

        whyEngineService = new WhyEngineService(
                graphBuilder,
                ranker,
                templateNarrative,
                objectMapper,
                cognitionProperties,
                httpClient
        );

        triggerEvent = MarketEvent.builder()
                .eventId("evt-999")
                .eventType("PRICE_SPIKE")
                .symbol("BTC")
                .triggerTime(java.time.LocalDateTime.now())
                .message("BTC price spiked 5%")
                .payloadJson("{}")
                .build();

        testGraph = new EvidenceGraph("g-999", "evt-999", "MARKET_EVENT", "BTC");
        testGraph.addNode(EvidenceNode.builder().nodeId("trigger-evt-999").nodeType(NodeType.MARKET_EVENT).relevanceScore(1.0f).payload("{}").build());
        testGraph.addNode(EvidenceNode.builder().nodeId("trade-burst").nodeType(NodeType.TRADE_BURST).relevanceScore(0.95f).payload("{}").build());
    }

    @Test
    @DisplayName("E2E 正常代理场景 — 模拟 Python 响应 200，代理端成功获得并解析分析结果")
    void testNormalProxyHappyPath() throws Exception {
        when(graphBuilder.buildFor(any(MarketEvent.class))).thenReturn(testGraph);

        WhyResponse responseBody = WhyResponse.builder()
                .summary("BTC spiked [trigger-evt-999] due to trade burst [trade-burst].")
                .drivers(List.of(
                        WhyResponse.Driver.builder()
                                .claim("burst [trade-burst]")
                                .evidenceIds(List.of("trade-burst"))
                                .build()
                ))
                .model("claude-3-5-sonnet")
                .correlationId("why-evt-999")
                .build();

        java.net.http.HttpResponse<String> mockResponse =
                MockitoGenericSupport.httpResponse(200, objectMapper.writeValueAsString(responseBody));

        when(httpClient.send(any(HttpRequest.class), MockitoGenericSupport.<String>anyBodyHandler()))
                .thenReturn(mockResponse);

        WhyResponse result = whyEngineService.analyze(triggerEvent);

        assertNotNull(result);
        assertEquals("claude-3-5-sonnet", result.getModel());
        assertTrue(result.getSummary().contains("[trigger-evt-999]"));
    }

    // ========================================================
    // Parameterized Robustness Tests for Network & local edges
    // ========================================================

    @FunctionalInterface
    public interface ThrowingConsumer<T> {
        void accept(T t) throws Exception;
    }

    /**
     * 参数化测试的沙箱执行上下文
     */
    static class TestContext {
        EvidenceGraphBuilder graphBuilder = mock(EvidenceGraphBuilder.class);
        HttpClient httpClient = mock(HttpClient.class);
        EvidenceRanker ranker = new EvidenceRanker();
        TemplateNarrative templateNarrative = new TemplateNarrative();
        ObjectMapper objectMapper = new ObjectMapper();
        CognitionProperties cognitionProperties;
        WhyEngineService whyEngineService;

        MarketEvent triggerEvent;
        EvidenceGraph testGraph;

        TestContext() {
            objectMapper.registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());
            cognitionProperties = new CognitionProperties();
            cognitionProperties.setEnabled(true);
            cognitionProperties.setPythonEngineUrl("http://localhost:8000");

            whyEngineService = new WhyEngineService(graphBuilder, ranker, templateNarrative, objectMapper, cognitionProperties, httpClient);

            triggerEvent = MarketEvent.builder()
                    .eventId("evt-999")
                    .eventType("PRICE_SPIKE")
                    .symbol("BTC")
                    .triggerTime(java.time.LocalDateTime.now())
                    .message("BTC price spiked 5%")
                    .payloadJson("{}")
                    .build();

            testGraph = new EvidenceGraph("g-999", "evt-999", "MARKET_EVENT", "BTC");
            testGraph.addNode(EvidenceNode.builder().nodeId("trigger-evt-999").nodeType(NodeType.MARKET_EVENT).relevanceScore(1.0f).payload("{}").build());
            testGraph.addNode(EvidenceNode.builder().nodeId("trade-burst").nodeType(NodeType.TRADE_BURST).relevanceScore(0.95f).payload("{}").build());
        }
    }

    static class Scenario {
        int id;
        String description;
        ThrowingConsumer<TestContext> setup;
        ThrowingConsumer<WhyResponse> assertion;

        Scenario(int id, String description, ThrowingConsumer<TestContext> setup, ThrowingConsumer<WhyResponse> assertion) {
            this.id = id;
            this.description = description;
            this.setup = setup;
            this.assertion = assertion;
        }
    }

    @ParameterizedTest(name = "场景 #{0} : {1}")
    @MethodSource("provideRobustnessScenarios")
    void testE2ERobustnessScenarios(int id, String description, ThrowingConsumer<TestContext> setup, ThrowingConsumer<WhyResponse> assertion) throws Exception {
        TestContext ctx = new TestContext();
        setup.accept(ctx);
        WhyResponse response = ctx.whyEngineService.analyze(ctx.triggerEvent);
        assertion.accept(response);
    }

    public static Stream<Arguments> provideRobustnessScenarios() {
        List<Scenario> list = new java.util.ArrayList<>();

        // 1. Python 连接超时异常，降级到本地规则模板
        list.add(new Scenario(1, "Python服务连接超时异常，降级到本地规则模板",
            ctx -> {
                lenient().when(ctx.graphBuilder.buildFor(any())).thenReturn(ctx.testGraph);
                lenient().when(ctx.httpClient.send(any(HttpRequest.class), MockitoGenericSupport.<String>anyBodyHandler()))
                        .thenThrow(new IOException("Connection timed out"));
            },
            res -> {
                assertNotNull(res);
                assertEquals("local_template_fallback", res.getModel());
                assertTrue(res.getSummary().contains("[本地规则摘要]"));
            }
        ));

        // 2. Python 返回 HTTP 500 严重错误，降级到本地规则模板
        list.add(new Scenario(2, "Python服务返回500，降级到本地规则模板",
            ctx -> {
                lenient().when(ctx.graphBuilder.buildFor(any())).thenReturn(ctx.testGraph);
                java.net.http.HttpResponse<String> mockResp = MockitoGenericSupport.httpResponse(500, "");
                lenient().when(ctx.httpClient.send(any(HttpRequest.class), MockitoGenericSupport.<String>anyBodyHandler()))
                        .thenReturn(mockResp);
            },
            res -> {
                assertNotNull(res);
                assertEquals("local_template_fallback", res.getModel());
                assertTrue(res.getSummary().contains("[本地规则摘要]"));
            }
        ));

        // 3. Flink/Database 本地构建图谱崩溃，底层安全网防护兜底自愈
        list.add(new Scenario(3, "本地构建图谱崩溃，底层安全网自愈",
            ctx -> {
                lenient().when(ctx.graphBuilder.buildFor(any())).thenThrow(new NullPointerException("Database down"));
            },
            res -> {
                assertNotNull(res);
                assertEquals("local_template_fallback", res.getModel());
                assertTrue(res.getSummary().contains("证据数据源异常，无法构建分析摘要。"));
            }
        ));

        // 4. 证据图谱为空(无任何Node节点)，分析引擎能够平稳处理返回默认模板
        list.add(new Scenario(4, "证据图谱节点为空，防护机制直接熔断并返回默认模板",
            ctx -> {
                EvidenceGraph emptyGraph = new EvidenceGraph("g-empty", "evt-999", "MARKET_EVENT", "BTC");
                lenient().when(ctx.graphBuilder.buildFor(any())).thenReturn(emptyGraph);
            },
            res -> {
                assertNotNull(res);
                assertEquals("local_template_fallback", res.getModel());
            }
        ));

        // 5. 证据图谱为null，分析引擎防御性空保护返回默认模板
        list.add(new Scenario(5, "证据图谱为null，防御性空保护直接降级",
            ctx -> {
                lenient().when(ctx.graphBuilder.buildFor(any())).thenReturn(null);
            },
            res -> {
                assertNotNull(res);
                assertEquals("local_template_fallback", res.getModel());
            }
        ));

        return list.stream().map(s -> Arguments.of(s.id, s.description, s.setup, s.assertion));
    }
}
