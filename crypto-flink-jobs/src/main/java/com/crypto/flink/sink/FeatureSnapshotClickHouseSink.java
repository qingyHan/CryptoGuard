package com.crypto.flink.sink;

import com.crypto.flink.model.FeatureSnapshot;
import com.crypto.common.lineage.MarketDataJdbc;
import org.apache.flink.api.connector.sink2.Sink;
import org.apache.flink.api.connector.sink2.SinkWriter;
import org.apache.flink.api.connector.sink2.WriterInitContext;

import java.io.IOException;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * 实时 ADS 特征快照 ClickHouse Sink。
 */
public class FeatureSnapshotClickHouseSink implements Sink<FeatureSnapshot> {

    private static final long serialVersionUID = 1L;
    private static final int BATCH_SIZE = 100;
    private static final long FLUSH_INTERVAL_MS = 1000L;

    public static final String INSERT_SQL = MarketDataJdbc.FEATURE_INSERT;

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
        public void write(FeatureSnapshot row, Context context) throws IOException, InterruptedException {
            super.write(FeatureSnapshot.from(row.measured()), context);
        }

        @Override
        protected void writeSecondaryProjection(java.sql.Connection connection, java.util.List<FeatureSnapshot> rows)
                throws SQLException {
            MarketDataJdbc.acknowledgeFeatures(connection, rows.stream().map(FeatureSnapshot::measured).toList());
        }

        @Override
        protected void bindRow(PreparedStatement ps, FeatureSnapshot row) throws SQLException {
            if (row == null) throw new SQLException("Feature snapshot is absent");
            try {
                MarketDataJdbc.bindFeature(ps, row.measured());
            } catch (IllegalArgumentException invalid) {
                throw new SQLException("Feature snapshot requires complete measured values and provenance", invalid);
            }
        }
    }
}
