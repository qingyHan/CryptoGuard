package com.crypto.cognition.cep;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Builder;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 动态 Flink CEP 规则 30 天历史数据 Dry-Run 模拟回放服务。
 * <p>
 * 从 ClickHouse 加载指定交易对过去 30 天的 1m 极细粒度 K 线数据（约 43200 条记录），
 * 在内存中高效模拟 Flink CEP 规则匹配机理，寻找符合 steps 有序调用和窗口时序约束的触发点。
 * 计算准确触发频次，生成带有漏报/频繁告警健康诊断的 Dry-run 报告，作为准入保障。
 * </p>
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
@Service
@Deprecated(since = "3.0.0") // Python sidecar migration — see plandoc/ADR-002
public class FlinkDryRunService {

    private final JdbcTemplate clickHouseJdbcTemplate;
    private final ObjectMapper objectMapper;

    @Autowired
    @Deprecated(since = "3.0.0")
    public FlinkDryRunService(
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            ObjectMapper objectMapper) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Data
    @Builder
    @Deprecated(since = "3.0.0")
    public static class FlinkDryRunResult {
        private String ruleName;
        private String symbol;
        private int totalTriggers;
        private double triggerFrequencyPerDay;
        private List<String> matchedTimes;
        private String diagnostics;
    }

    @Data
    private static class SimKline {
        private String symbol;
        private LocalDateTime openTime;
        private BigDecimal open;
        private BigDecimal high;
        private BigDecimal low;
        private BigDecimal close;
        private BigDecimal volume;
    }

    /**
     * 对编译好的 Flink CEP JSON 规则在过去 30 天数据上执行 Dry-Run 模拟。
     *
     * @param compiledRuleJson CEP 规则 JSON 串
     * @return 完美的模拟结果 FlinkDryRunResult
     */
    @Deprecated(since = "3.0.0")
    public FlinkDryRunResult dryRun(String compiledRuleJson) {
        log.info("启动 Flink CEP 规则 Dry-Run 回放模拟...");
        try {
            JsonNode root = objectMapper.readTree(compiledRuleJson);
            String ruleName = root.has("ruleName") ? root.get("ruleName").asText() : "未命名 CEP 规则";
            String symbol = root.has("symbol") ? root.get("symbol").asText() : "BTCUSDT";
            int windowSizeMinutes = root.has("windowSizeMinutes") ? root.get("windowSizeMinutes").asInt() : 10;

            // 1. 从 ClickHouse 拉取过去 30 天的 1分钟 K 线数据
            LocalDateTime endTime = LocalDateTime.now();
            LocalDateTime startTime = endTime.minusDays(30);

            String sql = "SELECT symbol, open_time, open, high, low, close, volume " +
                    "FROM dws_kline_1m " +
                    "WHERE symbol = ? AND open_time >= ? AND open_time <= ? " +
                    "ORDER BY open_time ASC";

            log.info("从 ClickHouse 加载 30 天历史 K 线, SQL: {}, symbol={}, start={}, end={}",
                    sql, symbol, startTime, endTime);

            List<SimKline> klines = clickHouseJdbcTemplate.query(sql, (rs, rowNum) -> {
                SimKline k = new SimKline();
                k.setSymbol(rs.getString("symbol"));
                k.setOpenTime(rs.getTimestamp("open_time").toLocalDateTime());
                k.setOpen(rs.getBigDecimal("open"));
                k.setHigh(rs.getBigDecimal("high"));
                k.setLow(rs.getBigDecimal("low"));
                k.setClose(rs.getBigDecimal("close"));
                k.setVolume(rs.getBigDecimal("volume"));
                return k;
            }, symbol, Timestamp.valueOf(startTime), Timestamp.valueOf(endTime));

            log.info("ClickHouse 历史数据加载完毕，共 {} 条 K 线。", klines.size());

            // 2. 模拟 Flink CEP 匹配引擎
            List<String> matchedTimes = new ArrayList<>();
            DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

            JsonNode stepsNode = root.get("steps");
            if (stepsNode != null && stepsNode.isArray() && stepsNode.size() > 0 && klines.size() >= 2) {
                // 当前简单模拟支持 1-2 步的状态迁移
                if (stepsNode.size() == 1) {
                    JsonNode step = stepsNode.get(0);
                    for (int i = 0; i < klines.size(); i++) {
                        if (matchStep(klines, i, step)) {
                            matchedTimes.add(klines.get(i).getOpenTime().format(formatter));
                        }
                    }
                } else if (stepsNode.size() >= 2) {
                    // 两步状态序列模拟：Step A 发生，并且在 windowSizeMinutes 内发生 Step B
                    JsonNode stepA = stepsNode.get(0);
                    JsonNode stepB = stepsNode.get(1);

                    int lastMatchedIndex = -1; // 简单消抖，防止在同一窗口内密集重复计算
                    for (int i = 0; i < klines.size(); i++) {
                        if (matchStep(klines, i, stepA)) {
                            // 在后续的 windowSizeMinutes 窗口内寻找 stepB
                            int maxLookAhead = Math.min(klines.size(), i + windowSizeMinutes + 1);
                            for (int j = i + 1; j < maxLookAhead; j++) {
                                if (matchStep(klines, j, stepB)) {
                                    if (j > lastMatchedIndex) {
                                        matchedTimes.add(klines.get(j).getOpenTime().format(formatter));
                                        lastMatchedIndex = j;
                                    }
                                    break;
                                }
                            }
                        }
                    }
                }
            }

            int totalTriggers = matchedTimes.size();
            double frequency = totalTriggers / 30.0;

            // 3. 生成诊断评估报告 (Diagnostics)
            String diagnostics;
            if (totalTriggers == 0) {
                diagnostics = "🔴 警告：此规则在过去 30 天内没有任何触发记录！判定可能指标条件过于苛刻（漏报率 100%）。建议调小价格变动或成交量放量的倍数。";
            } else if (frequency > 24.0) {
                diagnostics = "⚠️ 警告：此规则过去 30 天触发了 " + totalTriggers + " 次，平均每天触发高达 " + String.format("%.2f", frequency) + " 次！告警频次过细可能会引发严重的告警疲劳（Alert Fatigue），建议调高价格阈值或成交量条件。";
            } else {
                diagnostics = "✅ 诊断通过：此规则过去 30 天触发了 " + totalTriggers + " 次，平均每天触发约 " + String.format("%.2f", frequency) + " 次。事件频次适中，既能及时捕获极端脉冲行情，又不会对运维系统造成泛滥的垃圾噪音干扰，适宜热布署。";
            }

            return FlinkDryRunResult.builder()
                    .ruleName(ruleName)
                    .symbol(symbol)
                    .totalTriggers(totalTriggers)
                    .triggerFrequencyPerDay(frequency)
                    .matchedTimes(matchedTimes)
                    .diagnostics(diagnostics)
                    .build();

        } catch (Exception e) {
            log.error("Flink Dry-Run 模拟过程崩溃", e);
            throw new RuntimeException("Dry-run simulation crashed: " + e.getMessage(), e);
        }
    }

    private boolean matchStep(List<SimKline> klines, int index, JsonNode step) {
        if (index < 0 || index >= klines.size()) return false;
        SimKline current = klines.get(index);
        String conditionType = step.has("conditionType") ? step.get("conditionType").asText() : "";
        String operator = step.has("operator") ? step.get("operator").asText() : "";
        double val = step.has("value") ? step.get("value").asDouble() : 0.0;

        switch (conditionType) {
            case "PRICE_ABOVE":
                return compare(current.getClose(), operator, val);
            case "PRICE_BELOW":
                return compare(current.getClose(), operator, val);
            case "VOLATILITY_ANOMALY":
                if (current.getOpen().compareTo(BigDecimal.ZERO) == 0) return false;
                double vol = current.getHigh().subtract(current.getLow())
                        .multiply(BigDecimal.valueOf(100))
                        .divide(current.getOpen(), 4, BigDecimal.ROUND_HALF_UP).doubleValue();
                return compare(BigDecimal.valueOf(vol), operator, val);
            case "VOLUME_ANOMALY":
                if (index == 0) return false;
                SimKline prev = klines.get(index - 1);
                if (prev.getVolume().compareTo(BigDecimal.ZERO) == 0) return false;
                double volRatio = current.getVolume()
                        .divide(prev.getVolume(), 4, BigDecimal.ROUND_HALF_UP).doubleValue();
                return compare(BigDecimal.valueOf(volRatio), operator, val);
            case "PRICE_SPIKE":
                if (current.getOpen().compareTo(BigDecimal.ZERO) == 0) return false;
                double returnPct = current.getClose().subtract(current.getOpen())
                        .multiply(BigDecimal.valueOf(100))
                        .divide(current.getOpen(), 4, BigDecimal.ROUND_HALF_UP).doubleValue();
                return compare(BigDecimal.valueOf(returnPct), operator, val);
            case "PRICE_DROP":
                if (current.getOpen().compareTo(BigDecimal.ZERO) == 0) return false;
                double dropPct = current.getOpen().subtract(current.getClose())
                        .multiply(BigDecimal.valueOf(100))
                        .divide(current.getOpen(), 4, BigDecimal.ROUND_HALF_UP).doubleValue();
                return compare(BigDecimal.valueOf(dropPct), operator, val);
            default:
                return false;
        }
    }

    private boolean compare(BigDecimal actualVal, String operator, double targetVal) {
        if (actualVal == null) return false;
        double act = actualVal.doubleValue();
        switch (operator) {
            case "GREATER_THAN":
                return act > targetVal;
            case "LESS_THAN":
                return act < targetVal;
            case "GREATER_THAN_OR_EQUAL":
                return act >= targetVal;
            case "LESS_THAN_OR_EQUAL":
                return act <= targetVal;
            default:
                return act >= targetVal; // 默认
        }
    }
}
