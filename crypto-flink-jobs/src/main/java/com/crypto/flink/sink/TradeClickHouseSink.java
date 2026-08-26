package com.crypto.flink.sink;

import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.JsonUtil;
import com.crypto.flink.config.ClickHouseJdbcUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.connector.sink2.Sink;
import org.apache.flink.api.connector.sink2.SinkWriter;
import org.apache.flink.api.connector.sink2.WriterInitContext;

import java.io.IOException;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Properties;

/**
 * TradeEvent 写入 canonical {@code ods_trade_raw}，并在主写成功后 best-effort 投影到
 * legacy {@code trade_details}。主表失败会让 Flink task 失败并恢复；legacy 失败只记录
 * 指标/日志，不得回滚或重放已经提交的主表批次。
 */
@Slf4j
public class TradeClickHouseSink implements Sink<TradeEvent> {

    private static final long serialVersionUID = 1L;
    private static final int BATCH_SIZE = 200;
    private static final long FLUSH_INTERVAL_MS = 5000L;

    private final String clickhouseUrl;
    private final String password;

    public TradeClickHouseSink(String clickhouseUrl, String password) {
        this.clickhouseUrl = clickhouseUrl;
        this.password = password;
    }

    @Override
    public SinkWriter<TradeEvent> createWriter(WriterInitContext context) throws IOException {
        return new TradeClickHouseSinkWriter(clickhouseUrl, password,
                context.getProcessingTimeService());
    }

    static final class TradeClickHouseSinkWriter extends AbstractClickHouseSinkWriter<TradeEvent> {

        private static final BigDecimal MAX_DECIMAL_18_8 = new BigDecimal("9999999999.99999999");
        private static final BigDecimal MAX_DECIMAL_20_8 = new BigDecimal("999999999999.99999999");
        private static final long MAX_UINT32 = 0xFFFF_FFFFL;
        private static final int MAX_TRADE_DECIMAL_SCALE = 8;
        private static final int MAX_DQ_SCORE_SCALE = 4;
        private static final String ODS_INSERT_SQL = "INSERT INTO ods_trade_raw "
                + "(exchange, source_symbol, std_symbol, event_time, ingest_time, trade_id, side, "
                + "price, qty, quote_qty, latency_ms, dq_score, raw_json) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        private static final String LEGACY_INSERT_SQL = "INSERT INTO trade_details "
                + "(event_time, symbol, trade_id, price, quantity, amount, is_buyer_maker, insert_time) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)";

        private final String clickhouseUrl;
        private final String password;
        private transient Connection legacyConnection;
        private transient PreparedStatement legacyStatement;

        TradeClickHouseSinkWriter(String clickhouseUrl, String password,
                org.apache.flink.api.common.operators.ProcessingTimeService processingTimeService) {
            super(clickhouseUrl, password, BATCH_SIZE, processingTimeService, FLUSH_INTERVAL_MS);
            this.clickhouseUrl = clickhouseUrl;
            this.password = password;
        }

        @Override
        public void write(TradeEvent event, Context context) throws IOException, InterruptedException {
            if (event == null || !event.isValid() || !isPersistable(event)) {
                return;
            }
            super.write(event, context);
        }

        @Override
        protected String getInsertSql() {
            return ODS_INSERT_SQL;
        }

        @Override
        protected String getTableName() {
            return "ods_trade_raw";
        }

        @Override
        protected void bindRow(PreparedStatement statement, TradeEvent event) throws SQLException {
            LocalDateTime eventTime = toDateTime(event.getEventTime());
            LocalDateTime ingestTime = toIngestTime(event);
            BigDecimal quoteQuantity = event.getPrice().multiply(event.getQuantity());
            statement.setString(1, safe(event.getSourceExchange()));
            statement.setString(2, safe(event.getSourceSymbol()));
            statement.setString(3, event.getSymbol());
            statement.setTimestamp(4, toTimestamp(eventTime));
            statement.setTimestamp(5, toTimestamp(ingestTime));
            statement.setString(6, event.getTradeId() == null ? "" : event.getTradeId().toString());
            statement.setString(7,
                    Boolean.TRUE.equals(event.getIsBuyerMaker()) ? "SELL" : "BUY");
            statement.setBigDecimal(8, event.getPrice());
            statement.setBigDecimal(9, event.getQuantity());
            statement.setBigDecimal(10, quoteQuantity);
            statement.setLong(11, event.getLatencyMs() == null ? 0L : event.getLatencyMs());
            statement.setBigDecimal(12, event.getDqScore() == null ? BigDecimal.ONE : event.getDqScore());
            statement.setString(13, JsonUtil.toJson(event));
        }

        @Override
        protected void writeSecondaryProjection(List<TradeEvent> committedRows) {
            if (committedRows.isEmpty()) {
                return;
            }
            try {
                ensureLegacyConnection();
                for (TradeEvent event : committedRows) {
                    bindLegacyRow(event);
                    legacyStatement.addBatch();
                }
                legacyStatement.executeBatch();
            } catch (Exception legacyFailure) {
                resetLegacyConnection();
                log.warn("Legacy trade_details projection skipped after canonical commit: size={}, error={}",
                        committedRows.size(), legacyFailure.getMessage());
            }
        }

        @Override
        public void close() throws Exception {
            Exception primaryFailure = null;
            try {
                super.close();
            } catch (Exception failure) {
                primaryFailure = failure;
            } finally {
                resetLegacyConnection();
            }
            if (primaryFailure != null) {
                throw primaryFailure;
            }
        }

        static boolean isPersistable(TradeEvent event) {
            if (event.getPrice() == null || event.getQuantity() == null) {
                return false;
            }
            BigDecimal price = event.getPrice().abs();
            BigDecimal quantity = event.getQuantity().abs();
            boolean inRange = event.getLatencyMs() == null
                    || (event.getLatencyMs() >= 0 && event.getLatencyMs() <= MAX_UINT32);
            inRange = inRange && price.compareTo(MAX_DECIMAL_18_8) <= 0
                    && quantity.compareTo(MAX_DECIMAL_18_8) <= 0
                    && !exceedsStorageScale(price, MAX_TRADE_DECIMAL_SCALE)
                    && !exceedsStorageScale(quantity, MAX_TRADE_DECIMAL_SCALE)
                    && !exceedsStorageScale(price.multiply(quantity), MAX_TRADE_DECIMAL_SCALE)
                    && price.multiply(quantity).compareTo(MAX_DECIMAL_20_8) <= 0
                    && (event.getDqScore() == null
                    || !exceedsStorageScale(event.getDqScore(), MAX_DQ_SCORE_SCALE));
            if (!inRange) {
                log.warn("Out-of-range trade skipped: symbol={}, tradeId={}, price={}, quantity={}",
                        event.getSymbol(), event.getTradeId(), event.getPrice(), event.getQuantity());
            }
            return inRange;
        }

        private static boolean exceedsStorageScale(BigDecimal value, int maxScale) {
            return value.stripTrailingZeros().scale() > maxScale;
        }

        private void ensureLegacyConnection() throws SQLException {
            if (legacyConnection != null && !legacyConnection.isClosed()) {
                return;
            }
            Properties properties = new Properties();
            properties.setProperty("user", "default");
            if (password != null && !password.isBlank()) {
                properties.setProperty("password", password);
            }
            legacyConnection = ClickHouseJdbcUtils.openConnection(clickhouseUrl, properties);
            legacyStatement = legacyConnection.prepareStatement(LEGACY_INSERT_SQL);
        }

        private void bindLegacyRow(TradeEvent event) throws SQLException {
            LocalDateTime eventTime = toDateTime(event.getEventTime());
            legacyStatement.setTimestamp(1, toTimestamp(eventTime));
            legacyStatement.setString(2, event.getSymbol());
            legacyStatement.setLong(3, event.getTradeId() == null ? 0L : event.getTradeId());
            legacyStatement.setBigDecimal(4, event.getPrice());
            legacyStatement.setBigDecimal(5, event.getQuantity());
            legacyStatement.setBigDecimal(6, event.getPrice().multiply(event.getQuantity()));
            legacyStatement.setInt(7, Boolean.TRUE.equals(event.getIsBuyerMaker()) ? 1 : 0);
            legacyStatement.setTimestamp(8, toTimestamp(DateTimeUtil.nowUtc()));
        }

        private void resetLegacyConnection() {
            closeQuietly(legacyStatement);
            closeQuietly(legacyConnection);
            legacyStatement = null;
            legacyConnection = null;
        }

        private static LocalDateTime toDateTime(Long timestamp) {
            return timestamp == null || timestamp <= 0L
                    ? DateTimeUtil.nowUtc()
                    : DateTimeUtil.timestampToUtcDateTime(timestamp);
        }

        private static LocalDateTime toIngestTime(TradeEvent event) {
            Long timestamp = event.getIngestTime();
            return timestamp == null || timestamp <= 0
                    ? DateTimeUtil.nowUtc()
                    : DateTimeUtil.timestampToUtcDateTime(timestamp);
        }

        private static String safe(String value) {
            return value == null ? "" : value;
        }
    }
}
