package com.crypto.flink.sink;

import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.SymbolUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.connector.sink2.Sink;
import org.apache.flink.api.connector.sink2.SinkWriter;
import org.apache.flink.api.connector.sink2.WriterInitContext;

import java.io.IOException;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Set;

/**
 * DWS 汇总层 ClickHouse Sink — 多时间周期K线
 * <p>
 * 将 Flink 聚合后的 K 线数据写入指定的 DWS 表（默认 {@code dws_kline_1m}）。
 * 通过构造函数 {@code tableName} 参数支持 1m / 5m / 15m / 1h 多时间粒度写入，
 * 实现同一 Sink 兼容所有时间周期。
 * </p>
 *
 */
@Slf4j
public final class DwsKlineClickHouseSink implements Sink<KlineData> {

    private static final long serialVersionUID = 1L;
    private static final int BATCH_SIZE = 100;
    private static final long FLUSH_INTERVAL_MS = 1000L;
    private static final Set<String> ALLOWED_TABLES = Set.of(
            "dws_kline_1m", "dws_kline_5m", "dws_kline_15m", "dws_kline_1h");

    private final String clickhouseUrl;
    private final String password;
    /** 目标 DWS 表，例如 {@code dws_kline_1m} 或 {@code dws_kline_5m}。 */
    private final String tableName;

    /** 兼容构造函数，默认写入 {@code dws_kline_1m}。 */
    public DwsKlineClickHouseSink(String clickhouseUrl, String password) {
        this(clickhouseUrl, password, "dws_kline_1m");
    }

    /** 多周期构造函数；{@code tableName} 必须与 ClickHouse DDL 一致。 */
    public DwsKlineClickHouseSink(String clickhouseUrl, String password, String tableName) {
        this.clickhouseUrl = clickhouseUrl;
        this.password = password;
        if (!ALLOWED_TABLES.contains(tableName)) {
            throw new IllegalArgumentException("Unsupported DWS kline table: " + tableName);
        }
        this.tableName = tableName;
    }

    @Override
    public SinkWriter<KlineData> createWriter(WriterInitContext context) throws IOException {
        return new DwsKlineSinkWriter(clickhouseUrl, password, tableName,
                context.getProcessingTimeService(), context.getTaskInfo().getIndexOfThisSubtask());
    }

    private static class DwsKlineSinkWriter extends AbstractClickHouseSinkWriter<KlineData> {

        private final String tableName;
        private final MonotonicRowVersionGenerator versionGenerator;

        DwsKlineSinkWriter(String clickhouseUrl, String password, String tableName,
                org.apache.flink.api.common.operators.ProcessingTimeService processingTimeService,
                int subtaskIndex) {
            super(clickhouseUrl, password, BATCH_SIZE, processingTimeService, FLUSH_INTERVAL_MS);
            this.tableName = tableName;
            this.versionGenerator = new MonotonicRowVersionGenerator(subtaskIndex);
        }

        @Override
        protected String getInsertSql() {
            return "INSERT INTO " + tableName +
                   " (std_symbol, open_time, close_time, open, high, low, close, volume, quote_volume, trades, version)" +
                   " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        }

        @Override
        protected String getTableName() {
            return tableName;
        }

        @Override
        protected void bindRow(PreparedStatement ps, KlineData kline) throws SQLException {
            ps.setString(1, SymbolUtils.normalizeSymbol(kline.getSymbol()));
            ps.setTimestamp(2, toTimestamp(kline.getOpenTime()));
            ps.setTimestamp(3, toTimestamp(kline.getCloseTime()));
            ps.setBigDecimal(4, safeBD(kline.getOpen()));
            ps.setBigDecimal(5, safeBD(kline.getHigh()));
            ps.setBigDecimal(6, safeBD(kline.getLow()));
            ps.setBigDecimal(7, safeBD(kline.getClose()));
            ps.setBigDecimal(8, safeBD(kline.getVolume()));
            ps.setBigDecimal(9, safeBD(kline.getQuoteVolume()));
            ps.setInt(10, kline.getTrades() != null ? kline.getTrades() : 0);
            ps.setLong(11, versionGenerator.nextVersion(
                    kline.getInsertTime() == null ? kline.getOpenTime() : kline.getInsertTime()));
        }

        /** 避免科学计数法格式引发 ClickHouse JDBC 序列化异常。 */
        private static java.math.BigDecimal safeBD(java.math.BigDecimal v) {
            if (v == null) return java.math.BigDecimal.ZERO;
            return new java.math.BigDecimal(v.toPlainString());
        }
    }
}
