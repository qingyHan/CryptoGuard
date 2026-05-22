package com.crypto.cognition.agent.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
2.0.0 智能体 ReAct 推理步骤模型 (ChatStep)。
 * 记录 Thoughts -> Action -> Observation 链条中的单步详情，供前端多步展开风控推理流解析。
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChatStep {

    /**
     * 步骤序号 (1-indexed)
     */
    private int stepNumber;

    /**
     * 当前步骤的内心思考 Thought
     */
    private String thought;

    /**
     * 当前步骤决定的 Action 工具名称
     */
    private String action;

    /**
     * 传递给工具的 JSON 字符串入参
     */
    private String actionInput;

    /**
     * 工具返回给智能体的 Observation 观测结果
     */
    private String observation;

    /**
     * 本步骤的耗时 (毫秒)
     */
    private long durationMs;
}
