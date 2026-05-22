package com.crypto.cognition.agent.tool.impl;

import com.crypto.cognition.agent.model.AgentContext;
import com.crypto.cognition.agent.model.Observation;
import com.fasterxml.jackson.databind.JsonNode;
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
 * 查询指定交易对套利事件统计特征汇总的智能体工具。
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
@Component
public class QueryArbitrageEventsTool extends AbstractTool {

    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private final JdbcTemplate clickHouseJdbcTemplate;

    public QueryArbitrageEventsTool(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        super(
                "query_arbitrage_events",
                "查询 ClickHouse 数据库中指定交易对的套利事件汇总统计数据（如频率、平均与最大价差、持续时长等）。",
                50,
                300,
                "{" +
                "  \"type\": \"object\"," +
                "  \"properties\": {" +
                "    \"symbol\": {\"type\": \"string\"}," +
                "    \"recent_hours\": {\"type\": \"integer\", \"minimum\": 1, \"maximum\": 168}" +
                "  }," +
                "  \"required\": [\"symbol\", \"recent_hours\"]" +
                "}",
                "{}"
        );
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    @Override
    public Observation invoke(JsonNode input, AgentContext ctx) {
        String symbol = input.get("symbol").asText();
        int recentHours = input.get("recent_hours").asInt();

        LocalDateTime cutoffTime = ctx.getBaseTime().minusHours(recentHours);
        String cutoffStr = cutoffTime.format(DATE_FORMATTER);

        String sql = "SELECT " +
                "  count() AS alert_count, " +
                "  avg(spread_pct) * 100 AS avg_spread_pct, " +
                "  max(spread_pct) * 100 AS max_spread_pct, " +
                "  avg(duration_ms) AS avg_duration_ms, " +
                "  max(duration_ms) AS max_duration_ms " +
                "FROM ads_arbitrage_alerts " +
                "WHERE symbol = ? " +
                "  AND detected_at >= toDateTime(?)";

        try {
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(sql, symbol, cutoffStr);
            ObjectNode resultNode = MAPPER.createObjectNode();

            if (!rows.isEmpty() && rows.get(0).get("alert_count") != null && Long.parseLong(rows.get(0).get("alert_count").toString()) > 0) {
                Map<String, Object> summary = rows.get(0);
                resultNode.put("symbol", symbol);
                resultNode.put("alert_count", Long.parseLong(summary.get("alert_count").toString()));
                resultNode.put("avg_spread_pct", summary.get("avg_spread_pct") != null ? Double.parseDouble(summary.get("avg_spread_pct").toString()) : 0.0);
                resultNode.put("max_spread_pct", summary.get("max_spread_pct") != null ? Double.parseDouble(summary.get("max_spread_pct").toString()) : 0.0);
                resultNode.put("avg_duration_ms", summary.get("avg_duration_ms") != null ? Double.parseDouble(summary.get("avg_duration_ms").toString()) : 0.0);
                resultNode.put("max_duration_ms", summary.get("max_duration_ms") != null ? Long.parseLong(summary.get("max_duration_ms").toString()) : 0L);
            } else {
                resultNode.put("symbol", symbol);
                resultNode.put("alert_count", 0L);
                resultNode.put("avg_spread_pct", 0.0);
                resultNode.put("max_spread_pct", 0.0);
                resultNode.put("avg_duration_ms", 0.0);
                resultNode.put("max_duration_ms", 0L);
            }

            return success(resultNode);
        } catch (Exception e) {
            log.error("工具 query_arbitrage_events 执行失败: symbol={}, error={}", symbol, e.getMessage(), e);
            return fail("查询套利事件统计发生异常: " + e.getMessage());
        }
    }
}
