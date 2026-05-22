package com.crypto.cognition.agent.tool.impl;

import com.crypto.cognition.agent.model.AgentContext;
import com.crypto.cognition.agent.model.Observation;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 获取当前推理基准时间戳的智能体工具。
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
@Component
public class GetNowTool extends AbstractTool {

    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public GetNowTool() {
        super(
                "get_now",
                "获取当前推理的基准时间戳（格式: yyyy-MM-dd HH:mm:ss），供智能体在做多时间窗口对齐与范围比对时作为基准参照。",
                10,
                50,
                "{" +
                "  \"type\": \"object\"," +
                "  \"properties\": {}" +
                "}",
                "{}"
        );
    }

    @Override
    public Observation invoke(JsonNode input, AgentContext ctx) {
        try {
            LocalDateTime baseTime = ctx.getBaseTime() != null ? ctx.getBaseTime() : LocalDateTime.now();
            ObjectNode node = MAPPER.createObjectNode();
            node.put("now", baseTime.format(DATE_FORMATTER));
            node.put("timestamp_millis", java.sql.Timestamp.valueOf(baseTime).getTime());
            return success(node);
        } catch (Exception e) {
            log.error("工具 get_now 执行失败: error={}", e.getMessage(), e);
            return fail("获取当前时间发生异常: " + e.getMessage());
        }
    }
}
