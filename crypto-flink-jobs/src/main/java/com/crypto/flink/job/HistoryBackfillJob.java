package com.crypto.flink.job;

import com.crypto.flink.config.FlinkCheckpointUtils;
import com.crypto.flink.source.ClickHouseJdbcInputFormat;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.RuntimeExecutionMode;
import org.apache.flink.api.common.typeinfo.TypeInformation;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.types.Row;
import org.apache.flink.util.ParameterTool;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
/**
 * 批流一体：历史数据回填作业
 *
 * <p>
 * 使用 Flink BATCH 模式从 ClickHouse ODS 层 (kline_data) 读取历史 K 线数据，
 * 计算技术指标后回填至 DWS (dws_kline_1m) 和 ADS (ads_feature_snapshot_1m) 层。
 * </p>
 *
 * <h3>使用场景：</h3>
 * <ul>
 *   <li>DWS/ADS 表新建后，需要从 ODS 历史数据补算</li>
 *   <li>指标计算逻辑变更后，需要重新计算历史数据</li>
 *   <li>数据修复/校验</li>
 * </ul>
 *
 * <h3>执行方式：</h3>
 * <pre>
 * flink run --class com.crypto.flink.job.HistoryBackfillJob \
 *   crypto-flink-jobs-1.0.0-shaded.jar \
 *   --clickhouse.url jdbc:clickhouse://clickhouse:8123/crypto_data \
 *   --clickhouse.password 123456 \
 *   --backfill.days 30 \
 *   --backfill.symbol BTC-USDT
 * </pre>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
public class HistoryBackfillJob {

    private static final int RSI_PERIOD = 14;
    private static final int BATCH_SIZE = 5000;

    public static void main(String[] args) throws Exception {
        final ParameterTool params = ParameterTool.fromArgs(args);

        String clickhouseUrl = params.get("clickhouse.url",
                System.getProperty("clickhouse.url", "jdbc:clickhouse://clickhouse:8123/crypto_data?serverTimezone=UTC"));
        String clickhousePassword = params.get("clickhouse.password",
                System.getProperty("clickhouse.password", ""));
        int backfillDays = params.getInt("backfill.days", 30);
        String symbol = params.get("backfill.symbol", ""); // empty = all symbols

        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.setRuntimeMode(RuntimeExecutionMode.BATCH);
        env.getConfig().setGlobalJobParameters(params);
        env.setParallelism(params.getInt("parallelism", 1));
        FlinkCheckpointUtils.configure(env, params);

        log.info("History Backfill Job starting: days={}, symbol={}", backfillDays, symbol.isEmpty() ? "ALL" : symbol);

        // ── Step 1: Read ODS kline_data from ClickHouse via JDBC (streaming cursor, no OOM risk) ──
        // Uses ClickHouseJdbcInputFormat — a BOUNDED RichInputFormat that opens a JDBC cursor and
        // reads rows one-by-one via ResultSet, instead of loading everything into a List first.
        String query = buildOdsQuery(symbol, backfillDays);
        ClickHouseJdbcInputFormat inputFormat = ClickHouseJdbcInputFormat.builder()
                .url(clickhouseUrl)
                .password(clickhousePassword)
                .query(query)
                .fetchSize(BATCH_SIZE)
                .build();

        DataStream<Row> odsStream = env.createInput(inputFormat, TypeInformation.of(Row.class))
                .name("ClickHouse ODS JDBC Source");

        // ── Step 2: Process & write to DWS/ADS via JDBC batch inserts ──
        odsStream.keyBy(row -> (String) row.getField(0)) // keyBy symbol
                .process(new BackfillProcessFunction(clickhouseUrl, clickhousePassword))
                .name("Backfill DWS/ADS Writer");

        env.execute("History Backfill Job (days=" + backfillDays + ")");
    }

    private static String buildOdsQuery(String symbol, int days) {
        StringBuilder sb = new StringBuilder();
        sb.append("SELECT symbol, `interval`, open_time, close_time, open, high, low, close, volume, quote_volume ");
        sb.append("FROM kline_data ");
        sb.append("WHERE close_time >= now() - INTERVAL ").append(days).append(" DAY ");
        if (symbol != null && !symbol.isEmpty()) {
            sb.append("AND symbol = '").append(symbol.replace("'", "")).append("' ");
        }
        sb.append("ORDER BY symbol, close_time ASC");
        return sb.toString();
    }

    /**
     * Keyed process function that accumulates klines per symbol,
     * computes RSI/momentum/volatility features, and batch-writes to DWS & ADS.
     */
    static class BackfillProcessFunction
            extends org.apache.flink.streaming.api.functions.KeyedProcessFunction<String, Row, String> {

        private final String clickhouseUrl;
        private final String clickhousePassword;
        private transient List<Row> buffer;

        BackfillProcessFunction(String clickhouseUrl, String clickhousePassword) {
            this.clickhouseUrl = clickhouseUrl;
            this.clickhousePassword = clickhousePassword;
        }

        @Override
        public void open(org.apache.flink.api.common.functions.OpenContext openContext) {
            buffer = new ArrayList<>();
        }

        @Override
        public void processElement(Row row,
                                   org.apache.flink.streaming.api.functions.KeyedProcessFunction<String, Row, String>.Context ctx,
                                   org.apache.flink.util.Collector<String> out) throws Exception {
            buffer.add(row);
            if (buffer.size() >= BATCH_SIZE) {
                flush(out);
            }
        }

        @Override
        public void close() throws Exception {
            if (buffer != null && !buffer.isEmpty()) {
                flush(null);
            }
        }

        private void flush(org.apache.flink.util.Collector<String> out) throws Exception {
            if (buffer.isEmpty()) return;

            try (Connection conn = DriverManager.getConnection(clickhouseUrl, "default", clickhousePassword)) {
                writeDws(conn);
                writeAds(conn);
                String msg = "Backfilled " + buffer.size() + " rows for " + buffer.get(0).getField(0);
                log.info(msg);
                if (out != null) out.collect(msg);
            }
            buffer.clear();
        }

        private void writeDws(Connection conn) throws Exception {
            String sql = "INSERT INTO dws_kline_1m (symbol, window_start, window_end, " +
                    "open, high, low, close, volume, trade_count, vwap, change_pct) VALUES (?,?,?,?,?,?,?,?,?,?,?)";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (Row row : buffer) {
                    String symbol = (String) row.getField(0);
                    Timestamp openTime = (Timestamp) row.getField(2);
                    Timestamp closeTime = (Timestamp) row.getField(3);
                    BigDecimal open = (BigDecimal) row.getField(4);
                    BigDecimal high = (BigDecimal) row.getField(5);
                    BigDecimal low = (BigDecimal) row.getField(6);
                    BigDecimal close = (BigDecimal) row.getField(7);
                    BigDecimal volume = (BigDecimal) row.getField(8);

                    BigDecimal changePct = BigDecimal.ZERO;
                    if (open != null && open.compareTo(BigDecimal.ZERO) != 0 && close != null) {
                        changePct = close.subtract(open)
                                .divide(open, 6, RoundingMode.HALF_UP)
                                .multiply(BigDecimal.valueOf(100));
                    }

                    BigDecimal vwap = BigDecimal.ZERO;
                    if (high != null && low != null && close != null) {
                        vwap = high.add(low).add(close).divide(BigDecimal.valueOf(3), 8, RoundingMode.HALF_UP);
                    }

                    ps.setString(1, symbol);
                    ps.setTimestamp(2, openTime);
                    ps.setTimestamp(3, closeTime);
                    ps.setObject(4, open);
                    ps.setObject(5, high);
                    ps.setObject(6, low);
                    ps.setObject(7, close);
                    ps.setObject(8, volume);
                    ps.setInt(9, 0); // trade_count not available in kline aggregate
                    ps.setObject(10, vwap);
                    ps.setObject(11, changePct);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        }

        private void writeAds(Connection conn) throws Exception {
            if (buffer.size() < RSI_PERIOD) return;

            String sql = "INSERT INTO ads_feature_snapshot_1m (symbol, snapshot_time, " +
                    "rsi_14, momentum_10, volatility_20, trend_strength) VALUES (?,?,?,?,?,?)";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                List<BigDecimal> closes = new ArrayList<>();
                for (Row row : buffer) {
                    BigDecimal close = (BigDecimal) row.getField(7);
                    closes.add(close != null ? close : BigDecimal.ZERO);
                }

                for (int i = RSI_PERIOD; i < closes.size(); i++) {
                    Row row = buffer.get(i);
                    Timestamp closeTime = (Timestamp) row.getField(3);
                    String symbol = (String) row.getField(0);

                    // RSI-14
                    double rsi = computeRsi(closes, i, RSI_PERIOD);
                    // Momentum-10
                    double momentum = i >= 10 ? closes.get(i).subtract(closes.get(i - 10)).doubleValue() : 0.0;
                    // Volatility-20 (stdev of log returns)
                    double volatility = computeVolatility(closes, i, Math.min(20, i));
                    // Trend strength (simple: normalized distance from SMA-20)
                    double trend = computeTrendStrength(closes, i, Math.min(20, i));

                    ps.setString(1, symbol);
                    ps.setTimestamp(2, closeTime);
                    ps.setDouble(3, rsi);
                    ps.setDouble(4, momentum);
                    ps.setDouble(5, volatility);
                    ps.setDouble(6, trend);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        }

        private double computeRsi(List<BigDecimal> closes, int idx, int period) {
            double avgGain = 0, avgLoss = 0;
            for (int i = idx - period + 1; i <= idx; i++) {
                double change = closes.get(i).subtract(closes.get(i - 1)).doubleValue();
                if (change > 0) avgGain += change;
                else avgLoss += Math.abs(change);
            }
            avgGain /= period;
            avgLoss /= period;
            if (avgLoss == 0) return 100.0;
            double rs = avgGain / avgLoss;
            return 100.0 - (100.0 / (1.0 + rs));
        }

        private double computeVolatility(List<BigDecimal> closes, int idx, int period) {
            if (period < 2) return 0.0;
            List<Double> logReturns = new ArrayList<>();
            for (int i = idx - period + 1; i <= idx; i++) {
                if (closes.get(i - 1).compareTo(BigDecimal.ZERO) > 0) {
                    logReturns.add(Math.log(closes.get(i).doubleValue() / closes.get(i - 1).doubleValue()));
                }
            }
            if (logReturns.isEmpty()) return 0.0;
            double mean = logReturns.stream().mapToDouble(d -> d).average().orElse(0.0);
            double variance = logReturns.stream().mapToDouble(d -> (d - mean) * (d - mean)).average().orElse(0.0);
            return Math.sqrt(variance);
        }

        private double computeTrendStrength(List<BigDecimal> closes, int idx, int period) {
            if (period < 1) return 0.0;
            double sum = 0;
            for (int i = idx - period + 1; i <= idx; i++) {
                sum += closes.get(i).doubleValue();
            }
            double sma = sum / period;
            double current = closes.get(idx).doubleValue();
            if (sma == 0) return 0.0;
            return (current - sma) / sma * 100.0;
        }
    }
}
