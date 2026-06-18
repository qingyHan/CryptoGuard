package com.crypto.cognition.llm.impl;

import com.crypto.cognition.llm.*;
import com.crypto.cognition.logging.LlmCallLogger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * FallbackChainGateway 单元测试 — 验证三层降级链逻辑。
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("FallbackChainGateway — 三层降级链")
@SuppressWarnings("deprecation") // Test intentionally covers the legacy Java LLM fallback chain.
class FallbackChainGatewayTest {

    @Mock private HttpLlmClient primaryClient;
    @Mock private HttpLlmClient secondaryClient;
    @Mock private BudgetController budgetController;
    @Mock private ResponseCache responseCache;
    @Mock private LlmCallLogger callLogger;

    private FallbackChainGateway gateway;

    @BeforeEach
    void setUp() {
        gateway = new FallbackChainGateway(primaryClient, secondaryClient, budgetController, responseCache, callLogger);
        lenient().when(primaryClient.getModelId()).thenReturn("primary-test-model");
        lenient().when(secondaryClient.getModelId()).thenReturn("secondary-test-model");
        lenient().when(secondaryClient.isConfigured()).thenReturn(true);
    }

    private LlmRequest buildRequest() {
        return LlmRequest.builder()
                .purpose(LlmPurpose.WHY_ENGINE)
                .systemPrompt("你是一个金融分析师")
                .userMessage("为什么 BTC 价格突然上涨？")
                .fallbackStrategy(FallbackStrategy.SMALLER_MODEL)
                .correlationId("test-corr-001")
                .build();
    }

    private LlmResponse buildResponse(String model) {
        return LlmResponse.builder()
                .content("BTC 价格上涨是因为...")
                .model(model)
                .tokensIn(200)
                .tokensOut(500)
                .latencyMs(1500)
                .correlationId("test-corr-001")
                .build();
    }

    @Test
    @DisplayName("主模型成功 → 直接返回主模型结果")
    void testPrimarySuccess() {
        when(budgetController.isOverBudget()).thenReturn(false);
        when(primaryClient.call(any())).thenReturn(buildResponse("primary-test-model"));

        LlmResponse response = gateway.complete(buildRequest());

        assertEquals("primary-test-model", response.getModel());
        assertFalse(response.isFallbackUsed());
        assertFalse(response.isFromCache());
        verify(budgetController).recordUsage(700);
        verify(callLogger).logAsync(any(), any(), eq("SUCCESS"));
    }

    @Test
    @DisplayName("主模型失败 → 降级到 secondary")
    void testFallbackToSecondary() {
        when(budgetController.isOverBudget()).thenReturn(false);
        when(primaryClient.call(any())).thenThrow(new HttpLlmClient.RateLimitException("429"));
        when(secondaryClient.call(any())).thenReturn(buildResponse("secondary-test-model"));

        LlmResponse response = gateway.complete(buildRequest());

        assertEquals("secondary-test-model", response.getModel());
        assertTrue(response.isFallbackUsed());
        verify(callLogger).logAsync(any(), any(), eq("FALLBACK_SECONDARY"));
    }

    @Test
    @DisplayName("主模型和 secondary 均失败 → 降级到模板")
    void testFallbackToTemplate() {
        when(budgetController.isOverBudget()).thenReturn(false);
        when(primaryClient.call(any())).thenThrow(new HttpLlmClient.LlmCallException("primary down", null));
        when(secondaryClient.call(any())).thenThrow(new HttpLlmClient.LlmCallException("secondary down", null));

        LlmResponse response = gateway.complete(buildRequest());

        assertEquals("local-template", response.getModel());
        assertTrue(response.isFallbackUsed());
        assertTrue(response.getContent().contains("模板降级响应"));
        verify(callLogger).logAsync(any(), any(), eq("FALLBACK_TEMPLATE"));
    }

    @Test
    @DisplayName("secondary 未完整配置 → 跳过备用模型并降级到模板")
    void testSkipUnconfiguredSecondary() {
        when(budgetController.isOverBudget()).thenReturn(false);
        when(primaryClient.call(any())).thenThrow(new HttpLlmClient.LlmCallException("primary down", null));
        when(secondaryClient.isConfigured()).thenReturn(false);

        LlmResponse response = gateway.complete(buildRequest());

        assertEquals("local-template", response.getModel());
        assertTrue(response.isFallbackUsed());
        verify(secondaryClient, never()).call(any());
        verify(callLogger).logAsync(any(), any(), eq("FALLBACK_TEMPLATE"));
    }

    @Test
    @DisplayName("预算超限 → 强制降级到模板")
    void testBudgetExceeded() {
        when(budgetController.isOverBudget()).thenReturn(true);

        LlmResponse response = gateway.complete(buildRequest());

        assertEquals("local-template", response.getModel());
        assertTrue(response.isFallbackUsed());
        verify(primaryClient, never()).call(any());
        verify(secondaryClient, never()).call(any());
        verify(callLogger).logAsync(any(), any(), eq("BUDGET_EXCEEDED"));
    }

    @Test
    @DisplayName("缓存命中 → 直接返回缓存结果")
    void testCacheHit() {
        LlmRequest request = buildRequest();
        request.setCacheKey("test-cache-key");

        LlmResponse cachedResp = buildResponse("primary-test-model");
        when(responseCache.get("test-cache-key")).thenReturn(cachedResp);

        LlmResponse response = gateway.complete(request);

        assertTrue(response.isFromCache());
        verify(primaryClient, never()).call(any());
        verify(callLogger).logAsync(any(), any(), eq("CACHE_HIT"));
    }

    @Test
    @DisplayName("缓存未命中 + 主模型成功 → 回填缓存")
    void testCacheBackfill() {
        LlmRequest request = buildRequest();
        request.setCacheKey("new-cache-key");

        when(responseCache.get("new-cache-key")).thenReturn(null);
        when(budgetController.isOverBudget()).thenReturn(false);
        when(primaryClient.call(any())).thenReturn(buildResponse("primary-test-model"));

        gateway.complete(request);

        verify(responseCache).put(eq("new-cache-key"), any(LlmResponse.class));
    }

    @Test
    @DisplayName("FallbackStrategy.NONE + 全部失败 → 抛出异常")
    void testNoFallbackThrowsException() {
        LlmRequest request = buildRequest();
        request.setFallbackStrategy(FallbackStrategy.NONE);

        when(budgetController.isOverBudget()).thenReturn(false);
        when(primaryClient.call(any())).thenThrow(new HttpLlmClient.LlmCallException("down", null));

        assertThrows(HttpLlmClient.LlmCallException.class, () -> gateway.complete(request));
    }
}
