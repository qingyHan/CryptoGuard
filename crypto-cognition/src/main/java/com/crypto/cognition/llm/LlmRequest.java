package com.crypto.cognition.llm;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

/**
 * LLM 调用请求对象。
 * <p>
 * 封装了一次 LLM 调用所需的全部参数，包括系统提示、用户消息、
 * Token 预算、温度、缓存策略和降级策略。
 * </p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LlmRequest {

    /** 调用目的（用于预算分桶与审计） */
    private LlmPurpose purpose;

    /** 系统提示词 */
    private String systemPrompt;

    /** 用户消息 */
    private String userMessage;

    /** Token 预算上限（0 表示使用 purpose 的默认值） */
    @Builder.Default
    private int budgetTokens = 0;

    /** 生成温度，取值 [0, 2]，默认 0.3（偏确定性） */
    @Builder.Default
    private double temperature = 0.3;

    /** 缓存键（可选，不为 null 时启用缓存） */
    private String cacheKey;

    /** 降级策略 */
    @Builder.Default
    private FallbackStrategy fallbackStrategy = FallbackStrategy.SMALLER_MODEL;

    /** 调用关联 ID（用于链路追踪） */
    @Builder.Default
    private String correlationId = UUID.randomUUID().toString();

    /**
     * 获取生效的 Token 预算。
     * 若 budgetTokens 为 0，则使用 purpose 的默认预算。
     *
     * @return 生效的 Token 预算
     */
    public int getEffectiveBudget() {
        return budgetTokens > 0 ? budgetTokens : (purpose != null ? purpose.getDefaultBudgetTokens() : 3000);
    }
}
