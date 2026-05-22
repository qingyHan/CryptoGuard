package com.crypto.cognition.agent.tool.impl;

import com.crypto.cognition.agent.model.AgentContext;
import com.crypto.cognition.agent.model.Observation;
import com.crypto.cognition.agent.tool.Tool;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;

/**
 * 智能体工具的抽象基类 (AbstractTool)。
 * <p>
 * 提供通用的 Schema 编译、Jackson 数据节点生成与格式化、以及运行审计支持。
 * </p>
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
public abstract class AbstractTool implements Tool {

    protected static final ObjectMapper MAPPER = new ObjectMapper();

    protected final String name;
    protected final String description;
    protected final int costEstimateTokens;
    protected final int latencyP95Ms;
    protected final JsonNode inputSchema;
    protected final JsonNode outputSchema;

    protected AbstractTool(String name, String description, int costEstimateTokens, int latencyP95Ms,
                           String inputSchemaJson, String outputSchemaJson) {
        this.name = name;
        this.description = description;
        this.costEstimateTokens = costEstimateTokens;
        this.latencyP95Ms = latencyP95Ms;
        this.inputSchema = parseSchema(inputSchemaJson);
        this.outputSchema = parseSchema(outputSchemaJson);
    }

    private JsonNode parseSchema(String schemaJson) {
        if (schemaJson == null || schemaJson.isBlank()) {
            return MAPPER.createObjectNode();
        }
        try {
            return MAPPER.readTree(schemaJson);
        } catch (Exception e) {
            log.error("解析工具 [{}] 的 Schema JSON 失败: {}", name, schemaJson, e);
            return MAPPER.createObjectNode();
        }
    }

    @Override
    public String name() {
        return this.name;
    }

    @Override
    public String description() {
        return this.description;
    }

    @Override
    public JsonNode inputSchema() {
        return this.inputSchema;
    }

    @Override
    public JsonNode outputSchema() {
        return this.outputSchema;
    }

    @Override
    public int costEstimateTokens() {
        return this.costEstimateTokens;
    }

    @Override
    public int latencyP95Ms() {
        return this.latencyP95Ms;
    }

    /**
     * 辅助方法：构建成功的观测结果。
     */
    protected Observation success(JsonNode data) {
        return Observation.builder()
                .toolName(this.name)
                .success(true)
                .data(data)
                .build();
    }

    /**
     * 辅助方法：构建失败的观测结果。
     */
    protected Observation fail(String error) {
        return Observation.builder()
                .toolName(this.name)
                .success(false)
                .error(error)
                .build();
    }
}
