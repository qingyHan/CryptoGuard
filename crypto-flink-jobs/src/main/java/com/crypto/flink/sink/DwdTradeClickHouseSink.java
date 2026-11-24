package com.crypto.flink.sink;

import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.connector.sink2.Sink;
import org.apache.flink.api.connector.sink2.SinkWriter;
import org.apache.flink.api.connector.sink2.WriterInitContext;

import java.io.IOException;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;

/**
 * DWD 明细层 ClickHouse Sink
 *
 * 将已清洗去重的 TradeEvent 写入 dwd_trade_norm 表。
 * 与 ODS Sink 的差别:
 *   1. 不写 raw_json（节省存储 + 满足数仓分层"越往上越干净"的要求）
 *   2. 写入的数据已通过 DQ 过滤 + 去重
 */
@Slf4j
public class DwdTradeClickHouseSink implements Sink<TradeEvent> {

    private static final long serialVersionUID = 1L;
    private static final BigDecimal MAX_DECIMAL_18_8 = new BigDecimal("9999999999.99999999");
    private static final BigDecimal MAX_DECIMAL_20_8 = new BigDecimal("999999999999.99999999");
    private static final long MAX_UINT32 = 0xFFFF_FFFFL;
    private static final int MAX_TRADE_DECIMAL_SCALE = 8;
    private static final long FLUSH_INTERVAL_MS = 1_000L;

    private final String clickhouseUrl;
    private final String password;

    public DwdTradeClickHouseSink(String clickhouseUrl, String password) {
        this.clickhouseUrl = clickhouseUrl;
        this.password = password;
    }

    static String eventIdForStorage(TradeEvent event) {
        return event.resolvedEventId();
    }

    static String tradeIdForStorage(TradeEvent event) {
        if (event == null) {
            return "";
        }
        if (event.getTradeId() != null) {
            return event.getTradeId().toString();
        }
        if (event.getSourceTradeId() != null && !event.getSourceTradeId().isBlank()) {
            return event.getSourceTradeId().trim();
        }
        return "";
    }

    @Override
    public SinkWriter<TradeEvent> createWriter(WriterInitContext context) throws IOException {
        return new DwdSinkWriter(clickhouseUrl, password, context.getProcessingTimeService());
    }

    private static class DwdSinkWriter extends AbstractClickHouseSinkWriter<TradeEvent> {

        DwdSinkWriter(String clickhouseUrl, String password,
                org.apache.flink.api.common.operators.ProcessingTimeService processingTimeService) {
            super(clickhouseUrl, password, DEFAULT_BATCH_SIZE, processingTimeService, FLUSH_INTERVAL_MS);
        }

        @Override
        protected String getInsertSql() {
            return "INSERT INTO dwd_trade_norm " +
                   "(exchange, source_symbol, std_symbol, event_time, ingest_time, " +
                   "event_id, trade_id, side, price, qty, quote_qty, latency_ms, dq_score) " +
                   "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        }

        @Override
        protected String getTableName() {
            return "dwd_trade_norm";
        }

        @Override
        protected void bindRow(PreparedStatement ps, TradeEvent event) throws SQLException {
            LocalDateTime eventTime = toEventTime(event.getEventTime());
            LocalDateTime ingestTime = toIngestTime(event);
            BigDecimal price = event.getPrice().setScale(MAX_TRADE_DECIMAL_SCALE, java.math.RoundingMode.HALF_UP);
            BigDecimal quantity = event.getQuantity().setScale(MAX_TRADE_DECIMAL_SCALE, java.math.RoundingMode.HALF_UP);
            BigDecimal quoteQty = price.multiply(quantity).setScale(MAX_TRADE_DECIMAL_SCALE, java.math.RoundingMode.HALF_UP);
            ps.setString(1, safe(event.getSourceExchange()));
            ps.setString(2, safe(event.getSourceSymbol()));
            ps.setString(3, event.getSymbol());
            ps.setTimestamp(4, Timestamp.from(DateTimeUtil.utcDateTimeToInstant(eventTime)));
            ps.setTimestamp(5, Timestamp.from(DateTimeUtil.utcDateTimeToInstant(ingestTime)));
            ps.setString(6, eventIdForStorage(event));
            ps.setString(7, tradeIdForStorage(event));
            ps.setString(8, Boolean.TRUE.equals(event.getIsBuyerMaker()) ? "SELL" : "BUY");
            ps.setBigDecimal(9, price);
            ps.setBigDecimal(10, quantity);
            ps.setBigDecimal(11, quoteQty);
            ps.setLong(12, event.getLatencyMs() == null ? 0L : event.getLatencyMs());
            ps.setBigDecimal(13, event.getDqScore() == null ? BigDecimal.ONE : event.getDqScore());
        }

        // skip null / invalid events before buffering
        @Override
        public void write(TradeEvent element, Context context)
                throws java.io.IOException, InterruptedException {
            if (element != null && element.isValid() && isPersistable(element)) {
                super.write(element, context);
            }
        }

        private static boolean isPersistable(TradeEvent event) {
            if (event.getLatencyMs() != null
                    && (event.getLatencyMs() < 0 || event.getLatencyMs() > MAX_UINT32)) {
                return false;
            }
            BigDecimal price = event.getPrice().abs();
            BigDecimal quantity = event.getQuantity().abs();
            BigDecimal storedPrice = price.setScale(MAX_TRADE_DECIMAL_SCALE, java.math.RoundingMode.HALF_UP);
            BigDecimal storedQuantity = quantity.setScale(MAX_TRADE_DECIMAL_SCALE, java.math.RoundingMode.HALF_UP);
            BigDecimal storedQuote = storedPrice.multiply(storedQuantity)
                    .setScale(MAX_TRADE_DECIMAL_SCALE, java.math.RoundingMode.HALF_UP);
            return storedPrice.compareTo(MAX_DECIMAL_18_8) <= 0
                    && storedQuantity.compareTo(MAX_DECIMAL_18_8) <= 0
                    && storedQuote.compareTo(MAX_DECIMAL_20_8) <= 0;
        }

        private static LocalDateTime toEventTime(Long ts) {
            if (ts == null || ts <= 0) return DateTimeUtil.nowUtc();
            return DateTimeUtil.timestampToUtcDateTime(ts);
        }

        private static LocalDateTime toIngestTime(TradeEvent event) {
            Long ts = event.getIngestTime();
            return ts == null || ts <= 0 ? DateTimeUtil.nowUtc() : DateTimeUtil.timestampToUtcDateTime(ts);
        }

        private static String safe(String v) { return v == null ? "" : v; }
    }
}
