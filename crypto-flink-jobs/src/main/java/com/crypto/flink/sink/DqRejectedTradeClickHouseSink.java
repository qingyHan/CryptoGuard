package com.crypto.flink.sink;

import com.crypto.common.entity.DqRejectedTradeEvent;
import com.crypto.common.utils.DateTimeUtil;

import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.connector.sink2.Sink;
import org.apache.flink.api.connector.sink2.SinkWriter;
import org.apache.flink.api.connector.sink2.WriterInitContext;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDateTime;

/**
 * DQ 隔离事件 ClickHouse Sink
 *
 * <p>把 DwdEtlJob 拒绝的低质量事件落入 ads_dq_event_quarantine，保留可追责证据链。</p>
 */
@Slf4j
public class DqRejectedTradeClickHouseSink implements Sink<DqRejectedTradeEvent> {

    private static final long serialVersionUID = 1L;
    private static final long FLUSH_INTERVAL_MS = 1_000L;
    private static final long MAX_UINT32 = 0xFFFF_FFFFL;
    private static final BigDecimal MAX_DECIMAL_18_8 = new BigDecimal("9999999999.99999999");
    private static final BigDecimal MAX_DECIMAL_20_8 = new BigDecimal("999999999999.99999999");

    private final String clickhouseUrl;
    private final String password;

    public DqRejectedTradeClickHouseSink(String clickhouseUrl, String password) {
        this.clickhouseUrl = clickhouseUrl;
        this.password = password;
    }

    @Override
    public SinkWriter<DqRejectedTradeEvent> createWriter(WriterInitContext context) throws IOException {
        return new DqRejectedTradeSinkWriter(clickhouseUrl, password, context.getProcessingTimeService());
    }

    private static class DqRejectedTradeSinkWriter extends AbstractClickHouseSinkWriter<DqRejectedTradeEvent> {

        DqRejectedTradeSinkWriter(String clickhouseUrl, String password,
                org.apache.flink.api.common.operators.ProcessingTimeService processingTimeService) {
            super(clickhouseUrl, password, DEFAULT_BATCH_SIZE, processingTimeService, FLUSH_INTERVAL_MS);
        }

        @Override
        protected String getInsertSql() {
            return "INSERT INTO ads_dq_event_quarantine " +
                    "(exchange, source_symbol, std_symbol, event_time, quarantined_at, trade_id, side, " +
                    "price, qty, quote_qty, latency_ms, dq_score, reason_code, reason_detail, stage, raw_event_json) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        }

        @Override
        protected void bindRow(PreparedStatement ps, DqRejectedTradeEvent row) throws SQLException {
            ps.setString(1, safe(row.getSourceExchange()));
            ps.setString(2, safe(row.getSourceSymbol()));
            ps.setString(3, safe(row.getStdSymbol()));
            ps.setTimestamp(4, toTimestamp(toUtcDateTime(row.getEventTime(), row.getQuarantinedAt())));
            ps.setTimestamp(5, toTimestamp(toUtcDateTime(row.getQuarantinedAt(), row.getEventTime())));
            ps.setString(6, safe(row.getTradeId()));
            ps.setString(7, safe(row.getSide()));
            ps.setBigDecimal(8, decimalOrZero(row.getPrice(), MAX_DECIMAL_18_8, 8));
            ps.setBigDecimal(9, decimalOrZero(row.getQuantity(), MAX_DECIMAL_18_8, 8));
            ps.setBigDecimal(10, decimalOrZero(row.getQuoteQty(), MAX_DECIMAL_20_8, 8));
            ps.setLong(11, boundedUInt32(row.getLatencyMs()));
            ps.setBigDecimal(12, boundedDqScore(row.getDqScore()));
            ps.setString(13, safe(row.getReasonCode()));
            ps.setString(14, safe(row.getReasonDetail()));
            ps.setString(15, safe(row.getStage()));
            ps.setString(16, safe(row.getRawEventJson()));
        }

        @Override
        protected String getTableName() {
            return "ads_dq_event_quarantine";
        }

        @Override
        public void write(DqRejectedTradeEvent element, Context context) throws IOException, InterruptedException {
            if (element != null) {
                super.write(element, context);
            }
        }

        private static LocalDateTime toUtcDateTime(Long primaryTs, Long fallbackTs) {
            Long timestamp = primaryTs != null && primaryTs > 0 && ClickHouseDateTime.contains(primaryTs)
                    ? primaryTs : fallbackTs;
            if (timestamp == null || timestamp <= 0 || !ClickHouseDateTime.contains(timestamp)) {
                return java.time.LocalDateTime.now(java.time.ZoneOffset.UTC);
            }
            return DateTimeUtil.timestampToUtcDateTime(timestamp);
        }

        private static BigDecimal decimalOrZero(BigDecimal value, BigDecimal max, int scale) {
            if (value == null || value.abs().compareTo(max) > 0) {
                return BigDecimal.ZERO;
            }
            return value.setScale(scale, RoundingMode.DOWN);
        }

        private static BigDecimal boundedDqScore(BigDecimal value) {
            return value == null || value.compareTo(BigDecimal.ZERO) < 0
                    || value.compareTo(BigDecimal.ONE) > 0 ? BigDecimal.ZERO
                    : value.setScale(4, RoundingMode.DOWN);
        }

        private static long boundedUInt32(Long value) {
            if (value == null || value < 0) {
                return 0L;
            }
            return Math.min(value, MAX_UINT32);
        }

        private static String safe(String value) {
            return value == null ? "" : value;
        }
    }
}
