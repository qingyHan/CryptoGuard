package com.crypto.flink.sink;

import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.JsonUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.connector.sink2.Sink;
import org.apache.flink.api.connector.sink2.SinkWriter;
import org.apache.flink.api.connector.sink2.WriterInitContext;

import java.io.IOException;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * TradeEvent -> ClickHouse (ODS + trade_details)
 */
@Slf4j
public class TradeClickHouseSink implements Sink<TradeEvent> {

    private static final long serialVersionUID = 1L;
    private static final int BATCH_SIZE = 200;

    private final String clickhouseUrl;
    private final String password;

    public TradeClickHouseSink(String clickhouseUrl, String password) {
        this.clickhouseUrl = clickhouseUrl;
        this.password = password;
    }

    @Override
    public SinkWriter<TradeEvent> createWriter(WriterInitContext context) throws IOException {
        return new TradeClickHouseSinkWriter(clickhouseUrl, password);
    }

    private static class TradeClickHouseSinkWriter implements SinkWriter<TradeEvent> {

        private final String clickhouseUrl;
        private final String password;
        private Connection connection;
        private PreparedStatement tradeDetailsStmt;
        private PreparedStatement odsStmt;
        private final List<TradeEvent> buffer = new ArrayList<>(BATCH_SIZE);

        public TradeClickHouseSinkWriter(String clickhouseUrl, String password) {
            this.clickhouseUrl = clickhouseUrl;
            this.password = password;
            try {
                establishConnection();
            } catch (Exception e) {
                throw new RuntimeException("ClickHouse connection init failed", e);
            }
        }

        @Override
        public void write(TradeEvent element, Context context) throws IOException {
            if (element == null || !element.isValid()) {
                return;
            }
            buffer.add(element);
            if (buffer.size() >= BATCH_SIZE) {
                flush();
            }
        }

        @Override
        public void flush(boolean endOfInput) throws IOException {
            flush();
        }

        private void flush() throws IOException {
            if (buffer.isEmpty()) {
                return;
            }
            try {
                establishConnection();
                for (TradeEvent event : buffer) {
                    appendTradeDetails(event);
                    appendOds(event);
                }
                tradeDetailsStmt.executeBatch();
                odsStmt.executeBatch();
                connection.commit();
                buffer.clear();
            } catch (Exception e) {
                try {
                    if (connection != null) {
                        connection.rollback();
                    }
                } catch (Exception ignore) {
                    // ignore
                }
                throw new IOException("flush trade batch failed", e);
            }
        }

        private void appendTradeDetails(TradeEvent event) throws Exception {
            LocalDateTime eventTime = toDateTime(event.getEventTime());
            BigDecimal amount = event.getPrice().multiply(event.getQuantity());
            tradeDetailsStmt.setTimestamp(1, Timestamp.valueOf(eventTime));
            tradeDetailsStmt.setString(2, event.getSymbol());
            tradeDetailsStmt.setLong(3, event.getTradeId() == null ? 0L : event.getTradeId());
            tradeDetailsStmt.setBigDecimal(4, event.getPrice());
            tradeDetailsStmt.setBigDecimal(5, event.getQuantity());
            tradeDetailsStmt.setBigDecimal(6, amount);
            tradeDetailsStmt.setInt(7, event.getIsBuyerMaker() != null && event.getIsBuyerMaker() ? 1 : 0);
            tradeDetailsStmt.setTimestamp(8, Timestamp.valueOf(LocalDateTime.now()));
            tradeDetailsStmt.addBatch();
        }

        private void appendOds(TradeEvent event) throws Exception {
            LocalDateTime eventTime = toDateTime(event.getEventTime());
            LocalDateTime ingestTime = LocalDateTime.now();
            BigDecimal quoteQty = event.getPrice().multiply(event.getQuantity());
            odsStmt.setString(1, safe(event.getSourceExchange()));
            odsStmt.setString(2, safe(event.getSourceSymbol()));
            odsStmt.setString(3, event.getSymbol());
            odsStmt.setTimestamp(4, Timestamp.valueOf(eventTime));
            odsStmt.setTimestamp(5, Timestamp.valueOf(ingestTime));
            odsStmt.setString(6, event.getTradeId() == null ? "" : String.valueOf(event.getTradeId()));
            odsStmt.setString(7, event.getIsBuyerMaker() != null && event.getIsBuyerMaker() ? "SELL" : "BUY");
            odsStmt.setBigDecimal(8, event.getPrice());
            odsStmt.setBigDecimal(9, event.getQuantity());
            odsStmt.setBigDecimal(10, quoteQty);
            odsStmt.setInt(11, event.getLatencyMs() == null ? 0 : event.getLatencyMs().intValue());
            odsStmt.setBigDecimal(12, event.getDqScore() == null ? BigDecimal.ONE : event.getDqScore());
            odsStmt.setString(13, JsonUtil.toJson(event));
            odsStmt.addBatch();
        }

        private void establishConnection() throws Exception {
            if (connection != null && !connection.isClosed()) {
                return;
            }
            Properties props = new Properties();
            props.setProperty("user", "default");
            if (password != null && !password.isBlank()) {
                props.setProperty("password", password);
            }
            Class.forName("com.clickhouse.jdbc.ClickHouseDriver");
            connection = DriverManager.getConnection(clickhouseUrl, props);
            connection.setAutoCommit(false);

            String tradeSql = "INSERT INTO trade_details " +
                    "(event_time, symbol, trade_id, price, quantity, amount, is_buyer_maker, insert_time) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
            tradeDetailsStmt = connection.prepareStatement(tradeSql);

            String odsSql = "INSERT INTO ods_trade_raw " +
                    "(exchange, source_symbol, std_symbol, event_time, ingest_time, trade_id, side, price, qty, quote_qty, latency_ms, dq_score, raw_json) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
            odsStmt = connection.prepareStatement(odsSql);
        }

        private LocalDateTime toDateTime(Long ts) {
            if (ts == null || ts <= 0) {
                return LocalDateTime.now();
            }
            return java.time.Instant.ofEpochMilli(ts)
                    .atZone(java.time.ZoneId.systemDefault())
                    .toLocalDateTime();
        }

        private String safe(String value) {
            return value == null ? "" : value;
        }

        @Override
        public void close() throws Exception {
            flush();
            if (tradeDetailsStmt != null) {
                tradeDetailsStmt.close();
            }
            if (odsStmt != null) {
                odsStmt.close();
            }
            if (connection != null) {
                connection.close();
            }
        }
    }
}

