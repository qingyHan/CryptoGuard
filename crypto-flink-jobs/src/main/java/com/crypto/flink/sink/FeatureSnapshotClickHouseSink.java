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
 * 实时 ADS 特征快照 ClickHouse Sink。
 */
@Slf4j
public class FeatureSnapshotClickHouseSink implements Sink<FeatureSnapshot> {

    private static final long serialVersionUID = 1L;
    private static final int BATCH_SIZE = 100;
    private static final long FLUSH_INTERVAL_MS = 1000L;

    public static final String INSERT_SQL = "INSERT INTO ads_feature_snapshot_1m "
            + "(std_symbol, timeframe, ts, rsi, macd, vol, macd_ratio, realized_volatility_20, trend, "
            + "feature_version, source_window_start, source_window_end, lookback_bars, feature_set_hash, "
            + "closed_at, available_at, feature_spec_digest) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private final String clickhouseUrl;
    private final String password;

    public FeatureSnapshotClickHouseSink(String clickhouseUrl, String password) {
        this.clickhouseUrl = clickhouseUrl;
        this.password = password;
    }

    @Override
    public SinkWriter<FeatureSnapshot> createWriter(WriterInitContext context) throws IOException {
        return new FeatureSnapshotSinkWriter(clickhouseUrl, password,
                context.getProcessingTimeService());
    }

    private static class FeatureSnapshotSinkWriter extends AbstractClickHouseSinkWriter<FeatureSnapshot> {

        FeatureSnapshotSinkWriter(String clickhouseUrl, String password,
                org.apache.flink.api.common.operators.ProcessingTimeService processingTimeService) {
            super(clickhouseUrl, password, BATCH_SIZE, processingTimeService, FLUSH_INTERVAL_MS);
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
            ps.setBigDecimal(7, safeDecimal(row.getMacdRatio()));
            ps.setBigDecimal(8, safeDecimal(row.getRealizedVolatility20()));
            ps.setString(9, row.getTrend() == null ? "FLAT" : row.getTrend());
            ps.setString(10, row.getFeatureVersion() == null ? "technical-1m" : row.getFeatureVersion());
            ps.setTimestamp(11, toTimestamp(row.getSourceWindowStart()));
            ps.setTimestamp(12, toTimestamp(row.getSourceWindowEnd() == null ? row.getTs() : row.getSourceWindowEnd()));
            ps.setInt(13, Math.max(0, row.getLookbackBars()));
            ps.setString(14, row.getFeatureSetHash() == null ? "" : row.getFeatureSetHash());
            ps.setTimestamp(15, toTimestamp(row.getClosedAt()));
            ps.setTimestamp(16, toTimestamp(row.getAvailableAt()));
            ps.setString(17, row.getFeatureSpecDigest() == null ? "" : row.getFeatureSpecDigest());
        }

        private static BigDecimal safeDecimal(BigDecimal value) {
            if (value == null) {
                return BigDecimal.ZERO;
            }
            return new BigDecimal(value.toPlainString());
        }
    }
}
