package com.crypto.cognition.agent.tool.impl;

import com.crypto.cognition.agent.model.AgentContext;
import com.crypto.cognition.agent.model.Observation;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.KlineSource;
import com.crypto.common.entity.KlineData;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 查询指定交易对在指定时间窗口前后的 1m 级高精 K 线蜡烛图明细的智能体工具。
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
@Component
public class QueryKlineTool extends AbstractTool {

    private final KlineSource klineSource;

    public QueryKlineTool(KlineSource klineSource) {
        super(
                "query_kline",
                "抓取指定交易对在触发时刻前后的 1m 级高精 K 线蜡烛图明细。用于趋势分析与价格偏离测量。",
                100,
                800,
                "{" +
                "  \"type\": \"object\"," +
                "  \"properties\": {" +
                "    \"symbol\": {\"type\": \"string\"}," +
                "    \"before_minutes\": {\"type\": \"integer\", \"minimum\": 0, \"maximum\": 120}," +
                "    \"after_minutes\": {\"type\": \"integer\", \"minimum\": 0, \"maximum\": 120}" +
                "  }," +
                "  \"required\": [\"symbol\", \"before_minutes\", \"after_minutes\"]" +
                "}",
                "{}"
        );
        this.klineSource = klineSource;
    }

    @Override
    public Observation invoke(JsonNode input, AgentContext ctx) {
        String symbol = input.get("symbol").asText();
        int beforeMinutes = input.get("before_minutes").asInt();
        int afterMinutes = input.get("after_minutes").asInt();

        // 构造虚拟 MarketEvent 传入 SPI
        MarketEvent trigger = MarketEvent.builder()
                .eventId(ctx.getCorrelationId())
                .symbol(symbol)
                .triggerTime(ctx.getBaseTime())
                .build();

        try {
            List<KlineData> klines = klineSource.windowAround(trigger, beforeMinutes, afterMinutes);
            ArrayNode arrayNode = MAPPER.createArrayNode();
            for (KlineData k : klines) {
                ObjectNode node = MAPPER.createObjectNode();
                node.put("openTime", k.getOpenTime() != null ? k.getOpenTime().toString() : null);
                node.put("closeTime", k.getCloseTime() != null ? k.getCloseTime().toString() : null);
                node.put("open", k.getOpen());
                node.put("high", k.getHigh());
                node.put("low", k.getLow());
                node.put("close", k.getClose());
                node.put("volume", k.getVolume());
                arrayNode.add(node);
            }
            return success(arrayNode);
        } catch (Exception e) {
            log.error("工具 query_kline 执行失败: symbol={}, error={}", symbol, e.getMessage(), e);
            return fail("查询K线数据发生异常: " + e.getMessage());
        }
    }
}
