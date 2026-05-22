package com.crypto.cognition.agent.tool.impl;

import com.crypto.cognition.agent.model.AgentContext;
import com.crypto.cognition.agent.model.Observation;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.ModelPredictionSource;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 查询最邻近时刻深度学习或量化决策模型预测信号的智能体工具。
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
@Component
public class GetModelPredictionTool extends AbstractTool {

    private final ModelPredictionSource modelPredictionSource;

    public GetModelPredictionTool(ModelPredictionSource modelPredictionSource) {
        super(
                "get_model_prediction",
                "读取最临近当前时刻的机器学习/套利规则模型所产出的预测信号及行动推荐（包含置信度评分、安全门判定等）。",
                50,
                300,
                "{" +
                "  \"type\": \"object\"," +
                "  \"properties\": {" +
                "    \"symbol\": {\"type\": \"string\"}" +
                "  }," +
                "  \"required\": [\"symbol\"]" +
                "}",
                "{}"
        );
        this.modelPredictionSource = modelPredictionSource;
    }

    @Override
    public Observation invoke(JsonNode input, AgentContext ctx) {
        String symbol = input.get("symbol").asText();

        // 构造虚拟 MarketEvent 传入 SPI
        MarketEvent trigger = MarketEvent.builder()
                .eventId(ctx.getCorrelationId())
                .symbol(symbol)
                .triggerTime(ctx.getBaseTime())
                .build();

        try {
            Map<String, Object> pred = modelPredictionSource.predictionAt(trigger);
            ObjectNode node = MAPPER.createObjectNode();
            if (pred != null && !pred.isEmpty()) {
                node.put("model_name", (String) pred.get("model_name"));
                node.put("signal", (String) pred.get("signal"));
                node.put("score", pred.get("score") != null ? Double.parseDouble(pred.get("score").toString()) : 0.0);
                node.put("gate_status", (String) pred.get("gate_status"));
                node.put("gate_action", (String) pred.get("gate_action"));
                node.put("recommendation_status", (String) pred.get("recommendation_status"));
                node.put("model_version", (String) pred.get("model_version"));
                node.put("feature_version", (String) pred.get("feature_version"));
                node.put("ts", pred.get("ts") != null ? pred.get("ts").toString() : null);
                node.put("timeframe", (String) pred.get("timeframe"));
            } else {
                node.put("message", "当前交易对在指定时刻没有找到匹配的模型预测信号记录");
            }
            return success(node);
        } catch (Exception e) {
            log.error("工具 get_model_prediction 执行失败: symbol={}, error={}", symbol, e.getMessage(), e);
            return fail("获取模型预测信号发生异常: " + e.getMessage());
        }
    }
}
