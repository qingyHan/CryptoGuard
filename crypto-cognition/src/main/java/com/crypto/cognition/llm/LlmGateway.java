package com.crypto.cognition.llm;

/**
 * LLM 网关接口 — 认知层唯一的 LLM 调用入口。
 * <p>
 * 所有对大语言模型的调用必须通过本接口，不允许绕过。
 * 具体实现负责：
 * <ul>
 *   <li>缓存查询与回填</li>
 *   <li>预算检查与扣减</li>
 *   <li>多级降级（primary → secondary → template）</li>
 *   <li>审计日志写入</li>
 * </ul>
 * </p>
 *
 * @see LlmRequest
 * @see LlmResponse
 */
public interface LlmGateway {

    /**
     * 执行一次 LLM 调用。
     * <p>
     * 内部流程：
     * <ol>
     *   <li>检查缓存（如果 cacheKey 不为 null）</li>
     *   <li>检查 Token 预算</li>
     *   <li>调用主模型</li>
     *   <li>失败时按 fallbackStrategy 降级</li>
     *   <li>写入审计日志</li>
     *   <li>回填缓存</li>
     * </ol>
     * </p>
     *
     * @param request 调用请求
     * @return 调用响应（永不为 null；最坏情况返回模板降级响应）
     */
    LlmResponse complete(LlmRequest request);
}
