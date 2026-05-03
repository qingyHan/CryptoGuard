package com.crypto.flink.job;

import com.crypto.flink.config.ClickHouseJdbcUtils;
import com.crypto.flink.config.FlinkCheckpointUtils;
import com.crypto.flink.config.FlinkJobParameterUtils;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.connector.sink2.Sink;
import org.apache.flink.api.connector.sink2.SinkWriter;
import org.apache.flink.api.connector.sink2.WriterInitContext;
import org.apache.flink.api.common.RuntimeExecutionMode;
import org.apache.flink.api.common.typeinfo.TypeInformation;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.functions.ProcessFunction;
import org.apache.flink.types.Row;
import org.apache.flink.util.Collector;
import org.apache.flink.util.ParameterTool;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * DWD → DWS 批量 K 线聚合作业。
 *
 * <p>
 * 本作业用于历史修复和批量补偿，不属于主实时链路。主实时 K 线链路仍由
 * {@code KlineAggregationJob} 消费 Kafka 流并写入 DWS/告警 topic；本作业的
 * {@code NoOpSink} 仅用于驱动 Flink BATCH 执行图，让真正的 ClickHouse 写入在
 * {@code processElement} 中按批次完成。
 * </p>
 *
 * <p>
 * 修复架构问题 A2：当前 {@code KlineAggregationJob} 直接从原始 Kafka 流写入 {@code dws_kline_1m}，
 * 绕过了 DWD 清洗层（{@code dwd_trade_norm}），导致 DWS 数据可能包含未经质量过滤的交易。
 * </p>
 *
 * <h3>数据流（修正后）</h3>
 * <pre>
 *  Kafka → TradeIngestJob → ods_trade_raw
 *               ↓
 *          DwdEtlJob → dwd_trade_norm  (dqScore &gt; 0.5, 去重)
 *               ↓
 *     DwdToKlineAggJob → dws_kline_1m  ← 本作业，聚合干净明细为 1m K 线
 * </pre>
 *
 * <h3>运行方式</h3>
 * <pre>
 * flink run --class com.crypto.flink.job.DwdToKlineAggJob \
 *   crypto-flink-jobs-1.0.0-shaded.jar \
 *   --clickhouse.url jdbc:clickhouse://clickhouse:8123/crypto_data \
 *   --clickhouse.password ${CLICKHOUSE_PASSWORD} \
 *   --lookback.minutes 5 \
 *   --backfill.mode false
 * </pre>
 *
 * <h3>长期演进计划</h3>
 * <p>
 * 理想路径是 {@code DwdEtlJob} 额外写入 {@code crypto-dwd-trades} Kafka Topic，
 * 由 {@code KlineAggregationJob} 改为订阅该 Topic（而非原始 {@code crypto-trades}），
 * 实现真正的流式 DWD→DWS 链路。本作业作为过渡阶段的批量补偿机制。
 * </p>
 *
 * @author Qingyang Han
 * @since 2.1.0
 */
@Slf4j
public class DwdToKlineAggJob {

    private static final int DEFAULT_LOOKBACK_MINUTES = 5;
    /** 最大回填模式（30天），用于历史补算 */
    private static final int MAX_BACKFILL_MINUTES = 43_200; // 30 days
    private static final DateTimeFormatter CLICKHOUSE_DT_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public static void main(String[] args) throws Exception {
        final ParameterTool params = ParameterTool.fromArgs(args);

        String clickhouseUrl = params.get("clickhouse.url",
                System.getProperty("clickhouse.url", "jdbc:clickhouse://clickhouse:8123/crypto_data?serverTimezone=UTC"));
        String password = FlinkJobParameterUtils.resolveClickHousePassword(params);
        int lookbackMinutes = params.getInt("lookback.minutes", DEFAULT_LOOKBACK_MINUTES);
        boolean backfillMode = params.getBoolean("backfill.mode", false);
        if (backfillMode) {
            lookbackMinutes = params.getInt("backfill.minutes", MAX_BACKFILL_MINUTES);
        }

        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.setRuntimeMode(RuntimeExecutionMode.BATCH);
        env.setParallelism(params.getInt("parallelism", 2));
        env.getConfig().setGlobalJobParameters(params);
        FlinkCheckpointUtils.configure(env, params);

        log.info("DwdToKlineAggJob starting: lookback={}min, backfillMode={}", lookbackMinutes, backfillMode);

        // 1. Read qualifying DWD rows within lookback window
        List<Row> dwdRows = readDwdRows(clickhouseUrl, password, lookbackMinutes);
        if (dwdRows.isEmpty()) {
            log.info("No DWD rows in the last {} minutes. Nothing to aggregate.", lookbackMinutes);
            return;
        }
        log.info("Loaded {} DWD trade rows for aggregation", dwdRows.size());

        // 2. Create DataStream and aggregate to 1m K-lines
        DataStream<Row> stream = env.fromData(dwdRows, TypeInformation.of(Row.class))
                .name("dwd_trade_norm reader");

        stream.keyBy(row -> (String) row.getField(0))  // key by std_symbol
              .process(new KlineAggregateFunction(clickhouseUrl, password))
              .name("1m kline aggregator")
              .sinkTo(new NoOpSink<>())
              .name("(no-op — writes happen inside KlineAggregateFunction)");

        env.execute("DWD→DWS 1m Kline Aggregation (lookback=" + lookbackMinutes + "min)");
    }

    // ─── No-op Sink (Flink 2.0 Sink API) ─────────────────────────────────────

    /**
     * Discards all elements. Required terminal operation when the real writes
     * happen inside an upstream {@link ProcessFunction}.
     */
    private static final class NoOpSink<T> implements Sink<T> {
        private static final long serialVersionUID = 1L;

        @Override
        public SinkWriter<T> createWriter(WriterInitContext context) {
            return new SinkWriter<T>() {
                @Override public void write(T element, Context ctx) {}
                @Override public void flush(boolean endOfInput) {}
                @Override public void close() {}
            };
        }
    }

    // ─── JDBC reader ──────────────────────────────────────────────────────────

    /**
     * 从 dwd_trade_norm 读取近期交易明细（已通过 DQ 过滤 + 去重的干净数据）。
     *
     * <p>读取字段：std_symbol, event_time (floor to minute), price, qty</p>
     */
    private static List<Row> readDwdRows(String url, String password, int lookbackMinutes) throws Exception {
        String cutoff = DateTimeUtil.nowUtc()
                .minusMinutes(Math.max(0, lookbackMinutes))
                .format(CLICKHOUSE_DT_FORMATTER);
        String sql = "SELECT std_symbol, " +
                     "  toStartOfMinute(event_time) AS minute_ts, " +
                     "  price, qty " +
                     "FROM dwd_trade_norm " +
                     "WHERE event_time >= toDateTime('" + cutoff + "') " +
                     "ORDER BY std_symbol, minute_ts, event_time";

        List<Row> rows = new ArrayList<>();
        try (Connection conn = ClickHouseJdbcUtils.openConnection(url, "default", password);
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                rows.add(Row.of(
                        rs.getString(1),     // std_symbol
                        rs.getTimestamp(2),  // minute_ts
                        rs.getBigDecimal(3), // price
                        rs.getBigDecimal(4)  // qty
                ));
            }
        }
        return rows;
    }

    // ─── Aggregation ProcessFunction ──────────────────────────────────────────

    /**
     * 按 (symbol, 分钟时间戳) 分组，聚合 OHLCV，然后 INSERT/REPLACE 写入 dws_kline_1m。
     *
     * <p>
     * 与 KlineAggregationJob 的区别：数据来自 dwd_trade_norm（已清洗），
     * 而非原始 Kafka 流，保证 DWS 数据质量与 DWD 一致。
     * </p>
     */
    private static class KlineAggregateFunction extends ProcessFunction<Row, Void> {

        private static final String INSERT_DWS_SQL =
                "INSERT INTO dws_kline_1m " +
                "(std_symbol, open_time, close_time, open, high, low, close, volume, quote_volume, trades) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

        private final String url;
        private final String password;

        // keyed state: grouping in-memory within the BATCH execution
        private final Map<String, KlineAccumulator> accMap = new HashMap<>();

        KlineAggregateFunction(String url, String password) {
            this.url = url;
            this.password = password;
        }

        @Override
        public void processElement(Row row, Context ctx, Collector<Void> out) {
            String symbol  = (String) row.getField(0);
            Timestamp minute = (Timestamp) row.getField(1);
            BigDecimal price  = (BigDecimal) row.getField(2);
            BigDecimal qty    = (BigDecimal) row.getField(3);

            if (symbol == null || minute == null || price == null || qty == null) return;

            String key = symbol + "|" + minute.getTime();
            accMap.computeIfAbsent(key, k -> new KlineAccumulator(symbol, minute))
                  .add(price, qty);
        }

        @Override
        public void close() throws Exception {
            // Flush all accumulated K-lines to ClickHouse on job finish
            if (accMap.isEmpty()) return;

            try (Connection conn = ClickHouseJdbcUtils.openConnection(url, "default", password);
                 PreparedStatement stmt = conn.prepareStatement(INSERT_DWS_SQL)) {

                int batch = 0;
                for (KlineAccumulator acc : accMap.values()) {
                    Timestamp openTime = acc.openTime;
                    Timestamp closeTime = new Timestamp(acc.openTime.getTime() + 59_999L);

                    stmt.setString(1, acc.symbol);
                    stmt.setTimestamp(2, openTime);
                    stmt.setTimestamp(3, closeTime);
                    stmt.setBigDecimal(4, acc.open);
                    stmt.setBigDecimal(5, acc.high);
                    stmt.setBigDecimal(6, acc.low);
                    stmt.setBigDecimal(7, acc.close);
                    stmt.setBigDecimal(8, acc.volume);
                    stmt.setBigDecimal(9, acc.quoteVolume);
                    stmt.setInt(10, acc.tradeCount);
                    stmt.addBatch();

                    if (++batch % 1000 == 0) {
                        stmt.executeBatch();
                        log.debug("Flushed {} DWS kline rows", batch);
                    }
                }
                stmt.executeBatch();
                log.info("DwdToKlineAggJob: wrote {} dws_kline_1m rows from DWD source", accMap.size());
            } catch (Exception e) {
                log.error("Failed to flush DWS kline rows to ClickHouse", e);
                throw e;
            }
        }
    }

    // ─── Accumulator ──────────────────────────────────────────────────────────

    private static class KlineAccumulator {
        final String symbol;
        final Timestamp openTime;
        BigDecimal open;
        BigDecimal high;
        BigDecimal low;
        BigDecimal close;
        BigDecimal volume = BigDecimal.ZERO;
        BigDecimal quoteVolume = BigDecimal.ZERO;
        int tradeCount = 0;

        KlineAccumulator(String symbol, Timestamp openTime) {
            this.symbol = symbol;
            this.openTime = openTime;
        }

        void add(BigDecimal price, BigDecimal qty) {
            if (open == null) {
                open = price;
                high = price;
                low = price;
            } else {
                if (price.compareTo(high) > 0) high = price;
                if (price.compareTo(low) < 0) low = price;
            }
            close = price;
            volume = volume.add(qty);
            quoteVolume = quoteVolume.add(price.multiply(qty).setScale(8, RoundingMode.HALF_UP));
            tradeCount++;
        }
    }
}
