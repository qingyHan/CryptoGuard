package com.crypto.common.lineage;

import com.crypto.common.analytics.TechnicalFeatureSnapshot;
import com.crypto.common.analytics.TechnicalFeatureSnapshotFactory;
import com.crypto.common.constants.MarketDataTables;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;

import java.sql.PreparedStatement;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.ResultSet;
import java.util.List;
import java.util.TreeMap;

/** 实时生产与当前窗口补偿共用的 JDBC 列合同。 */
public final class MarketDataJdbc {

    public static final String FEATURE_INSERT = "INSERT INTO ads_feature_snapshot_1m "
            + "(std_symbol, timeframe, ts, rsi, macd, vol, macd_ratio, realized_volatility_20, trend, "
            + "feature_version, source_window_start, source_window_end, lookback_bars, feature_set_hash, "
            + "closed_at, available_at, feature_spec_digest, source_revisions, fact_id) "
            + "SETTINGS async_insert = 0 VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    public static final String LEGACY_KLINE_INSERT = "INSERT INTO kline_data "
            + "(symbol, interval, open_time, close_time, open, high, low, close, volume, quote_volume, trades, version) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private MarketDataJdbc() {
    }

    public static TreeMap<Long, Long> readSourceInputs(ResultSet result) throws SQLException {
        java.sql.Array times = null;
        java.sql.Array revisions = null;
        try {
            times = result.getArray("source_times");
            revisions = result.getArray("source_revisions");
            if (times == null || revisions == null) throw new SQLException("Candle source arrays are absent");
            Object keys = times.getArray();
            Object values = revisions.getArray();
            if (keys == null || values == null) throw new SQLException("Candle source arrays are absent");
            int size = java.lang.reflect.Array.getLength(keys);
            if (size == 0 || size != java.lang.reflect.Array.getLength(values)) {
                throw new SQLException("Candle source arrays have inconsistent lengths");
            }
            TreeMap<Long, Long> inputs = new TreeMap<>();
            for (int index = 0; index < size; index++) {
                Object rawKey = java.lang.reflect.Array.get(keys, index);
                Object rawRevision = java.lang.reflect.Array.get(values, index);
                if (rawKey == null || rawRevision == null) throw new SQLException("Candle source identifiers are absent");
                long key = Long.parseLong(rawKey.toString());
                long revision = SourceRevision.parse(rawRevision.toString());
                if (inputs.put(key, revision) != null) throw new SQLException("Candle source times are duplicated");
            }
            return inputs;
        } catch (IllegalArgumentException invalid) {
            throw new SQLException("Candle source arrays contain invalid identifiers", invalid);
        } finally {
            try {
                if (times != null) times.free();
            } finally {
                if (revisions != null) revisions.free();
            }
        }
    }

    public static String dwsInsert(String table) {
        if (!MarketDataTables.canonicalKlineTables().contains(table)) {
            throw new IllegalArgumentException("Unsupported canonical candle table");
        }
        return "INSERT INTO " + table
                + " (std_symbol, open_time, close_time, open, high, low, close, volume, quote_volume, trades, version, source_times, source_revisions)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    }

    public static void bindDws(PreparedStatement statement, KlineData candidate) throws SQLException {
        KlineData bar = CanonicalKlineContract.normalizeMeasurements(candidate);
        var inputs = CanonicalKlineContract.orderedSourceInputs(bar);
        statement.setString(1, bar.getSymbol());
        statement.setTimestamp(2, DateTimeUtil.toUtcTimestamp(bar.getOpenTime()));
        statement.setTimestamp(3, DateTimeUtil.toUtcTimestamp(bar.getCloseTime()));
        statement.setBigDecimal(4, bar.getOpen());
        statement.setBigDecimal(5, bar.getHigh());
        statement.setBigDecimal(6, bar.getLow());
        statement.setBigDecimal(7, bar.getClose());
        statement.setBigDecimal(8, bar.getVolume());
        statement.setBigDecimal(9, bar.getQuoteVolume());
        statement.setInt(10, bar.getTrades());
        statement.setLong(11, bar.getSourceVersion());
        statement.setArray(12, statement.getConnection().createArrayOf("Int64", inputs.keySet().toArray(Long[]::new)));
        statement.setArray(13, statement.getConnection().createArrayOf("UInt64", inputs.values().toArray(Long[]::new)));
    }

    public static void bindLegacy(PreparedStatement statement, KlineData candidate) throws SQLException {
        KlineData bar = CanonicalKlineContract.normalizeMeasurements(candidate);
        if (!"1m".equals(bar.getInterval())) {
            throw new IllegalArgumentException("Legacy projection only retains authoritative minute candles");
        }
        statement.setString(1, bar.getSymbol());
        statement.setString(2, bar.getInterval());
        statement.setTimestamp(3, DateTimeUtil.toUtcTimestamp(bar.getOpenTime()));
        statement.setTimestamp(4, DateTimeUtil.toUtcTimestamp(bar.getCloseTime()));
        statement.setBigDecimal(5, bar.getOpen());
        statement.setBigDecimal(6, bar.getHigh());
        statement.setBigDecimal(7, bar.getLow());
        statement.setBigDecimal(8, bar.getClose());
        statement.setBigDecimal(9, bar.getVolume());
        statement.setBigDecimal(10, bar.getQuoteVolume());
        statement.setInt(11, bar.getTrades());
        statement.setLong(12, bar.getSourceVersion());
    }

    public static void bindFeature(PreparedStatement statement, TechnicalFeatureSnapshot snapshot) throws SQLException {
        java.util.Objects.requireNonNull(snapshot, "Feature snapshot is required");
        statement.setString(1, snapshot.stdSymbol());
        statement.setString(2, snapshot.timeframe());
        statement.setTimestamp(3, DateTimeUtil.toUtcTimestamp(snapshot.ts()));
        statement.setBigDecimal(4, snapshot.rsi());
        statement.setBigDecimal(5, snapshot.macd());
        statement.setBigDecimal(6, snapshot.vol());
        statement.setBigDecimal(7, snapshot.macdRatio());
        statement.setBigDecimal(8, snapshot.realizedVolatility20());
        statement.setString(9, snapshot.trend().name());
        statement.setString(10, snapshot.featureVersion());
        statement.setTimestamp(11, DateTimeUtil.toUtcTimestamp(snapshot.sourceWindowStart()));
        statement.setTimestamp(12, DateTimeUtil.toUtcTimestamp(snapshot.sourceWindowEnd()));
        statement.setInt(13, snapshot.lookbackBars());
        statement.setString(14, snapshot.featureSetHash());
        statement.setTimestamp(15, DateTimeUtil.toUtcTimestamp(snapshot.closedAt()));
        statement.setTimestamp(16, DateTimeUtil.toUtcTimestamp(snapshot.availableAt()));
        statement.setString(17, snapshot.featureSpecDigest());
        statement.setArray(18, statement.getConnection().createArrayOf("UInt64", snapshot.sourceRevisions().toArray(Long[]::new)));
        statement.setString(19, TechnicalFeatureSnapshotFactory.publicationId(snapshot));
    }

    /** 事实 INSERT 成功返回后，单独请求以服务端时钟记录发布确认。 */
    public static void acknowledgeFeatures(Connection connection, List<TechnicalFeatureSnapshot> snapshots) throws SQLException {
        if (snapshots.isEmpty()) return;
        try (PreparedStatement statement = connection.prepareStatement("INSERT INTO " + MarketDataTables.FEATURE_PUBLICATIONS
                + " (fact_id, feature_ts) SETTINGS async_insert = 0 VALUES (?, ?)")) {
            for (TechnicalFeatureSnapshot snapshot : snapshots) {
                statement.setString(1, TechnicalFeatureSnapshotFactory.publicationId(snapshot));
                statement.setTimestamp(2, DateTimeUtil.toUtcTimestamp(snapshot.ts()));
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    public static void writeFeatures(Connection connection, List<TechnicalFeatureSnapshot> snapshots) throws SQLException {
        if (snapshots.isEmpty()) return;
        List<TechnicalFeatureSnapshot> records = List.copyOf(snapshots);
        try (PreparedStatement statement = connection.prepareStatement(FEATURE_INSERT)) {
            for (TechnicalFeatureSnapshot record : records) {
                bindFeature(statement, record);
                statement.addBatch();
            }
            statement.executeBatch();
        }
        acknowledgeFeatures(connection, records);
    }
}
