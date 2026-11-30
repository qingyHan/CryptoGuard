package com.crypto.flink.sink;

import com.crypto.flink.model.FeatureSnapshot;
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

    static class FeatureSnapshotSinkWriter extends AbstractClickHouseSinkWriter<FeatureSnapshot> {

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
            if (row.getStdSymbol() == null || row.getStdSymbol().isBlank()
                    || row.getTimeframe() == null || row.getTimeframe().isBlank() || row.getTs() == null
                    || row.getRsi() == null || row.getRsi().signum() < 0
                    || row.getRsi().compareTo(BigDecimal.valueOf(100)) > 0
                    || row.getMacd() == null || row.getVol() == null || row.getVol().signum() < 0
                    || row.getTrend() == null || row.getTrend().isBlank()
                    || row.getFeatureVersion() == null || row.getFeatureVersion().isBlank()
                    || row.getSourceWindowStart() == null || row.getSourceWindowEnd() == null
                    || row.getLookbackBars() <= 0 || row.getFeatureSetHash() == null || row.getFeatureSetHash().isBlank()
                    || row.getClosedAt() == null || row.getAvailableAt() == null) {
                throw new SQLException("Feature snapshot requires complete measured values and provenance");
            }
            ps.setString(1, row.getStdSymbol());
            ps.setString(2, row.getTimeframe());
            ps.setTimestamp(3, toTimestamp(row.getTs()));
            ps.setBigDecimal(4, row.getRsi());
            ps.setBigDecimal(5, row.getMacd());
            ps.setBigDecimal(6, row.getVol());
            if (row.getMacdRatio() == null) {
                ps.setNull(7, java.sql.Types.DECIMAL);
            } else {
                ps.setBigDecimal(7, row.getMacdRatio());
            }
            if (row.getRealizedVolatility20() == null) {
                ps.setNull(8, java.sql.Types.DECIMAL);
            } else {
                ps.setBigDecimal(8, row.getRealizedVolatility20());
            }
            ps.setString(9, row.getTrend());
            ps.setString(10, row.getFeatureVersion());
            ps.setTimestamp(11, toTimestamp(row.getSourceWindowStart()));
            ps.setTimestamp(12, toTimestamp(row.getSourceWindowEnd()));
            ps.setInt(13, row.getLookbackBars());
            ps.setString(14, row.getFeatureSetHash());
            ps.setTimestamp(15, toTimestamp(row.getClosedAt()));
            ps.setTimestamp(16, toTimestamp(row.getAvailableAt()));
            ps.setString(17, row.getFeatureSpecDigest() == null ? "" : row.getFeatureSpecDigest());
        }

    }
}
