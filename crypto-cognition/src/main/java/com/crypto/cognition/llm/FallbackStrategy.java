package com.crypto.cognition.llm;

/**
 * LLM 降级策略枚举。
 */
public enum FallbackStrategy {

    /** 降级到更小的模型 */
    SMALLER_MODEL,

    /** 降级到本地模板叙事（零 LLM 成本） */
    TEMPLATE,

    /** 不降级，直接抛出异常 */
    NONE
}
