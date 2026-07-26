package com.crypto.flink.sink;

import com.crypto.flink.model.FeatureSnapshot;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.connector.sink2.Sink;
import org.apache.flink.api.connector.sink2.SinkWriter;
import org.apache.flink.api.connector.sink2.WriterInitContext;

import java.io.IOException;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * ClickHouse sink for realtime ADS feature snapshots.
 */
@Slf4j
public class FeatureSnapshotClickHouseSink implements Sink<FeatureSnapshot> {

    private static final long serialVersionUID = 1L;
    private static final int LOW_LATENCY_BATCH_SIZE = 1;

    public static final String INSERT_SQL = "INSERT INTO ads_feature_snapshot_1m "
            + "(std_symbol, timeframe, ts, rsi, macd, vol, trend, feature_version, "
            + "source_window_start, source_window_end, lookback_bars, feature_set_hash) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private final String clickhouseUrl;
    private final String password;

    public FeatureSnapshotClickHouseSink(String clickhouseUrl, String password) {
        this.clickhouseUrl = clickhouseUrl;
        this.password = password;
    }

    @Override
    public SinkWriter<FeatureSnapshot> createWriter(WriterInitContext context) throws IOException {
        return new FeatureSnapshotSinkWriter(clickhouseUrl, password);
    }

    private static class FeatureSnapshotSinkWriter extends AbstractClickHouseSinkWriter<FeatureSnapshot> {

        FeatureSnapshotSinkWriter(String clickhouseUrl, String password) {
            super(clickhouseUrl, password, LOW_LATENCY_BATCH_SIZE);
        }

        @Override
        protected String getInsertSql() {
            return INSERT_SQL;
        }

        @Override
        protected String getTableName() {
            return "ads_feature_snapshot_1m";
        }

        @Override
        protected void bindRow(PreparedStatement ps, FeatureSnapshot row) throws SQLException {
            ps.setString(1, row.getStdSymbol());
            ps.setString(2, row.getTimeframe() == null ? "1m" : row.getTimeframe());
            ps.setTimestamp(3, toTimestamp(row.getTs()));
            ps.setBigDecimal(4, safeDecimal(row.getRsi()));
            ps.setBigDecimal(5, safeDecimal(row.getMacd()));
            ps.setBigDecimal(6, safeDecimal(row.getVol()));
            ps.setString(7, row.getTrend() == null ? "FLAT" : row.getTrend());
            ps.setString(8, row.getFeatureVersion() == null ? "technical-1m-v1" : row.getFeatureVersion());
            ps.setTimestamp(9, toTimestamp(row.getSourceWindowStart()));
            ps.setTimestamp(10, toTimestamp(row.getSourceWindowEnd() == null ? row.getTs() : row.getSourceWindowEnd()));
            ps.setInt(11, Math.max(0, row.getLookbackBars()));
            ps.setString(12, row.getFeatureSetHash() == null ? "" : row.getFeatureSetHash());
        }

        private static BigDecimal safeDecimal(BigDecimal value) {
            if (value == null) {
                return BigDecimal.ZERO;
            }
            return new BigDecimal(value.toPlainString());
        }
    }
}
