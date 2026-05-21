package com.crypto.cognition.llm;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * LLM 调用响应对象。
 * <p>
 * 包含模型返回的文本内容、使用的模型标识、Token 计量、延迟指标，
 * 以及是否命中缓存和是否使用了降级链。
 * </p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LlmResponse {

    /** 模型生成的文本内容 */
    private String content;

    /** 实际使用的模型标识（如 claude-sonnet-4-6） */
    private String model;

    /** 输入 Token 数 */
    private int tokensIn;

    /** 输出 Token 数 */
    private int tokensOut;

    /** 调用延迟（毫秒） */
    private long latencyMs;

    /** 调用关联 ID */
    private String correlationId;

    /** 是否命中缓存 */
    @Builder.Default
    private boolean fromCache = false;

    /** 是否使用了降级链（非主模型） */
    @Builder.Default
    private boolean fallbackUsed = false;

    /**
     * 创建一个模板降级响应（零 LLM 成本）。
     *
     * @param templateContent 模板生成的文本内容
     * @param correlationId   关联 ID
     * @return 模板降级响应
     */
    public static LlmResponse templateFallback(String templateContent, String correlationId) {
        return LlmResponse.builder()
                .content(templateContent)
                .model("local-template")
                .tokensIn(0)
                .tokensOut(0)
                .latencyMs(0)
                .correlationId(correlationId)
                .fromCache(false)
                .fallbackUsed(true)
                .build();
    }
}
