package com.crypto.cognition.agent.tool.impl;

import com.crypto.cognition.agent.model.AgentContext;
import com.crypto.cognition.agent.model.Observation;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * 查询 ClickHouse 中历史套利报警记录的智能体工具。
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
@Component
public class QueryAlertsTool extends AbstractTool {

    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private final JdbcTemplate clickHouseJdbcTemplate;

    public QueryAlertsTool(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        super(
                "query_alerts",
                "查询 ClickHouse 数据库中历史触发的套利及异常告警明细。便于回溯历史异动模式。",
                50,
                300,
                "{" +
                "  \"type\": \"object\"," +
                "  \"properties\": {" +
                "    \"symbol\": {\"type\": \"string\"}," +
                "    \"recent_hours\": {\"type\": \"integer\", \"minimum\": 1, \"maximum\": 168}," +
                "    \"limit\": {\"type\": \"integer\", \"minimum\": 1, \"maximum\": 100}" +
                "  }," +
                "  \"required\": [\"symbol\", \"recent_hours\", \"limit\"]" +
                "}",
                "{}"
        );
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    @Override
    public Observation invoke(JsonNode input, AgentContext ctx) {
        String symbol = input.get("symbol").asText();
        int recentHours = input.get("recent_hours").asInt();
        int limit = input.get("limit").asInt();

        LocalDateTime cutoffTime = ctx.getBaseTime().minusHours(recentHours);
        String cutoffStr = cutoffTime.format(DATE_FORMATTER);

        String sql = "SELECT symbol, detected_at, spread_pct, duration_ms, low_exchange, high_exchange " +
                "FROM ads_arbitrage_alerts " +
                "WHERE symbol = ? " +
                "  AND detected_at >= toDateTime(?) " +
                "ORDER BY detected_at DESC LIMIT ?";

        try {
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(sql, symbol, cutoffStr, limit);
            ArrayNode arrayNode = MAPPER.createArrayNode();
            for (Map<String, Object> row : rows) {
                ObjectNode node = MAPPER.createObjectNode();
                node.put("symbol", (String) row.get("symbol"));
                node.put("detected_at", row.get("detected_at") != null ? row.get("detected_at").toString() : null);
                node.put("spread_pct", row.get("spread_pct") != null ? Double.parseDouble(row.get("spread_pct").toString()) : 0.0);
                node.put("duration_ms", row.get("duration_ms") != null ? Long.parseLong(row.get("duration_ms").toString()) : 0L);
                node.put("low_exchange", (String) row.get("low_exchange"));
                node.put("high_exchange", (String) row.get("high_exchange"));
                arrayNode.add(node);
            }
            return success(arrayNode);
        } catch (Exception e) {
            log.error("工具 query_alerts 执行失败: symbol={}, error={}", symbol, e.getMessage(), e);
            return fail("查询历史告警记录发生异常: " + e.getMessage());
        }
    }
}
