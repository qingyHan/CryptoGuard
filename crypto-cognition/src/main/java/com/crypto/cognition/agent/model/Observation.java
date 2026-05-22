package com.crypto.cognition.agent.model;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 工具执行后的结构化观测数据包 (Observation)。
 * 智能体大脑基于此观测数据包进行下一步推理。
 *
 * @author Antigravity
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Observation {

    /**
     * 执行的工具名称
     */
    private String toolName;

    /**
     * 工具执行是否成功
     */
    private boolean success;

    /**
     * 工具返回的结构化业务数据。
     * 若执行失败，该字段通常为 Null 或 Empty 节点。
     */
    private JsonNode data;

    /**
     * 错误信息描述。
     * 若执行成功，该字段为 Null。
     */
    private String error;

    /**
     * 工具实际执行时延 (毫秒)
     */
    private long durationMs;
}
