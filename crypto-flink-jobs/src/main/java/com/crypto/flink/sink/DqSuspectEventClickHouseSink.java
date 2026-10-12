package com.crypto.flink.sink;

import com.crypto.common.entity.DqSuspectEvent;
import com.crypto.common.utils.DateTimeUtil;
import org.apache.flink.api.connector.sink2.Sink;
import org.apache.flink.api.connector.sink2.SinkWriter;
import org.apache.flink.api.connector.sink2.WriterInitContext;

import java.io.IOException;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/** 将跨源可疑事件持久化到 ClickHouse，供证据图谱与历史查询使用。 */
public class DqSuspectEventClickHouseSink implements Sink<DqSuspectEvent> {

    private static final long serialVersionUID = 1L;
    private static final long FLUSH_INTERVAL_MS = 1_000L;

    private final String clickhouseUrl;
    private final String password;

    public DqSuspectEventClickHouseSink(String clickhouseUrl, String password) {
        this.clickhouseUrl = clickhouseUrl;
        this.password = password;
    }

    @Override
    public SinkWriter<DqSuspectEvent> createWriter(WriterInitContext context) throws IOException {
        return new DqSuspectEventSinkWriter(clickhouseUrl, password, context.getProcessingTimeService());
    }

    private static class DqSuspectEventSinkWriter
            extends AbstractClickHouseSinkWriter<DqSuspectEvent> {

        DqSuspectEventSinkWriter(String clickhouseUrl, String password,
                org.apache.flink.api.common.operators.ProcessingTimeService processingTimeService) {
            super(clickhouseUrl, password, DEFAULT_BATCH_SIZE, processingTimeService, FLUSH_INTERVAL_MS);
        }

        @Override
        protected String getInsertSql() {
            return "INSERT INTO ads_dq_suspect_events " +
                    "(event_id, timestamp, symbol, suspect_source, source_median, consensus_median, " +
                    "deviation, stddev, deviation_sigma, created_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, now())";
        }

        @Override
        protected void bindRow(PreparedStatement ps, DqSuspectEvent row) throws SQLException {
            ps.setString(1, safe(row.getEventId()));
            ps.setTimestamp(2, toTimestamp(DateTimeUtil.timestampToUtcDateTime(row.getTimestamp())));
            ps.setString(3, safe(row.getSymbol()));
            ps.setString(4, safe(row.getSuspectSource()));
            ps.setBigDecimal(5, decimal(row.getSourceMedian()));
            ps.setBigDecimal(6, decimal(row.getConsensusMedian()));
            ps.setBigDecimal(7, decimal(row.getDeviation()));
            ps.setBigDecimal(8, decimal(row.getStddev()));
            ps.setBigDecimal(9, decimal(row.getDeviationSigma()));
        }

        @Override
        protected String getTableName() {
            return "ads_dq_suspect_events";
        }

        private static BigDecimal decimal(double value) {
            return BigDecimal.valueOf(value);
        }

        private static String safe(String value) {
            return value == null ? "" : value;
        }
    }
}
