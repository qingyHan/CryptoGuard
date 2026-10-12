package com.crypto.flink.job;

import com.crypto.common.analytics.TechnicalFeatureSnapshotCalculator;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.SymbolUtils;
import com.crypto.flink.config.ClickHouseJdbcUtils;
import com.crypto.flink.config.FlinkCheckpointUtils;
import com.crypto.flink.config.FlinkJobParameterUtils;
import com.crypto.flink.source.ClickHouseJdbcInputFormat;
import com.crypto.flink.sink.MonotonicRowVersionGenerator;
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
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.format.DateTimeFormatter;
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
 *   --clickhouse.password ${CLICKHOUSE_PASSWORD} \
 *   --backfill.days 30 \
 *   --backfill.symbol BTC-USDT
 * </pre>
 */
@Slf4j
public class HistoryBackfillJob {

    private static final int RSI_PERIOD = 14;
    private static final int FAST_EMA_PERIOD = 12;
    private static final int SLOW_EMA_PERIOD = 26;
    private static final int TREND_EMA_PERIOD = 20;
    private static final int BATCH_SIZE = 5000;
    private static final int MAX_BUFFERED_ROWS = 50_000;
    private static final BigDecimal TREND_UPPER_RATIO = new BigDecimal("1.0010");
    private static final BigDecimal TREND_LOWER_RATIO = new BigDecimal("0.9990");
    static final String INSERT_DWS_SQL =
            "INSERT INTO dws_kline_1m (std_symbol, open_time, close_time, " +
                    "open, high, low, close, volume, quote_volume, trades, version) VALUES (?,?,?,?,?,?,?,?,?,?,?)";
    static final String INSERT_ADS_SQL =
            "INSERT INTO ads_feature_snapshot_1m (std_symbol, ts, rsi, macd, vol, trend) VALUES (?,?,?,?,?,?)";
    private static final DateTimeFormatter CLICKHOUSE_DT_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public static void main(String[] args) throws Exception {
        final ParameterTool params = ParameterTool.fromArgs(args);

        String clickhouseUrl = params.get("clickhouse.url",
                System.getProperty("clickhouse.url", "jdbc:clickhouse://clickhouse:8123/crypto_data?serverTimezone=UTC"));
        String clickhouseUser = resolveClickHouseUser(params);
        String clickhousePassword = FlinkJobParameterUtils.resolveClickHousePassword(params);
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
                .user(clickhouseUser)
                .password(clickhousePassword)
                .query(query)
                .fetchSize(BATCH_SIZE)
                .build();

        DataStream<Row> odsStream = env.createInput(inputFormat, TypeInformation.of(Row.class))
                .name("ClickHouse ODS JDBC Source");

        // ── Step 2: Process & write to DWS/ADS via JDBC batch inserts ──
        odsStream.keyBy(row -> normalizeSymbol((String) row.getField(0)))
                .process(new BackfillProcessFunction(clickhouseUrl, clickhouseUser, clickhousePassword))
                .name("Backfill DWS/ADS Writer");

        env.execute("History Backfill Job (days=" + backfillDays + ")");
    }

    static String buildOdsQuery(String symbol, int days) {
        String cutoff = DateTimeUtil.nowUtc()
                .minusDays(Math.max(0, days))
                .format(CLICKHOUSE_DT_FORMATTER);
        StringBuilder sb = new StringBuilder();
        sb.append("SELECT symbol, `interval`, open_time, close_time, open, high, low, close, volume, quote_volume, trades ");
        sb.append("FROM kline_data ");
        sb.append("WHERE `interval` = '1m' ");
        sb.append("AND close_time >= toDateTime('").append(cutoff).append("') ");
        if (symbol != null && !symbol.isBlank()) {
            String normalized = normalizeSymbol(symbol);
            if (!isSafeSymbolLiteral(normalized)) {
                throw new IllegalArgumentException("backfill.symbol is invalid");
            }
            sb.append("AND symbol = '").append(normalized).append("' ");
        }
        sb.append("ORDER BY symbol, close_time ASC");
        return sb.toString();
    }

    private static boolean isSafeSymbolLiteral(String symbol) {
        return symbol != null && symbol.matches("[A-Z0-9]+-[A-Z0-9]+");
    }

    /**
     * Keyed process function that accumulates klines per symbol,
     * computes RSI/MACD/volume/trend features, and batch-writes to DWS & ADS.
     */
    static class BackfillProcessFunction
            extends org.apache.flink.streaming.api.functions.KeyedProcessFunction<String, Row, String> {

        private final String clickhouseUrl;
        private final String clickhouseUser;
        private final String clickhousePassword;
        private transient java.util.Map<String, List<Row>> buffersBySymbol;
        private transient MonotonicRowVersionGenerator versionGenerator;
        private transient int bufferedRows;

        BackfillProcessFunction(String clickhouseUrl, String clickhouseUser, String clickhousePassword) {
            this.clickhouseUrl = clickhouseUrl;
            this.clickhouseUser = clickhouseUser;
            this.clickhousePassword = clickhousePassword;
        }

        @Override
        public void open(org.apache.flink.api.common.functions.OpenContext openContext) {
            buffersBySymbol = new java.util.HashMap<>();
            versionGenerator = new MonotonicRowVersionGenerator(
                    getRuntimeContext().getTaskInfo().getIndexOfThisSubtask());
            bufferedRows = 0;
        }

        @Override
        public void processElement(Row row,
                                   org.apache.flink.streaming.api.functions.KeyedProcessFunction<String, Row, String>.Context ctx,
                                   org.apache.flink.util.Collector<String> out) throws Exception {
            String bufferKey = normalizeSymbol((String) row.getField(0));
            List<Row> symbolRows = buffersBySymbol.computeIfAbsent(bufferKey, key -> new ArrayList<>());
            symbolRows.add(row);
            bufferedRows++;
            if (symbolRows.size() >= BATCH_SIZE) {
                flush(bufferKey, symbolRows, out);
            } else if (bufferedRows >= MAX_BUFFERED_ROWS) {
                var largest = buffersBySymbol.entrySet().stream()
                        .max(java.util.Comparator.comparingInt(entry -> entry.getValue().size()))
                        .orElse(null);
                if (largest != null) {
                    flush(largest.getKey(), largest.getValue(), out);
                }
            }
        }

        @Override
        public void close() throws Exception {
            if (buffersBySymbol == null || buffersBySymbol.isEmpty()) {
                return;
            }
            for (var entry : buffersBySymbol.entrySet()) {
                if (!entry.getValue().isEmpty()) {
                    flush(entry.getKey(), entry.getValue(), null);
                }
            }
        }

        private void flush(String bufferKey, List<Row> rows, org.apache.flink.util.Collector<String> out) throws Exception {
            if (rows == null || rows.isEmpty()) {
                return;
            }
            int flushedRows = rows.size();
            rows.sort(java.util.Comparator.comparing(
                    row -> (Timestamp) row.getField(2),
                    java.util.Comparator.nullsLast(Timestamp::compareTo)));

            try (Connection conn = ClickHouseJdbcUtils.openConnection(
                    clickhouseUrl, clickhouseUser, clickhousePassword)) {
                writeDws(conn, rows);
                writeAds(conn, rows);
                String msg = "Backfilled " + flushedRows + " rows for " + bufferKey;
                log.info(msg);
                if (out != null) {
                    out.collect(msg);
                }
            }
            rows.clear();
            bufferedRows = Math.max(0, bufferedRows - flushedRows);
        }

        private void writeDws(Connection conn, List<Row> rows) throws Exception {
            try (PreparedStatement ps = conn.prepareStatement(INSERT_DWS_SQL)) {
                for (Row row : rows) {
                    DwsKlineInsert insert = toDwsInsert(row);
                    if (insert == null) {
                        continue;
                    }

                    ps.setString(1, insert.stdSymbol());
                    ps.setTimestamp(2, insert.openTime());
                    ps.setTimestamp(3, insert.closeTime());
                    ps.setObject(4, insert.open());
                    ps.setObject(5, insert.high());
                    ps.setObject(6, insert.low());
                    ps.setObject(7, insert.close());
                    ps.setObject(8, insert.volume());
                    ps.setObject(9, insert.quoteVolume());
                    ps.setInt(10, insert.trades());
                    // 回填版本锚定到业务 openTime，不能因回填执行较晚而覆盖实时修正。
                    ps.setLong(11, versionGenerator.nextVersion(insert.openTime().toLocalDateTime()));
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        }

        private void writeAds(Connection conn, List<Row> rows) throws Exception {
            try (PreparedStatement ps = conn.prepareStatement(INSERT_ADS_SQL)) {
                List<BigDecimal> closes = new ArrayList<>();
                for (Row row : rows) {
                    BigDecimal close = extractPositiveClose(row);
                    if (close == null) {
                        continue;
                    }
                    closes.add(close);

                    AdsFeatureInsert insert = toAdsInsert(row, closes);
                    if (insert == null) {
                        continue;
                    }

                    ps.setString(1, insert.stdSymbol());
                    ps.setTimestamp(2, insert.ts());
                    ps.setBigDecimal(3, insert.rsi());
                    ps.setBigDecimal(4, insert.macd());
                    ps.setBigDecimal(5, insert.vol());
                    ps.setString(6, insert.trend());
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        }
    }

    private static String resolveClickHouseUser(ParameterTool params) {
        String fromArgs = params == null ? null : params.get("clickhouse.user", null);
        if (fromArgs != null && !fromArgs.isBlank()) {
            return fromArgs;
        }
        String fromProperty = System.getProperty("clickhouse.user");
        if (fromProperty != null && !fromProperty.isBlank()) {
            return fromProperty;
        }
        return System.getenv().getOrDefault("CLICKHOUSE_USER", "default");
    }

    record DwsKlineInsert(
            String stdSymbol,
            Timestamp openTime,
            Timestamp closeTime,
            BigDecimal open,
            BigDecimal high,
            BigDecimal low,
            BigDecimal close,
            BigDecimal volume,
            BigDecimal quoteVolume,
            int trades
    ) {}

    record AdsFeatureInsert(
            String stdSymbol,
            Timestamp ts,
            BigDecimal rsi,
            BigDecimal macd,
            BigDecimal vol,
            String trend
    ) {}

    static DwsKlineInsert toDwsInsert(Row row) {
        if (row == null) {
            return null;
        }
        String stdSymbol = normalizeSymbol((String) row.getField(0));
        Timestamp openTime = (Timestamp) row.getField(2);
        Timestamp closeTime = (Timestamp) row.getField(3);
        if (stdSymbol == null || stdSymbol.isBlank() || openTime == null || closeTime == null) {
            return null;
        }
        return new DwsKlineInsert(
                stdSymbol,
                openTime,
                closeTime,
                (BigDecimal) row.getField(4),
                (BigDecimal) row.getField(5),
                (BigDecimal) row.getField(6),
                (BigDecimal) row.getField(7),
                sanitizeNonNegative((BigDecimal) row.getField(8), 8),
                sanitizeNonNegative((BigDecimal) row.getField(9), 8),
                row.getArity() > 10 && row.getField(10) != null
                        ? Math.max(0, ((Number) row.getField(10)).intValue()) : 0);
    }

    static AdsFeatureInsert toAdsInsert(Row row, List<BigDecimal> closes) {
        if (row == null || closes == null || closes.isEmpty()) {
            return null;
        }
        String stdSymbol = normalizeSymbol((String) row.getField(0));
        Timestamp openTime = (Timestamp) row.getField(2);
        if (stdSymbol == null || stdSymbol.isBlank() || openTime == null) {
            return null;
        }

        BigDecimal rsi = TechnicalFeatureSnapshotCalculator.calculateRsi(closes, RSI_PERIOD);
        BigDecimal macd = TechnicalFeatureSnapshotCalculator.calculateMacd(closes, FAST_EMA_PERIOD, SLOW_EMA_PERIOD);
        if (rsi == null || macd == null) {
            return null;
        }

        String trend = TechnicalFeatureSnapshotCalculator.detectTrend(
                closes, TREND_EMA_PERIOD, TREND_UPPER_RATIO, TREND_LOWER_RATIO);
        return new AdsFeatureInsert(
                stdSymbol,
                openTime,
                rsi,
                macd,
                sanitizeNonNegative((BigDecimal) row.getField(8), 8),
                trend);
    }

    static BigDecimal extractPositiveClose(Row row) {
        if (row == null) {
            return null;
        }
        BigDecimal close = (BigDecimal) row.getField(7);
        if (close == null || close.compareTo(BigDecimal.ZERO) <= 0) {
            return null;
        }
        return close;
    }

    static BigDecimal sanitizeNonNegative(BigDecimal value, int scale) {
        if (value == null || value.compareTo(BigDecimal.ZERO) < 0) {
            return BigDecimal.ZERO.setScale(scale, RoundingMode.HALF_UP);
        }
        return value.setScale(scale, RoundingMode.HALF_UP);
    }

    static String normalizeSymbol(String rawSymbol) {
        return SymbolUtils.normalizeSymbol(rawSymbol);
    }
}
