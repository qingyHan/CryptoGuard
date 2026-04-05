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
    private static final int BATCH_SIZE = 1000;
    private static final long FLUSH_INTERVAL_MS = 5000;
    // ClickHouse JDBC Decimal64SerDe: scaled value must be in (-1e18, 1e18)
    // Decimal(18,8): max unscaled = 10^18 - 1 → max value ≈ 9999999999.99999999 (10 integer digits)
    // Decimal(20,8): despite 20 precision, JDBC still uses Decimal64 → same 1e18 limit
    //   max safe value = (10^18 - 1) / 10^8 ≈ 9999999999.99999999 (same as 18,8)
    private static final BigDecimal MAX_DECIMAL_18_8 = new BigDecimal("9999999999.99999999");
    private static final BigDecimal MAX_DECIMAL_20_8 = new BigDecimal("9999999999.99999999");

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
        private long lastFlushTime = System.currentTimeMillis();

        public TradeClickHouseSinkWriter(String clickhouseUrl, String password) {
            this.clickhouseUrl = clickhouseUrl;
            this.password = password;
            // Lazy init: 延迟到首次 flush() 时建立连接
            // 避免构造函数抛 RuntimeException 导致 Flink Task 永久 RESTARTING
            log.info("TradeClickHouseSinkWriter 初始化完成 (lazy connect): {}", clickhouseUrl);
        }

        @Override
        public void write(TradeEvent element, Context context) throws IOException {
            if (element == null || !element.isValid()) {
                return;
            }
            buffer.add(element);
            long now = System.currentTimeMillis();
            if (buffer.size() >= BATCH_SIZE || (now - lastFlushTime) >= FLUSH_INTERVAL_MS) {
                flush();
            }
        }

        @Override
        public void flush(boolean endOfInput) throws IOException {
            flush();
        }

        private void flush() {
            if (buffer.isEmpty()) {
                lastFlushTime = System.currentTimeMillis();
                return;
            }
            try {
                establishConnection();
                for (TradeEvent event : buffer) {
                    if (!isPersistable(event)) {
                        continue;
                    }
                    appendTradeDetails(event);
                    appendOds(event);
                }
                tradeDetailsStmt.executeBatch();
                odsStmt.executeBatch();
                // ClickHouse 不支持事务，无需 commit/rollback
                buffer.clear();
                lastFlushTime = System.currentTimeMillis();
            } catch (Exception e) {
                // 批量写入失败时重置连接，降级为逐条写入，绝不向上抛异常
                // 数据丢失优于 Flink Task 崩溃导致整个作业重启、进而丢失更多数据
                log.error("批量写入 trade 数据到 ClickHouse 失败，降级为逐条写入: {}", e.getMessage(), e);
                closeQuietly();
                fallbackInsert();
            }
        }

        /**
         * 降级策略：逐条重试写入，记录成功/失败计数，最终清空 buffer。
         */
        private void fallbackInsert() {
            log.warn("TradeClickHouseSink 降级为单条插入模式");
            int successCount = 0;
            int failureCount = 0;
            try {
                establishConnection();
            } catch (Exception e) {
                log.error("降级插入时无法重新建立连接: {}，丢弃 {} 条数据", e.getMessage(), buffer.size());
                buffer.clear();
                return;
            }
            for (TradeEvent event : buffer) {
                try {
                    if (!isPersistable(event)) {
                        continue;
                    }
                    appendTradeDetails(event);
                    tradeDetailsStmt.executeBatch();
                    appendOds(event);
                    odsStmt.executeBatch();
                    successCount++;
                } catch (Exception e) {
                    log.error("单条 trade 数据插入失败: {} - {}", event.getSymbol(), e.getMessage());
                    failureCount++;
                }
            }
            log.info("降级插入完成: 成功={}, 失败={}", successCount, failureCount);
            buffer.clear();
            lastFlushTime = System.currentTimeMillis();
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
            tradeDetailsStmt.setTimestamp(8, Timestamp.valueOf(LocalDateTime.now(java.time.ZoneOffset.UTC)));
            tradeDetailsStmt.addBatch();
        }

        private void appendOds(TradeEvent event) throws Exception {
            LocalDateTime eventTime = toDateTime(event.getEventTime());
            LocalDateTime ingestTime = LocalDateTime.now(java.time.ZoneOffset.UTC);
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
            connection = DriverManager.getConnection(clickhouseUrl, props);
            // ClickHouse 不支持事务，保持 autoCommit = true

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
                return LocalDateTime.now(java.time.ZoneOffset.UTC);
            }
            return java.time.Instant.ofEpochMilli(ts)
                    .atZone(java.time.ZoneOffset.UTC)
                    .toLocalDateTime();
        }

        private String safe(String value) {
            return value == null ? "" : value;
        }

        private boolean isPersistable(TradeEvent event) {
            if (event.getPrice() == null || event.getQuantity() == null) {
                return false;
            }
            BigDecimal price = event.getPrice().abs();
            BigDecimal quantity = event.getQuantity().abs();
            BigDecimal amount = price.multiply(quantity);
            if (price.compareTo(MAX_DECIMAL_18_8) > 0
                    || quantity.compareTo(MAX_DECIMAL_18_8) > 0
                    || amount.compareTo(MAX_DECIMAL_20_8) > 0) {
                log.warn("Skip out-of-range trade event, symbol={}, tradeId={}, price={}, qty={}",
                        event.getSymbol(), event.getTradeId(), event.getPrice(), event.getQuantity());
                return false;
            }
            return true;
        }

        @Override
        public void close() throws Exception {
            flush();
            closeQuietly();
        }

        private void closeQuietly() {
            try { if (tradeDetailsStmt != null) tradeDetailsStmt.close(); } catch (Exception ignore) { /* ignore */ }
            try { if (odsStmt != null) odsStmt.close(); } catch (Exception ignore) { /* ignore */ }
            try { if (connection != null) connection.close(); } catch (Exception ignore) { /* ignore */ }
            tradeDetailsStmt = null;
            odsStmt = null;
            connection = null;
        }
    }
}

