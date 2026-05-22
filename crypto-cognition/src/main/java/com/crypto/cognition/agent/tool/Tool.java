package com.crypto.cognition.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.crypto.cognition.agent.model.AgentContext;
import com.crypto.cognition.agent.model.Observation;

/**
 * 智能体执行工具的强契约接口。
 * 所有供大语言模型 (LLM) 推理调用的微工具均需实现此接口。
 *
 * @author Antigravity
 */
public interface Tool {

    /**
     * 工具的唯一名称。
     * 必须是 snake_case 格式 (例如: query_kline)，以便 LLM 准确识别。
     *
     * @return 工具名称
     */
    String name();

    /**
     * 工具的功能描述。
     * 详细陈述入参、业务逻辑与返回用途，供 LLM 进行 Reasoning 决策。
     *
     * @return 工具描述
     */
    String description();

    /**
     * 工具的输入参数 Schema。
     * 采用 JSON Schema / OpenAPI 规范格式描述，用于路由层的参数强校验拦截。
     *
     * @return 输入 Schema JSON 节点
     */
    JsonNode inputSchema();

    /**
     * 工具的输出结果 Schema。
     * 采用 JSON Schema 描述，定义执行成功后的返回对象结构。
     *
     * @return 输出 Schema JSON 节点
     */
    JsonNode outputSchema();

    /**
     * 单次调用估算消耗的 Token 数。
     * 用于智能体单次 Session 循环的 Token 强熔断护栏拦截。
     *
     * @return 估算 Token 消耗
     */
    int costEstimateTokens();

    /**
     * 工具执行的 P95 延迟限额 (毫秒)。
     *
     * @return P95 限额时间
     */
    int latencyP95Ms();

    /**
     * 执行具体工具业务逻辑并返回结构化 Observation。
     *
     * @param input 大模型决策传入的参数 (已通过 Schema 预校验)
     * @param ctx   当前智能体 Session 执行护栏上下文
     * @return 结构化观测数据包
     */
    Observation invoke(JsonNode input, AgentContext ctx);
}
