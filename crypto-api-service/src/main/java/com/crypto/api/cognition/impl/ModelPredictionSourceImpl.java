package com.crypto.api.cognition.impl;

import com.crypto.api.support.JdbcTimes;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.ModelPredictionSource;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 机器学习模型预测信号的 SPI 接口实现类。
 * <p>
 * 用于在事件发生时刻，从 ClickHouse 查询该时刻最新的模型预测决策、推荐动作与评分。
 * </p>
 *
 */
@Slf4j
@Service
public class ModelPredictionSourceImpl implements ModelPredictionSource {

    private static final DateTimeFormatter CLICKHOUSE_DATETIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    private final JdbcTemplate clickHouseJdbcTemplate;

    public ModelPredictionSourceImpl(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    /**
     * 获取最邻近指定事件触发时刻的模型预测信号详情。
     *
     * @param trigger 触发事件
     * @return 包含模型预测分值、方向、版本的 Map 结构，若无数据则返回空 Map
     */
    @Override
    public Map<String, Object> predictionAt(MarketEvent trigger) {
        if (trigger == null) {
            log.warn("模型预测抓取拦截：触发事件(MarketEvent)为 null");
            return Collections.emptyMap();
        }

        String symbol = trigger.getSymbol();
        LocalDateTime triggerTime = trigger.getTriggerTime();

        if (symbol == null || symbol.isBlank() || triggerTime == null) {
            log.warn("模型预测抓取拦截：交易对或触发时间无效。symbol={}, triggerTime={}", symbol, triggerTime);
            return Collections.emptyMap();
        }

        String timeStr = toClickHouseDateTime(triggerTime);
        log.debug("开始抓取模型预测信号：交易对={}, 截止时间={}", symbol, timeStr);

        String sql = "SELECT model_name, signal, score, gate_status, gate_action, recommendation_status, " +
                "model_version, feature_version, decided_at AS ts, timeframe " +
                "FROM ads_model_active_decision " +
                "WHERE std_symbol = ? " +
                "  AND decided_at <= toDateTime64(?, 3, 'UTC') " +
                "ORDER BY decided_at DESC, decision_id DESC LIMIT 1";

        List<Map<String, Object>> rows = clickHouseJdbcTemplate.query(
                sql,
                (rs, rowNum) -> {
                    Map<String, Object> map = new LinkedHashMap<>();
                    map.put("symbol", symbol);
                    map.put("model_name", rs.getString("model_name"));
                    map.put("signal", rs.getString("signal"));
                    map.put("score", rs.getBigDecimal("score"));
                    // 此历史读模型没有保存评分语义，不能按名称推断为概率或当前模型的方向分数。
                    map.put("score_semantics", "UNKNOWN");
                    map.put("gate_status", rs.getString("gate_status"));
                    map.put("gate_action", rs.getString("gate_action"));
                    map.put("recommendation_status", rs.getString("recommendation_status"));
                    map.put("model_version", rs.getString("model_version"));
                    map.put("feature_version", rs.getString("feature_version"));
                    LocalDateTime observedAt = JdbcTimes.utcDateTime(rs, "ts");
                    map.put("ts", observedAt == null ? null : observedAt.toInstant(ZoneOffset.UTC).toString());
                    map.put("timeframe", rs.getString("timeframe"));
                    map.put("source", "ads_model_active_decision");
                    map.put("provenance", "DERIVED");
                    return map;
                },
                symbol,
                timeStr
        );

        if (rows.isEmpty()) {
            log.info("未抓取到模型预测信号：交易对={}, 截止时间={}", symbol, timeStr);
            return Collections.emptyMap();
        }

        Map<String, Object> result = rows.get(0);
        log.info("成功抓取模型预测信号：交易对={}, ts={}, model_name={}, score={}",
                symbol, result.get("ts"), result.get("model_name"), result.get("score"));
        return result;
    }

    private String toClickHouseDateTime(LocalDateTime value) {
        return value.truncatedTo(ChronoUnit.MILLIS).format(CLICKHOUSE_DATETIME_FORMATTER);
    }
}
