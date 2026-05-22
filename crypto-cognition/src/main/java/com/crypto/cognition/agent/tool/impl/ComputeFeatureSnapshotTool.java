package com.crypto.cognition.agent.tool.impl;

import com.crypto.cognition.agent.model.AgentContext;
import com.crypto.cognition.agent.model.Observation;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.FeatureSource;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 查询最邻近时刻多时间尺度技术指标特征快照的智能体工具。
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
@Component
public class ComputeFeatureSnapshotTool extends AbstractTool {

    private final FeatureSource featureSource;

    public ComputeFeatureSnapshotTool(FeatureSource featureSource) {
        super(
                "compute_feature_snapshot",
                "提取最邻近指定时间点的技术特征指标快照（如RSI, MACD, Trend, Volatility等）。",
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
        this.featureSource = featureSource;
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
            Map<String, Object> snapshot = featureSource.snapshotAt(trigger);
            ObjectNode node = MAPPER.createObjectNode();
            if (snapshot != null && !snapshot.isEmpty()) {
                node.put("rsi", snapshot.get("rsi") != null ? Double.parseDouble(snapshot.get("rsi").toString()) : 0.0);
                node.put("macd", snapshot.get("macd") != null ? Double.parseDouble(snapshot.get("macd").toString()) : 0.0);
                node.put("vol", snapshot.get("vol") != null ? Double.parseDouble(snapshot.get("vol").toString()) : 0.0);
                node.put("trend", (String) snapshot.get("trend"));
                node.put("feature_version", (String) snapshot.get("feature_version"));
                node.put("ts", snapshot.get("ts") != null ? snapshot.get("ts").toString() : null);
                node.put("timeframe", (String) snapshot.get("timeframe"));
            } else {
                node.put("message", "当前交易对在指定时刻没有找到匹配的技术指标快照记录");
            }
            return success(node);
        } catch (Exception e) {
            log.error("工具 compute_feature_snapshot 执行失败: symbol={}, error={}", symbol, e.getMessage(), e);
            return fail("获取技术指标快照发生异常: " + e.getMessage());
        }
    }
}
