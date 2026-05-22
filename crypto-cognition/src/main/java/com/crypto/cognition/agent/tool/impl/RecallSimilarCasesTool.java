package com.crypto.cognition.agent.tool.impl;

import com.crypto.cognition.agent.model.AgentContext;
import com.crypto.cognition.agent.model.Observation;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.CaseLibrarySource;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 召回与当前行情相似历史案例的智能体工具。
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
@Component
public class RecallSimilarCasesTool extends AbstractTool {

    private final CaseLibrarySource caseLibrarySource;

    public RecallSimilarCasesTool(CaseLibrarySource caseLibrarySource) {
        super(
                "recall_similar_cases",
                "使用高维向量余弦相似度，从案例库召回与当前触发模式最相似的 K 个已完成回标历史案例明细（包含收益率、最大回撤等）。",
                120,
                400,
                "{" +
                "  \"type\": \"object\"," +
                "  \"properties\": {" +
                "    \"symbol\": {\"type\": \"string\"}," +
                "    \"k\": {\"type\": \"integer\", \"minimum\": 1, \"maximum\": 10}" +
                "  }," +
                "  \"required\": [\"symbol\", \"k\"]" +
                "}",
                "{}"
        );
        this.caseLibrarySource = caseLibrarySource;
    }

    @Override
    public Observation invoke(JsonNode input, AgentContext ctx) {
        String symbol = input.get("symbol").asText();
        int k = input.get("k").asInt();

        // 构造虚拟 MarketEvent 传入 SPI
        MarketEvent trigger = MarketEvent.builder()
                .eventId(ctx.getCorrelationId())
                .symbol(symbol)
                .triggerTime(ctx.getBaseTime())
                .build();

        try {
            List<Map<String, Object>> similarCases = caseLibrarySource.recallTop(trigger, k);
            ArrayNode arrayNode = MAPPER.createArrayNode();
            for (Map<String, Object> r : similarCases) {
                ObjectNode node = MAPPER.createObjectNode();
                node.put("case_id", (String) r.get("case_id"));
                node.put("symbol", (String) r.get("symbol"));
                node.put("trigger_time", (String) r.get("trigger_time"));
                node.put("event_type", (String) r.get("event_type"));
                node.put("message", (String) r.get("message"));
                node.put("similarity", r.get("similarity") != null ? Double.parseDouble(r.get("similarity").toString()) : 0.0);
                node.put("post_return_30m", r.get("post_return_30m") != null ? Double.parseDouble(r.get("post_return_30m").toString()) : null);
                node.put("post_return_2h", r.get("post_return_2h") != null ? Double.parseDouble(r.get("post_return_2h").toString()) : null);
                node.put("max_drawdown_30m", r.get("max_drawdown_30m") != null ? Double.parseDouble(r.get("max_drawdown_30m").toString()) : null);
                node.put("max_drawdown_2h", r.get("max_drawdown_2h") != null ? Double.parseDouble(r.get("max_drawdown_2h").toString()) : null);
                arrayNode.add(node);
            }
            return success(arrayNode);
        } catch (Exception e) {
            log.error("工具 recall_similar_cases 执行失败: symbol={}, error={}", symbol, e.getMessage(), e);
            return fail("召回相似历史案例发生异常: " + e.getMessage());
        }
    }
}
