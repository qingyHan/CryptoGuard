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
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
public class DwdTradeClickHouseSink implements Sink<TradeEvent> {

    private static final long serialVersionUID = 1L;

    private final String clickhouseUrl;
    private final String password;

    public DwdTradeClickHouseSink(String clickhouseUrl, String password) {
        this.clickhouseUrl = clickhouseUrl;
        this.password = password;
    }

    @Override
    public SinkWriter<TradeEvent> createWriter(WriterInitContext context) throws IOException {
        return new DwdSinkWriter(clickhouseUrl, password);
    }

    private static class DwdSinkWriter extends AbstractClickHouseSinkWriter<TradeEvent> {

        DwdSinkWriter(String clickhouseUrl, String password) {
            super(clickhouseUrl, password, 200);
        }

        @Override
        protected String getInsertSql() {
            return "INSERT INTO dwd_trade_norm " +
                   "(exchange, source_symbol, std_symbol, event_time, ingest_time, " +
                   "trade_id, side, price, qty, quote_qty, latency_ms, dq_score) " +
                   "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        }

        @Override
        protected String getTableName() {
            return "dwd_trade_norm";
        }

        @Override
        protected void bindRow(PreparedStatement ps, TradeEvent event) throws SQLException {
            LocalDateTime eventTime = toEventTime(event.getEventTime());
            LocalDateTime ingestTime = DateTimeUtil.nowUtc();
            BigDecimal quoteQty = event.getPrice().multiply(event.getQuantity());
            ps.setString(1, safe(event.getSourceExchange()));
            ps.setString(2, safe(event.getSourceSymbol()));
            ps.setString(3, event.getSymbol());
            ps.setTimestamp(4, Timestamp.from(DateTimeUtil.utcDateTimeToInstant(eventTime)));
            ps.setTimestamp(5, Timestamp.from(DateTimeUtil.utcDateTimeToInstant(ingestTime)));
            ps.setString(6, event.getTradeId() == null ? "" : String.valueOf(event.getTradeId()));
            ps.setString(7, Boolean.TRUE.equals(event.getIsBuyerMaker()) ? "SELL" : "BUY");
            ps.setBigDecimal(8, event.getPrice());
            ps.setBigDecimal(9, event.getQuantity());
            ps.setBigDecimal(10, quoteQty);
            ps.setInt(11, event.getLatencyMs() == null ? 0 : event.getLatencyMs().intValue());
            ps.setBigDecimal(12, event.getDqScore() == null ? BigDecimal.ONE : event.getDqScore());
        }

        // skip null / invalid events before buffering
        @Override
        public void write(TradeEvent element, Context context)
                throws java.io.IOException, InterruptedException {
            if (element != null && element.isValid()) {
                super.write(element, context);
            }
        }

        private static LocalDateTime toEventTime(Long ts) {
            if (ts == null || ts <= 0) return DateTimeUtil.nowUtc();
            return DateTimeUtil.timestampToUtcDateTime(ts);
        }

        private static String safe(String v) { return v == null ? "" : v; }
    }
}
