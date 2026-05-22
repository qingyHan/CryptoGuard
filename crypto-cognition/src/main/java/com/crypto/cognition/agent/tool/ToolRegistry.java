package com.crypto.cognition.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.crypto.cognition.agent.model.AgentContext;
import com.crypto.cognition.agent.model.Observation;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 智能体工具总线注册中心 (ToolRegistry)。
 * 负责自动扫描、装配系统内所有实现的 `Tool` 微工具，并在模型分发调用前，
 * 执行强校验、防幻觉拦截，以及统一的运行时异常兜底护栏。
 *
 * @author Antigravity
 */
@Slf4j
@Component
public class ToolRegistry {

    private final Map<String, Tool> registry = new HashMap<>();

    /**
     * 基于 Spring 的自动依赖注入。
     * 会自动扫描并注入容器中所有实现了 `Tool` 接口的 Bean。
     *
     * @param tools 容器中的微工具列表
     */
    @Autowired
    public ToolRegistry(List<Tool> tools) {
        if (tools != null) {
            for (Tool tool : tools) {
                register(tool);
            }
        }
    }

    /**
     * 手动注册微工具（主要用于单元测试和 Mocking 环境）。
     *
     * @param tool 工具实例
     */
    public void register(Tool tool) {
        if (tool == null) {
            return;
        }
        String name = tool.name();
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("工具名称不得为空");
        }
        registry.put(name, tool);
        log.info("智能体微工具注册成功: [{}] - {}", name, tool.description());
    }

    /**
     * 获取指定名称的工具实例。
     *
     * @param name 工具的 snake_case 名称
     * @return 匹配的工具 Optional
     */
    public Optional<Tool> getTool(String name) {
        return Optional.ofNullable(registry.get(name));
    }

    /**
     * 获取所有注册的工具映射表。
     *
     * @return 工具映射表
     */
    public Map<String, Tool> getRegistry() {
        return new HashMap<>(registry);
    }

    /**
     * 统一分发调用智能体微工具。
     * 在调用前会执行严格的 JSON Schema 强校验拦截。
     *
     * @param name  工具唯一名称
     * @param input 模型传入的入参 JSON
     * @param ctx   当前 Session 上下文护栏
     * @return 结构化的观测 Observation 包
     */
    public Observation invoke(String name, JsonNode input, AgentContext ctx) {
        long startTime = System.currentTimeMillis();
        Tool tool = registry.get(name);

        // 1. 拦截未注册的非法工具
        if (tool == null) {
            log.warn("智能体试图调用不存在的工具: [{}]", name);
            return Observation.builder()
                    .toolName(name)
                    .success(false)
                    .error(String.format("Tool [%s] not found in ToolRegistry.", name))
                    .durationMs(System.currentTimeMillis() - startTime)
                    .build();
        }

        log.debug("准备调用微工具 [{}]，入参: {}, correlationId: {}", name, input, ctx.getCorrelationId());

        // 2. 强校验：使用 JsonSchemaValidator 进行输入 Schema 拦截
        List<String> schemaErrors = JsonSchemaValidator.validate(tool.inputSchema(), input);
        if (!schemaErrors.isEmpty()) {
            String errorMsg = "Input schema validation failed: " + String.join("; ", schemaErrors);
            log.warn("工具 [{}] 输入参数校验被拦截: {}", name, errorMsg);
            return Observation.builder()
                    .toolName(name)
                    .success(false)
                    .error(errorMsg)
                    .durationMs(System.currentTimeMillis() - startTime)
                    .build();
        }

        // 3. 执行工具业务逻辑，辅以强力运行时 Runtime 异常兜底护栏
        try {
            Observation observation = tool.invoke(input, ctx);
            long duration = System.currentTimeMillis() - startTime;
            if (observation != null) {
                observation.setDurationMs(duration);
                // 打印响应审计日志
                if (observation.isSuccess()) {
                    log.debug("工具 [{}] 执行成功，耗时: {}ms", name, duration);
                } else {
                    log.warn("工具 [{}] 执行失败，业务错误: {}, 耗时: {}ms", name, observation.getError(), duration);
                }
                return observation;
            } else {
                return Observation.builder()
                        .toolName(name)
                        .success(false)
                        .error("Tool invoked but returned null observation.")
                        .durationMs(duration)
                        .build();
            }
        } catch (Exception e) {
            long duration = System.currentTimeMillis() - startTime;
            log.error("工具 [{}] 发生未捕获运行时异常: {}", name, e.getMessage(), e);
            return Observation.builder()
                    .toolName(name)
                    .success(false)
                    .error(String.format("Runtime exception in tool [%s]: %s", name, e.getMessage()))
                    .durationMs(duration)
                    .build();
        }
    }
}
