package com.crypto.cognition.cep;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.crypto.common.utils.DateTimeUtil;
import lombok.Builder;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.Duration;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * CEP 规则 30 天历史数据确定性近似回放服务。
 * <p>
 * 从 ClickHouse 加载规则指定周期的 K 线数据，当前只支持一到两步顺序匹配；
 * 它不是 Flink CEP NFA 的等价执行器，也不单独构成发布准入。
 * 返回值会显式携带引擎类型、覆盖窗口和限制，避免把近似结果误解为线上等价性证明。
 * </p>
 *
 */
@Slf4j
@Service
public class CepRuleDryRunService {

    private static final Set<String> SUPPORTED_CONDITIONS = Set.of(
            "PRICE_ABOVE", "PRICE_BELOW", "VOLATILITY_ANOMALY", "VOLUME_ANOMALY", "PRICE_SPIKE", "PRICE_DROP");
    private static final Set<String> SUPPORTED_OPERATORS = Set.of(
            "GREATER_THAN", "LESS_THAN", "GREATER_THAN_OR_EQUAL", "LESS_THAN_OR_EQUAL");
    private static final Map<String, String> INTERVAL_TABLES = Map.of(
            "1m", "dws_kline_1m",
            "5m", "dws_kline_5m",
            "15m", "dws_kline_15m",
            "1h", "dws_kline_1h");
    private static final Map<String, Integer> INTERVAL_MINUTES = Map.of(
            "1m", 1,
            "5m", 5,
            "15m", 15,
            "1h", 60);

    private final JdbcTemplate clickHouseJdbcTemplate;
    private final ObjectMapper objectMapper;

    @Autowired
    public CepRuleDryRunService(
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            ObjectMapper objectMapper) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Data
    @Builder
    public static class CepDryRunResult {
        private String ruleName;
        private String symbol;
        private String interval;
        private int totalTriggers;
        private double triggerFrequencyPerDay;
        private List<String> matchedTimes;
        private String diagnostics;
        private String status;
        private String engine;
        private int sampleBars;
        private double observedDays;
        private List<String> limitations;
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
     * @return 带覆盖范围和限制说明的近似回放结果
     */
    public CepDryRunResult dryRun(String compiledRuleJson) {
        log.info("启动 CEP 规则确定性近似 Dry-Run...");
        try {
            if (compiledRuleJson == null || compiledRuleJson.isBlank()) {
                throw new IllegalArgumentException("compiledRuleJson is required");
            }
            JsonNode root = objectMapper.readTree(compiledRuleJson);
            String ruleName = root.has("ruleName") ? root.get("ruleName").asText() : "未命名 CEP 规则";
            String symbol = root.has("symbol") ? root.get("symbol").asText() : "";
            String interval = root.has("interval") ? root.get("interval").asText() : "1m";
            int windowSizeMinutes = root.has("windowSizeMinutes") ? root.get("windowSizeMinutes").asInt() : 10;
            JsonNode stepsNode = validateRule(root, symbol, interval, windowSizeMinutes);

            // 1. 从 ClickHouse 拉取规则周期对应的过去 30 天 K 线数据。
            LocalDateTime endTime = DateTimeUtil.nowUtc();
            LocalDateTime startTime = endTime.minusDays(30);

            String table = INTERVAL_TABLES.get(interval);
            String sql = "SELECT std_symbol AS symbol, open_time, open, high, low, close, volume " +
                    "FROM " + table + " " +
                    "WHERE std_symbol = ? AND open_time >= toDateTime(?, 'UTC') AND open_time <= toDateTime(?, 'UTC') " +
                    "ORDER BY open_time ASC";

            log.info("从 ClickHouse 加载 30 天历史 K 线, SQL: {}, symbol={}, start={}, end={}",
                    sql, symbol, startTime, endTime);

            List<SimKline> klines = clickHouseJdbcTemplate.query(sql, (rs, rowNum) -> {
                SimKline k = new SimKline();
                k.setSymbol(rs.getString("symbol"));
                // ClickHouse DateTime 存的是 UTC 墙钟；按 LocalDateTime 读取，避免 JVM 默认时区参与换算。
                k.setOpenTime(rs.getObject("open_time", LocalDateTime.class));
                k.setOpen(rs.getBigDecimal("open"));
                k.setHigh(rs.getBigDecimal("high"));
                k.setLow(rs.getBigDecimal("low"));
                k.setClose(rs.getBigDecimal("close"));
                k.setVolume(rs.getBigDecimal("volume"));
                return k;
            }, symbol, DateTimeUtil.format(startTime), DateTimeUtil.format(endTime));

            log.info("ClickHouse 历史数据加载完毕，共 {} 条 K 线。", klines.size());

            // 2. 模拟 Flink CEP 匹配引擎
            List<String> matchedTimes = new ArrayList<>();
            DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

            if (!klines.isEmpty()) {
                // 当前简单模拟支持 1-2 步的状态迁移
                if (stepsNode.size() == 1) {
                    JsonNode step = stepsNode.get(0);
                    for (int i = 0; i < klines.size(); i++) {
                        if (matchStep(klines, i, step)) {
                            matchedTimes.add(klines.get(i).getOpenTime().format(formatter));
                        }
                    }
                } else {
                    // 两步状态序列模拟：Step A 发生，并且在 windowSizeMinutes 内发生 Step B
                    JsonNode stepA = stepsNode.get(0);
                    JsonNode stepB = stepsNode.get(1);

                    int lastMatchedIndex = -1; // 简单消抖，防止在同一窗口内密集重复计算
                    for (int i = 0; i < klines.size(); i++) {
                        if (matchStep(klines, i, stepA)) {
                            // 在后续的 windowSizeMinutes 窗口内寻找 stepB
                            int intervalMinutes = INTERVAL_MINUTES.get(interval);
                            int lookAheadBars = Math.max(1,
                                    (windowSizeMinutes + intervalMinutes - 1) / intervalMinutes);
                            int maxLookAhead = Math.min(klines.size(), i + lookAheadBars + 1);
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
            double observedDays = observedDays(klines);
            double frequency = observedDays > 0.0 ? totalTriggers / observedDays : 0.0;

            // 3. 生成诚实的 advisory 诊断，不把零触发等同于“漏报”。
            String diagnostics;
            String status;
            if (klines.isEmpty()) {
                status = "INSUFFICIENT_DATA";
                diagnostics = "没有可用于回放的 K 线；无法判断触发频率或规则质量。";
            } else if (totalTriggers == 0) {
                status = "NO_MATCHES";
                diagnostics = "观测窗口内没有匹配事件；这不等同于漏报，需结合已标注事件评估 recall。";
            } else if (frequency > 24.0) {
                status = "HIGH_FREQUENCY";
                diagnostics = "近似器观测到 " + totalTriggers + " 次匹配，按实际覆盖窗口折算每天 " +
                        String.format("%.2f", frequency) + " 次；需检查告警疲劳，但上线前仍要以真实 CEP 作业验证。";
            } else {
                status = "ADVISORY_PASS";
                diagnostics = "近似器观测到 " + totalTriggers + " 次匹配，按实际覆盖窗口折算每天 " +
                        String.format("%.2f", frequency) + " 次；频率未越过 advisory 阈值，但不代表已通过生产发布。";
            }

            return CepDryRunResult.builder()
                    .ruleName(ruleName)
                    .symbol(symbol)
                    .interval(interval)
                    .totalTriggers(totalTriggers)
                    .triggerFrequencyPerDay(frequency)
                    .matchedTimes(matchedTimes)
                    .diagnostics(diagnostics)
                    .status(status)
                    .engine("DETERMINISTIC_TWO_STEP_APPROXIMATION")
                    .sampleBars(klines.size())
                    .observedDays(observedDays)
                    .limitations(List.of(
                            "supports one or two ordered steps only",
                            "uses " + interval + " kline rows rather than the production event stream",
                            "does not reproduce Flink CEP contiguity, after-match skip, watermark or late-event semantics"))
                    .build();

        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            log.error("Flink Dry-Run 模拟过程崩溃", e);
            throw new RuntimeException("Dry-run simulation crashed: " + e.getMessage(), e);
        }
    }

    private JsonNode validateRule(JsonNode root, String symbol, String interval, int windowSizeMinutes) {
        if (symbol == null || symbol.isBlank()) {
            throw new IllegalArgumentException("rule symbol is required");
        }
        if (windowSizeMinutes < 1 || windowSizeMinutes > 1_440) {
            throw new IllegalArgumentException("windowSizeMinutes must be between 1 and 1440");
        }
        if (!INTERVAL_TABLES.containsKey(interval)) {
            throw new IllegalArgumentException("rule interval must be one of 1m, 5m, 15m or 1h");
        }
        JsonNode steps = root.get("steps");
        if (steps == null || !steps.isArray() || steps.isEmpty() || steps.size() > 2) {
            throw new IllegalArgumentException("deterministic dry-run supports exactly one or two steps");
        }
        for (JsonNode step : steps) {
            String condition = step.path("conditionType").asText("");
            String operator = step.path("operator").asText("");
            if (!SUPPORTED_CONDITIONS.contains(condition)) {
                throw new IllegalArgumentException("unsupported conditionType: " + condition);
            }
            if (!SUPPORTED_OPERATORS.contains(operator)) {
                throw new IllegalArgumentException("unsupported operator: " + operator);
            }
            readThreshold(step);
        }
        return steps;
    }

    private double observedDays(List<SimKline> klines) {
        if (klines == null || klines.isEmpty()) {
            return 0.0;
        }
        if (klines.size() == 1) {
            return 1.0 / 1_440.0;
        }
        long minutes = Math.max(1L, Duration.between(
                klines.getFirst().getOpenTime(), klines.getLast().getOpenTime()).toMinutes() + 1L);
        return minutes / 1_440.0;
    }

    private boolean matchStep(List<SimKline> klines, int index, JsonNode step) {
        if (index < 0 || index >= klines.size()) return false;
        SimKline current = klines.get(index);
        String conditionType = step.has("conditionType") ? step.get("conditionType").asText() : "";
        String operator = step.has("operator") ? step.get("operator").asText() : "";
        double val = readThreshold(step);

        switch (conditionType) {
            case "PRICE_ABOVE":
                return compare(current.getClose(), operator, val);
            case "PRICE_BELOW":
                return compare(current.getClose(), operator, val);
            case "VOLATILITY_ANOMALY":
                if (current.getOpen().compareTo(BigDecimal.ZERO) == 0) return false;
                double vol = current.getHigh().subtract(current.getLow())
                        .multiply(BigDecimal.valueOf(100))
                        .divide(current.getOpen(), 4, RoundingMode.HALF_UP).doubleValue();
                return compare(BigDecimal.valueOf(vol), operator, val);
            case "VOLUME_ANOMALY":
                if (index == 0) return false;
                SimKline prev = klines.get(index - 1);
                if (prev.getVolume().compareTo(BigDecimal.ZERO) == 0) return false;
                double volRatio = current.getVolume()
                        .divide(prev.getVolume(), 4, RoundingMode.HALF_UP).doubleValue();
                return compare(BigDecimal.valueOf(volRatio), operator, val);
            case "PRICE_SPIKE":
                if (current.getOpen().compareTo(BigDecimal.ZERO) == 0) return false;
                double returnPct = current.getClose().subtract(current.getOpen())
                        .multiply(BigDecimal.valueOf(100))
                        .divide(current.getOpen(), 4, RoundingMode.HALF_UP).doubleValue();
                return compare(BigDecimal.valueOf(returnPct), operator, val);
            case "PRICE_DROP":
                if (current.getOpen().compareTo(BigDecimal.ZERO) == 0) return false;
                double dropPct = current.getOpen().subtract(current.getClose())
                        .multiply(BigDecimal.valueOf(100))
                        .divide(current.getOpen(), 4, RoundingMode.HALF_UP).doubleValue();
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
                throw new IllegalArgumentException("unsupported operator: " + operator);
        }
    }

    private double readThreshold(JsonNode step) {
        JsonNode value = step == null ? null : step.get("value");
        if (value == null || value.isNull()) {
            throw new IllegalArgumentException("step value is required");
        }
        try {
            double threshold = Double.parseDouble(value.asText());
            if (!Double.isFinite(threshold)) {
                throw new NumberFormatException("non-finite");
            }
            return threshold;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("step value must be a finite number", ex);
        }
    }
}
