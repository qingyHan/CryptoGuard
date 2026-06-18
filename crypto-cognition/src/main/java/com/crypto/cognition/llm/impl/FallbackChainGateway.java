package com.crypto.cognition.llm.impl;

import com.crypto.cognition.llm.*;
import com.crypto.cognition.logging.LlmCallLogger;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 三层降级链 LLM 网关实现。
 * <p>
 * 实现 {@link LlmGateway} 接口，按如下顺序尝试调用：
 * <ol>
 *   <li><b>Primary</b>：高能力模型 — 复杂推理</li>
 *   <li><b>Secondary</b>：轻量模型 — 简单推理</li>
 *   <li><b>Tertiary</b>：本地模板叙事 — 零 LLM 成本</li>
 * </ol>
 * </p>
 *
 * <p>降级条件：上一层返回 429 / 5xx / 超时 / 预算超限。</p>
 *
 * @see BudgetController
 * @see ResponseCache
 * @see LlmCallLogger
 */
@Slf4j
@Service
@Deprecated(since = "3.0.0") // Python sidecar migration — see plandoc/ADR-002
public class FallbackChainGateway implements LlmGateway {

    private final HttpLlmClient primaryClient;
    private final HttpLlmClient secondaryClient;
    private final BudgetController budgetController;
    private final ResponseCache responseCache;
    private final LlmCallLogger callLogger;

    /**
     * 构造降级链网关。
     *
     * @param primaryClient   主模型客户端
     * @param secondaryClient 降级模型客户端
     * @param budgetController Token 预算控制器
     * @param responseCache   响应缓存
     * @param callLogger      审计日志记录器
     */
    @Deprecated(since = "3.0.0")
    public FallbackChainGateway(@org.springframework.beans.factory.annotation.Qualifier("primaryClient") HttpLlmClient primaryClient,
                                @org.springframework.beans.factory.annotation.Qualifier("secondaryClient") HttpLlmClient secondaryClient,
                                BudgetController budgetController,
                                ResponseCache responseCache,
                                LlmCallLogger callLogger) {
        this.primaryClient = primaryClient;
        this.secondaryClient = secondaryClient;
        this.budgetController = budgetController;
        this.responseCache = responseCache;
        this.callLogger = callLogger;
    }

    @Override
    @Deprecated(since = "3.0.0")
    public LlmResponse complete(LlmRequest request) {
        // 步骤 1：检查缓存
        if (request.getCacheKey() != null) {
            LlmResponse cached = responseCache.get(request.getCacheKey());
            if (cached != null) {
                log.debug("LLM 缓存命中，关联ID: {}，缓存键: {}", request.getCorrelationId(), request.getCacheKey());
                cached.setCorrelationId(request.getCorrelationId());
                cached.setFromCache(true);
                callLogger.logAsync(request, cached, "CACHE_HIT");
                return cached;
            }
        }

        // 步骤 2：检查预算 — 超限直接降级到模板
        if (budgetController.isOverBudget()) {
            log.warn("Token 预算已超限，强制降级到本地模板，关联ID: {}", request.getCorrelationId());
            LlmResponse templateResp = LlmResponse.templateFallback(
                    generateTemplateFallback(request), request.getCorrelationId());
            callLogger.logAsync(request, templateResp, "BUDGET_EXCEEDED");
            return templateResp;
        }

        // 步骤 3：尝试主模型
        try {
            LlmResponse response = primaryClient.call(request);
            budgetController.recordUsage(response.getTokensIn() + response.getTokensOut());
            callLogger.logAsync(request, response, "SUCCESS");

            // 回填缓存
            if (request.getCacheKey() != null) {
                responseCache.put(request.getCacheKey(), response);
            }
            return response;
        } catch (Exception primaryEx) {
            log.warn("主模型 [{}] 调用失败，尝试降级到 secondary，关联ID: {}: {}",
                    primaryClient.getModelId(), request.getCorrelationId(), primaryEx.getMessage());
        }

        // 步骤 4：尝试降级模型
        if (request.getFallbackStrategy() != FallbackStrategy.NONE
                && secondaryClient != null
                && secondaryClient.isConfigured()) {
            try {
                LlmResponse response = secondaryClient.call(request);
                response.setFallbackUsed(true);
                budgetController.recordUsage(response.getTokensIn() + response.getTokensOut());
                callLogger.logAsync(request, response, "FALLBACK_SECONDARY");

                if (request.getCacheKey() != null) {
                    responseCache.put(request.getCacheKey(), response);
                }
                return response;
            } catch (Exception secondaryEx) {
                log.warn("降级模型 [{}] 调用也失败，降级到本地模板，关联ID: {}: {}",
                        secondaryClient.getModelId(), request.getCorrelationId(), secondaryEx.getMessage());
            }
        } else if (request.getFallbackStrategy() != FallbackStrategy.NONE) {
            log.info("secondary LLM 未完整配置，跳过备用模型，关联ID: {}", request.getCorrelationId());
        }

        // 步骤 5：最终降级 — 本地模板
        if (request.getFallbackStrategy() == FallbackStrategy.NONE) {
            throw new HttpLlmClient.LlmCallException(
                    "所有 LLM 调用均失败且降级策略为 NONE，关联ID: " + request.getCorrelationId(), null);
        }

        LlmResponse templateResp = LlmResponse.templateFallback(
                generateTemplateFallback(request), request.getCorrelationId());
        callLogger.logAsync(request, templateResp, "FALLBACK_TEMPLATE");
        return templateResp;
    }

    /**
     * 生成模板降级的叙事内容。
     * <p>
     * 当所有 LLM 模型均不可用时，使用本地模板生成最基本的因果叙事。
     * 模板中不包含 LLM 推理，仅提供结构化的数据摘要。
     * </p>
     */
    private String generateTemplateFallback(LlmRequest request) {
        String purpose = request.getPurpose() != null ? request.getPurpose().getCode() : "unknown";
        return String.format(
                "[模板降级响应] 目的: %s | 由于 LLM 服务不可用，当前仅提供数据摘要。" +
                "详细分析将在 LLM 服务恢复后自动重新生成。关联ID: %s",
                purpose, request.getCorrelationId());
    }
}
