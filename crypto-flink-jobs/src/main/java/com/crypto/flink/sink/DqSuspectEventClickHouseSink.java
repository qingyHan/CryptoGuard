package com.crypto.flink.sink;

import com.crypto.common.utils.DateTimeUtil;
import com.crypto.flink.job.CrossSourceValidator;
import org.apache.flink.api.connector.sink2.Sink;
import org.apache.flink.api.connector.sink2.SinkWriter;
import org.apache.flink.api.connector.sink2.WriterInitContext;

import java.io.IOException;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * Persists cross-source suspect events to ClickHouse for evidence graph lookups.
 */
public class DqSuspectEventClickHouseSink implements Sink<CrossSourceValidator.SuspectEvent> {

    private static final long serialVersionUID = 1L;

    private final String clickhouseUrl;
    private final String password;

    public DqSuspectEventClickHouseSink(String clickhouseUrl, String password) {
        this.clickhouseUrl = clickhouseUrl;
        this.password = password;
    }

    @Override
    public SinkWriter<CrossSourceValidator.SuspectEvent> createWriter(WriterInitContext context) throws IOException {
        return new DqSuspectEventSinkWriter(clickhouseUrl, password);
    }

    private static class DqSuspectEventSinkWriter
            extends AbstractClickHouseSinkWriter<CrossSourceValidator.SuspectEvent> {

        DqSuspectEventSinkWriter(String clickhouseUrl, String password) {
            super(clickhouseUrl, password);
        }

        @Override
        protected String getInsertSql() {
            return "INSERT INTO ads_dq_suspect_events " +
                    "(event_id, timestamp, symbol, suspect_source, source_median, consensus_median, " +
                    "deviation, stddev, deviation_sigma, created_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, now())";
        }

        @Override
        protected void bindRow(PreparedStatement ps, CrossSourceValidator.SuspectEvent row) throws SQLException {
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
