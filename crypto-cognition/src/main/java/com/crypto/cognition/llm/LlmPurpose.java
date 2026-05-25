package com.crypto.cognition.llm;

/**
 * LLM 调用目的枚举。
 * <p>用于预算分桶、审计追踪与降级策略选择。</p>
 */
public enum LlmPurpose {

    /** Why-Engine 因果叙事生成 */
    WHY_ENGINE("why_engine", 3000),

    /** Agent 规划器推理 */
    AGENT_PLANNER("agent_planner", 30000),

    /** 日报/周报生成 */
    REPORT_WRITER("report_writer", 50000),

    /** DQ 因果自愈诊断 */
    DQ_DIAGNOSTIC("dq_diagnostic", 2000),

    /** Ops 故障归因智能体诊断 */
    OPS_DIAGNOSTIC("ops_diagnostic", 4000);

    private final String code;
    private final int defaultBudgetTokens;

    LlmPurpose(String code, int defaultBudgetTokens) {
        this.code = code;
        this.defaultBudgetTokens = defaultBudgetTokens;
    }

    /** 获取用于日志和审计的编码 */
    public String getCode() {
        return code;
    }

    /** 获取该用途的默认 Token 预算上限 */
    public int getDefaultBudgetTokens() {
        return defaultBudgetTokens;
    }
}
