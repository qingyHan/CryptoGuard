package com.crypto.api.tools;

import com.crypto.common.utils.DateTimeUtil;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 回放校验工具（告警准确率与融合稳定性）
 *
 * Usage:
 * java ReplayValidationTool --symbol BTC-USDT --windowMinutes 120
 *
 * 说明：本类是独立 CLI 工具入口，{@code System.out.println} 直接输出到运维终端
 * 是预期行为，不通过 slf4j 走 logback 框架，避免 main 方法启动时无 logback 配置时丢失输出。
 */
public class ReplayValidationTool {

    public static void main(String[] args) throws Exception {
        Map<String, String> params = parseArgs(args);

        String clickhouseUrl = param(params, "clickhouseUrl",
                env("CLICKHOUSE_URL", "jdbc:clickhouse://localhost:8123/crypto_data?serverTimezone=UTC"));
        String clickhouseUser = param(params, "clickhouseUser", env("CLICKHOUSE_USER", "default"));
        String clickhousePassword = param(params, "clickhousePassword", env("CLICKHOUSE_PASSWORD", ""));

        String mysqlUrl = param(params, "mysqlUrl",
                env("MYSQL_URL", "jdbc:mysql://localhost:3306/crypto_analysis?useUnicode=true&characterEncoding=UTF-8&useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true"));
        String mysqlUser = param(params, "mysqlUser", env("MYSQL_USER", "root"));
        String mysqlPassword = param(params, "mysqlPassword", env("MYSQL_PASSWORD", ""));

        String symbol = param(params, "symbol", "BTC-USDT");
        int windowMinutes = intParam(params, "windowMinutes", 120);
        int confirmWindowMinutes = intParam(params, "confirmWindowMinutes", 10);
        double confirmThreshold = doubleParam(params, "confirmThreshold", 0.003); // 0.3%

        LocalDateTime now = DateTimeUtil.nowUtc();
        LocalDateTime start = now.minusMinutes(windowMinutes);

        try (Connection clickhouse = connect(clickhouseUrl, clickhouseUser, clickhousePassword);
             Connection mysql = connect(mysqlUrl, mysqlUser, mysqlPassword)) {

            System.out.println("Replay Validation Tool");
            System.out.println("Symbol: " + symbol);
            System.out.println("Window: " + start + " ~ " + now);

            // 1) 数据完整性
            long ods = queryLong(clickhouse,
                    "SELECT count() FROM ods_trade_raw WHERE std_symbol = ? " +
                            "AND event_time >= fromUnixTimestamp64Milli(?, 'UTC') " +
                            "AND event_time < fromUnixTimestamp64Milli(?, 'UTC')",
                    symbol, start, now);
            long dwd = queryLong(clickhouse,
                    "SELECT count() FROM dwd_trade_norm FINAL WHERE std_symbol = ? " +
                            "AND event_time >= fromUnixTimestamp64Milli(?, 'UTC') " +
                            "AND event_time < fromUnixTimestamp64Milli(?, 'UTC')",
                    symbol, start, now);
            double coverage = ods > 0 ? (double) dwd / ods : 0.0;

            System.out.println("Data Coverage (DWD/ODS): " + formatPercent(coverage));

            // 2) 融合稳定性
            List<PricePoint> fused = queryFused(clickhouse, symbol, start, now);
            FusionStability stability = FusionStability.compute(fused);
            System.out.println("Fusion CV: " + formatPercent(stability.coefficientOfVariation()));
            System.out.println("Fusion Avg Abs Change: " + formatPercent(stability.avgAbsChange()));
            System.out.println("Fusion Max Gap (sec): " + stability.maxGapSeconds());

            // 3) 告警准确率（代理指标）
            AlertAccuracy accuracy = AlertAccuracy.compute(mysql, clickhouse, symbol, start, now,
                    confirmWindowMinutes, confirmThreshold);
            System.out.println("Alert Accuracy: " + formatPercent(accuracy.accuracy()));
            System.out.println("Alert Samples: " + accuracy.totalAlerts());

            // 4) 判定
            boolean coveragePass = coverage >= 0.98;
            boolean fusionPass = stability.coefficientOfVariation() <= 0.02;
            boolean accuracyPass = accuracy.totalAlerts() == 0 || accuracy.accuracy() >= 0.6;

            System.out.println("Pass/Fail:");
            System.out.println(" - Coverage: " + (coveragePass ? "PASS" : "FAIL"));
            System.out.println(" - Fusion: " + (fusionPass ? "PASS" : "FAIL"));
            System.out.println(" - Alert Accuracy: " + (accuracyPass ? "PASS" : "FAIL"));
        }
    }

    private static Connection connect(String url, String user, String password) throws Exception {
        if (user == null) {
            return DriverManager.getConnection(url);
        }
        return DriverManager.getConnection(url, user, password);
    }

    private static long queryLong(Connection conn, String sql, String symbol, LocalDateTime start, LocalDateTime end)
            throws Exception {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bindClickHouseWindow(ps, symbol, start, end);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getLong(1);
                }
            }
        }
        return 0L;
    }

    private static List<PricePoint> queryFused(Connection conn, String symbol, LocalDateTime start, LocalDateTime end)
            throws Exception {
        List<PricePoint> points = new ArrayList<>();
        String sql = "SELECT ts, fused_price FROM dws_fused_ticker_1s FINAL " +
                "WHERE std_symbol = ? AND ts >= fromUnixTimestamp64Milli(?, 'UTC') " +
                "AND ts < fromUnixTimestamp64Milli(?, 'UTC') ORDER BY ts ASC";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bindClickHouseWindow(ps, symbol, start, end);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LocalDateTime ts = com.crypto.api.support.JdbcTimes.utcDateTime(rs, 1);
                    BigDecimal price = rs.getBigDecimal(2);
                    points.add(new PricePoint(ts, price));
                }
            }
        }
        return points;
    }

    private static void bindClickHouseWindow(PreparedStatement statement, String symbol,
            LocalDateTime start, LocalDateTime end) throws SQLException {
        statement.setString(1, symbol);
        statement.setLong(2, DateTimeUtil.utcDateTimeToInstant(start).toEpochMilli());
        statement.setLong(3, DateTimeUtil.utcDateTimeToInstant(end).toEpochMilli());
    }

    private static Map<String, String> parseArgs(String[] args) {
        Map<String, String> map = new HashMap<>();
        if (args == null) {
            return map;
        }
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg.startsWith("--")) {
                String key = arg.substring(2);
                String value = (i + 1) < args.length && !args[i + 1].startsWith("--") ? args[++i] : "true";
                map.put(key, value);
            }
        }
        return map;
    }

    private static String param(Map<String, String> params, String key, String def) {
        String value = params.get(key);
        return value == null || value.isBlank() ? def : value;
    }

    private static int intParam(Map<String, String> params, String key, int def) {
        try {
            return Integer.parseInt(param(params, key, String.valueOf(def)));
        } catch (Exception e) {
            return def;
        }
    }

    private static double doubleParam(Map<String, String> params, String key, double def) {
        try {
            return Double.parseDouble(param(params, key, String.valueOf(def)));
        } catch (Exception e) {
            return def;
        }
    }

    private static String env(String key, String def) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? def : value;
    }

    private static String formatPercent(double value) {
        return String.format("%.2f%%", value * 100);
    }

    private record PricePoint(LocalDateTime ts, BigDecimal price) {
    }

    private record FusionStability(double coefficientOfVariation, double avgAbsChange, long maxGapSeconds) {
        static FusionStability compute(List<PricePoint> points) {
            if (points == null || points.size() < 2) {
                return new FusionStability(0, 0, 0);
            }
            double mean = points.stream()
                    .map(PricePoint::price)
                    .filter(p -> p != null)
                    .mapToDouble(BigDecimal::doubleValue)
                    .average()
                    .orElse(0.0);
            double variance = 0.0;
            for (PricePoint point : points) {
                if (point.price() == null) {
                    continue;
                }
                double diff = point.price().doubleValue() - mean;
                variance += diff * diff;
            }
            variance /= points.size();
            double std = Math.sqrt(variance);
            double cv = mean == 0 ? 0 : std / mean;

            double absChange = 0.0;
            long maxGap = 0;
            for (int i = 1; i < points.size(); i++) {
                BigDecimal prev = points.get(i - 1).price();
                BigDecimal curr = points.get(i).price();
                if (prev != null && curr != null && prev.doubleValue() != 0) {
                    absChange += Math.abs(curr.doubleValue() - prev.doubleValue()) / prev.doubleValue();
                }
                long gap = Math.abs(points.get(i).ts().atZone(ZoneOffset.UTC).toEpochSecond()
                        - points.get(i - 1).ts().atZone(ZoneOffset.UTC).toEpochSecond());
                if (gap > maxGap) {
                    maxGap = gap;
                }
            }
            double avgAbsChange = absChange / Math.max(1, points.size() - 1);
            return new FusionStability(cv, avgAbsChange, maxGap);
        }
    }

    private record AlertAccuracy(double accuracy, int totalAlerts, int confirmedAlerts) {
        static AlertAccuracy compute(Connection mysql, Connection clickhouse, String symbol,
                LocalDateTime start, LocalDateTime end, int confirmWindowMinutes, double confirmThreshold)
                throws Exception {
            String sql = "SELECT alert_type, trigger_time, current_price " +
                    "FROM alert_records WHERE symbol = ? AND trigger_time >= ? AND trigger_time < ? " +
                    "AND alert_type IN ('PRICE_SPIKE','PRICE_DROP')";
            int total = 0;
            int confirmed = 0;
            try (PreparedStatement ps = mysql.prepareStatement(sql)) {
                ps.setString(1, symbol);
                ps.setTimestamp(2, Timestamp.from(DateTimeUtil.utcDateTimeToInstant(start)));
                ps.setTimestamp(3, Timestamp.from(DateTimeUtil.utcDateTimeToInstant(end)));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String type = rs.getString(1);
                        LocalDateTime triggerTime = com.crypto.api.support.JdbcTimes.utcDateTime(rs, 2);
                        BigDecimal currentPrice = rs.getBigDecimal(3);
                        total++;
                        if (isConfirmed(clickhouse, symbol, type, triggerTime, currentPrice,
                                confirmWindowMinutes, confirmThreshold)) {
                            confirmed++;
                        }
                    }
                }
            }
            double accuracy = total == 0 ? 0.0 : (double) confirmed / total;
            return new AlertAccuracy(accuracy, total, confirmed);
        }

        private static boolean isConfirmed(Connection clickhouse, String symbol, String type,
                LocalDateTime triggerTime, BigDecimal currentPrice, int windowMinutes, double threshold)
                throws Exception {
            if (currentPrice == null || currentPrice.doubleValue() <= 0) {
                return false;
            }
            LocalDateTime end = triggerTime.plusMinutes(windowMinutes);
            String sql = "SELECT max(high) AS max_high, min(low) AS min_low " +
                    "FROM kline_data FINAL WHERE symbol = ? AND `interval` = '1m' " +
                    "AND open_time >= fromUnixTimestamp64Milli(?, 'UTC') " +
                    "AND open_time < fromUnixTimestamp64Milli(?, 'UTC')";
            try (PreparedStatement ps = clickhouse.prepareStatement(sql)) {
                bindClickHouseWindow(ps, symbol, triggerTime, end);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        BigDecimal maxHigh = rs.getBigDecimal(1);
                        BigDecimal minLow = rs.getBigDecimal(2);
                        double base = currentPrice.doubleValue();
                        if ("PRICE_SPIKE".equalsIgnoreCase(type)) {
                            return maxHigh != null && maxHigh.doubleValue() >= base * (1 + threshold);
                        }
                        if ("PRICE_DROP".equalsIgnoreCase(type)) {
                            return minLow != null && minLow.doubleValue() <= base * (1 - threshold);
                        }
                    }
                }
            }
            return false;
        }
    }
}
