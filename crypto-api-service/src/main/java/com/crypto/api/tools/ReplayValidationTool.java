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
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 对持久化事件做处理去向对账，并报告融合价格变化与告警后续价格确认代理。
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
        Options options = Options.from(params);
        LocalDateTime observedAt = DateTimeUtil.nowUtc();
        LocalDateTime end = observedAt.minusSeconds(options.settleSeconds());
        LocalDateTime start = end.minusMinutes(options.windowMinutes());

        int result;
        try (Connection clickhouse = connect(clickhouseUrl, clickhouseUser, clickhousePassword);
             Connection mysql = connect(mysqlUrl, mysqlUser, mysqlPassword)) {
            System.out.println("Replay Validation Tool");
            System.out.println("Symbol: " + symbol);
            System.out.println("Event window (UTC, start inclusive/end exclusive): " + start + " ~ " + end);
            System.out.println("Observed at (UTC): " + observedAt + "; settleSeconds=" + options.settleSeconds());
            System.out.println("Thresholds: " + options);

            Reconciliation reconciliation = reconcile(clickhouse, symbol, start, end);
            CheckStatus reconciliationStatus = reconciliation.status(options.minReconciledRatio());
            System.out.println("Observed processing reconciliation: " + reconciliation);
            System.out.println("Reconciled ratio: " + formatPercent(reconciliation.ratio()));
            System.out.println("Unresolved means no matching downstream identity observed; it does not prove loss.");
            System.out.println("Scope starts at persisted ODS; malformed Kafka/DLQ and trades never stored in ODS are excluded.");

            FusionStability stability = FusionStability.compute(queryFused(clickhouse, symbol, start, end), start, end);
            CheckStatus fusionStatus = stability.status(options.maxFusionCv(), options.maxFusionGapSeconds());
            System.out.println("Fusion: " + stability);

            AlertAccuracy accuracy = AlertAccuracy.compute(mysql, clickhouse, symbol, start, end,
                    options.confirmWindowMinutes(), options.confirmThreshold(), observedAt);
            CheckStatus accuracyStatus = accuracy.status(options.minAlertConfirmation());
            System.out.println("Alert movement confirmation (proxy): " + accuracy);
            System.out.println("Confirmation ratio: " + formatPercent(accuracy.accuracy()));

            System.out.println("Checks:");
            System.out.println(" - Processing reconciliation: " + reconciliationStatus);
            System.out.println(" - Fusion: " + fusionStatus);
            System.out.println(" - Alert confirmation proxy: " + accuracyStatus);
            result = exitCode(reconciliationStatus, fusionStatus, accuracyStatus);
        }
        System.exit(result);
    }

    enum CheckStatus { PASS, FAIL, NO_DATA, UNVERIFIABLE }

    static int exitCode(CheckStatus... statuses) {
        if (java.util.Arrays.stream(statuses).anyMatch(status -> status == CheckStatus.FAIL)) return 1;
        return java.util.Arrays.stream(statuses).allMatch(status -> status == CheckStatus.PASS) ? 0 : 2;
    }

    record Options(int windowMinutes, int settleSeconds, int confirmWindowMinutes, double confirmThreshold,
            double minReconciledRatio, double maxFusionCv, long maxFusionGapSeconds, double minAlertConfirmation) {
        static Options from(Map<String, String> params) {
            Options options = new Options(intParam(params, "windowMinutes", 120), intParam(params, "settleSeconds", 120),
                    intParam(params, "confirmWindowMinutes", 10), doubleParam(params, "confirmThreshold", 0.003),
                    doubleParam(params, "minReconciledRatio", 0.98), doubleParam(params, "maxFusionCv", 0.02),
                    intParam(params, "maxFusionGapSeconds", 5), doubleParam(params, "minAlertConfirmation", 0.6));
            if (options.windowMinutes <= 0 || options.settleSeconds < 0 || options.confirmWindowMinutes <= 0
                    || options.maxFusionGapSeconds <= 0 || !finiteNonNegative(options.confirmThreshold)
                    || !finiteNonNegative(options.maxFusionCv) || !ratio(options.minReconciledRatio)
                    || !ratio(options.minAlertConfirmation)) {
                throw new IllegalArgumentException("Invalid replay window or thresholds");
            }
            return options;
        }
        private static boolean ratio(double value) { return finiteNonNegative(value) && value <= 1; }
        private static boolean finiteNonNegative(double value) { return Double.isFinite(value) && value >= 0; }
    }

    /** 对持久化 ODS 的身份集合对账，不把原始重放行数当业务事件数。 */
    static Reconciliation reconcile(Connection connection, String symbol, LocalDateTime start, LocalDateTime end)
            throws SQLException {
        String sql = """
                WITH ods AS (
                    SELECT exchange, source_symbol, JSONExtractString(raw_json, 'id') AS event_id
                    FROM ods_trade_raw WHERE std_symbol = ?
                      AND event_time >= fromUnixTimestamp64Milli(?, 'UTC')
                      AND event_time < fromUnixTimestamp64Milli(?, 'UTC')
                ), dwd AS (
                    SELECT exchange, source_symbol, event_id FROM dwd_trade_norm FINAL WHERE std_symbol = ?
                      AND event_time >= fromUnixTimestamp64Milli(?, 'UTC')
                      AND event_time < fromUnixTimestamp64Milli(?, 'UTC')
                ), quarantine AS (
                    SELECT exchange, source_symbol, JSONExtractString(raw_event_json, 'id') AS event_id
                    FROM ads_dq_event_quarantine FINAL WHERE std_symbol = ?
                      AND event_time >= fromUnixTimestamp64Milli(?, 'UTC')
                      AND event_time < fromUnixTimestamp64Milli(?, 'UTC')
                ), raw_ids AS (
                    SELECT DISTINCT exchange, source_symbol, event_id FROM ods WHERE event_id != '' AND trimBoth(exchange) != '' AND trimBoth(source_symbol) != ''
                ), accepted AS (
                    SELECT DISTINCT exchange, source_symbol, event_id, 1 AS present FROM dwd WHERE event_id != '' AND trimBoth(exchange) != '' AND trimBoth(source_symbol) != ''
                ), rejected AS (
                    SELECT DISTINCT exchange, source_symbol, event_id, 1 AS present FROM quarantine WHERE event_id != '' AND trimBoth(exchange) != '' AND trimBoth(source_symbol) != ''
                )
                SELECT (SELECT count() FROM ods) AS raw_rows,
                       (SELECT countIf(event_id = '' OR trimBoth(exchange) = '' OR trimBoth(source_symbol) = '') FROM ods) AS unidentified_ods,
                       (SELECT countIf(event_id = '' OR trimBoth(exchange) = '' OR trimBoth(source_symbol) = '') FROM dwd) AS unidentified_dwd,
                       (SELECT countIf(event_id = '' OR trimBoth(exchange) = '' OR trimBoth(source_symbol) = '') FROM quarantine) AS unidentified_quarantine,
                       count() AS unique_events,
                       countIf(ifNull(a.present, 0) = 1) AS accepted_events,
                       countIf(ifNull(a.present, 0) = 0 AND ifNull(q.present, 0) = 1) AS quarantine_only,
                       countIf(ifNull(a.present, 0) = 1 AND ifNull(q.present, 0) = 1) AS both_paths,
                       countIf(ifNull(a.present, 0) = 0 AND ifNull(q.present, 0) = 0) AS unresolved
                FROM raw_ids r
                LEFT JOIN accepted a ON r.exchange = a.exchange AND r.source_symbol = a.source_symbol AND r.event_id = a.event_id
                LEFT JOIN rejected q ON r.exchange = q.exchange AND r.source_symbol = q.source_symbol AND r.event_id = q.event_id
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int offset : new int[]{0, 3, 6}) {
                statement.setString(offset + 1, symbol);
                statement.setLong(offset + 2, DateTimeUtil.utcDateTimeToInstant(start).toEpochMilli());
                statement.setLong(offset + 3, DateTimeUtil.utcDateTimeToInstant(end).toEpochMilli());
            }
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) throw new SQLException("Missing reconciliation aggregate");
                return new Reconciliation(result.getLong(1), result.getLong(2), result.getLong(3), result.getLong(4),
                        result.getLong(5), result.getLong(6), result.getLong(7), result.getLong(8), result.getLong(9));
            }
        }
    }

    record Reconciliation(long rawRows, long unidentifiedOds, long unidentifiedDwd, long unidentifiedQuarantine,
            long uniqueEvents, long acceptedEvents, long quarantineOnly, long bothPaths, long unresolved) {
        double ratio() { return uniqueEvents == 0 ? Double.NaN : (double) (acceptedEvents + quarantineOnly) / uniqueEvents; }
        CheckStatus status(double minimum) {
            if (unidentifiedOds + unidentifiedDwd + unidentifiedQuarantine > 0) return CheckStatus.UNVERIFIABLE;
            if (uniqueEvents == 0) return CheckStatus.NO_DATA;
            return ratio() >= minimum ? CheckStatus.PASS : CheckStatus.FAIL;
        }
    }

    private static Connection connect(String url, String user, String password) throws Exception {
        if (user == null) {
            return DriverManager.getConnection(url);
        }
        return DriverManager.getConnection(url, user, password);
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

    static Map<String, String> parseArgs(String[] args) {
        Map<String, String> map = new HashMap<>();
        if (args == null) {
            return map;
        }
        var allowed = java.util.Set.of("clickhouseUrl", "clickhouseUser", "clickhousePassword",
                "mysqlUrl", "mysqlUser", "mysqlPassword", "symbol", "windowMinutes", "settleSeconds",
                "confirmWindowMinutes", "confirmThreshold", "minReconciledRatio", "maxFusionCv",
                "maxFusionGapSeconds", "minAlertConfirmation");
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (!arg.startsWith("--") || !allowed.contains(arg.substring(2))) {
                throw new IllegalArgumentException("Unknown replay option");
            }
            String key = arg.substring(2);
            if (i + 1 >= args.length || args[i + 1].startsWith("--") || args[i + 1].isBlank()) {
                throw new IllegalArgumentException("Replay option requires a value: " + key);
            }
            if (map.putIfAbsent(key, args[++i]) != null) {
                throw new IllegalArgumentException("Duplicate replay option: " + key);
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
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid numeric option: " + key, ex);
        }
    }

    private static double doubleParam(Map<String, String> params, String key, double def) {
        try {
            return Double.parseDouble(param(params, key, String.valueOf(def)));
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid numeric option: " + key, ex);
        }
    }

    private static String env(String key, String def) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? def : value;
    }

    private static String formatPercent(double value) {
        return Double.isFinite(value) ? String.format(Locale.ROOT, "%.2f%%", value * 100) : "N/A";
    }

    record PricePoint(LocalDateTime ts, BigDecimal price) {}

    record FusionStability(double coefficientOfVariation, double avgAbsChange, long maxGapSeconds,
            int samples, boolean valid) {
        static FusionStability compute(List<PricePoint> points, LocalDateTime start, LocalDateTime end) {
            if (points.isEmpty()) return new FusionStability(Double.NaN, Double.NaN, 0, 0, true);
            if (points.stream().anyMatch(point -> point.ts() == null || point.price() == null
                    || point.price().signum() <= 0 || !Double.isFinite(point.price().doubleValue()))) {
                return new FusionStability(Double.NaN, Double.NaN, 0, points.size(), false);
            }
            double mean = points.stream().mapToDouble(point -> point.price().doubleValue()).average().orElseThrow();
            double variance = points.stream().mapToDouble(point -> Math.pow(point.price().doubleValue() - mean, 2))
                    .average().orElseThrow();
            double absChange = 0;
            long maxGap = Math.max(secondsBetween(start, points.getFirst().ts()), secondsBetween(points.getLast().ts(), end));
            for (int i = 1; i < points.size(); i++) {
                PricePoint previous = points.get(i - 1);
                PricePoint current = points.get(i);
                absChange += Math.abs(current.price().doubleValue() / previous.price().doubleValue() - 1);
                maxGap = Math.max(maxGap, secondsBetween(previous.ts(), current.ts()));
            }
            return new FusionStability(Math.sqrt(variance) / mean,
                    points.size() < 2 ? Double.NaN : absChange / (points.size() - 1), maxGap, points.size(), true);
        }
        CheckStatus status(double maxCv, long maxGap) {
            if (!valid) return CheckStatus.UNVERIFIABLE;
            if (samples < 2) return CheckStatus.NO_DATA;
            return coefficientOfVariation <= maxCv && maxGapSeconds <= maxGap ? CheckStatus.PASS : CheckStatus.FAIL;
        }
        private static long secondsBetween(LocalDateTime start, LocalDateTime end) {
            return Math.max(0, java.time.Duration.between(start, end).toMillis() + 999) / 1000;
        }
    }

    enum Confirmation { CONFIRMED, NOT_CONFIRMED, PENDING, UNVERIFIABLE }

    record AlertAccuracy(int totalAlerts, int evaluatedAlerts, int confirmedAlerts, int pendingAlerts, int unverifiableAlerts) {
        double accuracy() { return evaluatedAlerts == 0 ? Double.NaN : (double) confirmedAlerts / evaluatedAlerts; }
        CheckStatus status(double minimum) {
            if (pendingAlerts > 0 || unverifiableAlerts > 0) return CheckStatus.UNVERIFIABLE;
            if (evaluatedAlerts == 0) return CheckStatus.NO_DATA;
            return accuracy() >= minimum ? CheckStatus.PASS : CheckStatus.FAIL;
        }
        static AlertAccuracy compute(Connection mysql, Connection clickhouse, String symbol,
                LocalDateTime start, LocalDateTime end, int confirmWindowMinutes, double confirmThreshold, LocalDateTime observedAt)
                throws Exception {
            String sql = "SELECT alert_type, trigger_time, current_price " +
                    "FROM alert_records WHERE symbol = ? AND trigger_time >= ? AND trigger_time < ? " +
                    "AND alert_type IN ('PRICE_SPIKE','PRICE_DROP')";
            int total = 0;
            int confirmed = 0;
            int evaluated = 0;
            int pending = 0;
            int unverifiable = 0;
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
                        Confirmation confirmation = confirm(clickhouse, symbol, type, triggerTime, currentPrice,
                                confirmWindowMinutes, confirmThreshold, observedAt);
                        switch (confirmation) {
                            case CONFIRMED -> { confirmed++; evaluated++; }
                            case NOT_CONFIRMED -> evaluated++;
                            case PENDING -> pending++;
                            case UNVERIFIABLE -> unverifiable++;
                        }
                    }
                }
            }
            return new AlertAccuracy(total, evaluated, confirmed, pending, unverifiable);
        }

        static Confirmation confirm(Connection clickhouse, String symbol, String type,
                LocalDateTime triggerTime, BigDecimal currentPrice, int windowMinutes, double threshold,
                LocalDateTime observedAt) throws SQLException {
            if (triggerTime == null || currentPrice == null || currentPrice.signum() <= 0) {
                return Confirmation.UNVERIFIABLE;
            }
            LocalDateTime firstBar = triggerTime.truncatedTo(ChronoUnit.MINUTES);
            if (!firstBar.equals(triggerTime)) firstBar = firstBar.plusMinutes(1);
            LocalDateTime end = firstBar.plusMinutes(windowMinutes);
            if (end.isAfter(observedAt)) return Confirmation.PENDING;
            String sql = """
                    SELECT count(), countIf(high > 0 AND low > 0 AND open_time = toStartOfMinute(open_time)),
                           max(high), min(low)
                    FROM kline_data FINAL WHERE symbol = ? AND `interval` = '1m'
                      AND open_time >= fromUnixTimestamp64Milli(?, 'UTC')
                      AND open_time < fromUnixTimestamp64Milli(?, 'UTC')
                    """;
            try (PreparedStatement ps = clickhouse.prepareStatement(sql)) {
                bindClickHouseWindow(ps, symbol, firstBar, end);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next() || rs.getLong(1) != windowMinutes || rs.getLong(2) != windowMinutes) {
                        return Confirmation.UNVERIFIABLE;
                    }
                    BigDecimal maxHigh = rs.getBigDecimal(3);
                    BigDecimal minLow = rs.getBigDecimal(4);
                    BigDecimal movement = BigDecimal.valueOf(threshold);
                    boolean confirmed;
                    if ("PRICE_SPIKE".equals(type)) {
                        confirmed = maxHigh.compareTo(currentPrice.multiply(BigDecimal.ONE.add(movement))) >= 0;
                    } else if ("PRICE_DROP".equals(type)) {
                        confirmed = minLow.compareTo(currentPrice.multiply(BigDecimal.ONE.subtract(movement))) <= 0;
                    } else {
                        return Confirmation.UNVERIFIABLE;
                    }
                    return confirmed ? Confirmation.CONFIRMED : Confirmation.NOT_CONFIRMED;
                }
            }
        }

    }
}
