package com.crypto.cognition.agent.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 智能体单次推理 Session 的护栏上下文 (AgentContext)。
 * 包含单次推理 Session 的核心标识、元数据及安全护栏规则。
 *
 * @author Antigravity
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AgentContext {

    /**
     * 调用关联追踪 ID
     */
    private String correlationId;

    /**
     * 当前分析的交易对符号 (例如: BTCUSDT)
     */
    private String symbol;

    /**
     * 推理的基准时间戳。
     * 支持回测虚拟时间轴与真实时间轴的对齐。
     */
    private LocalDateTime baseTime;

    /**
     * 单次 Session 允许的最大推理步数。
     * 硬断流安全阈值限制。
     */
    private int maxSteps;

    /**
     * 单次 Session 限制消耗的 Token 预算。
     */
    private int tokenBudget;
}
