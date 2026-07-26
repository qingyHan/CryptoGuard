package com.crypto.flink.sink;

import com.crypto.common.entity.KlineData;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.connector.sink2.Sink;
import org.apache.flink.api.connector.sink2.SinkWriter;
import org.apache.flink.api.connector.sink2.WriterInitContext;

import java.io.IOException;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * DWS 汇总层 ClickHouse Sink — 多时间周期K线
 * <p>
 * 将 Flink 聚合后的 K 线数据写入指定的 DWS 表（默认 {@code dws_kline_1m}）。
 * 通过构造函数 {@code tableName} 参数支持 1m / 5m / 15m / 1h 多时间粒度写入，
 * 实现同一 Sink 兼容所有时间周期。
 * </p>
 *
 * @author Qingyang Han
 * @since 2.2.0
 */
@Slf4j
public class DwsKlineClickHouseSink implements Sink<KlineData> {

    private static final long serialVersionUID = 1L;
    private static final int LOW_LATENCY_BATCH_SIZE = 1;

    private final String clickhouseUrl;
    private final String password;
    /** Target DWS table, e.g. {@code dws_kline_1m}, {@code dws_kline_5m}, etc. */
    private final String tableName;

    /** Backward-compatible constructor — defaults to {@code dws_kline_1m}. */
    public DwsKlineClickHouseSink(String clickhouseUrl, String password) {
        this(clickhouseUrl, password, "dws_kline_1m");
    }

    /** Multi-timeframe constructor; {@code tableName} must match the ClickHouse DDL. */
    public DwsKlineClickHouseSink(String clickhouseUrl, String password, String tableName) {
        this.clickhouseUrl = clickhouseUrl;
        this.password = password;
        this.tableName = tableName;
    }

    @Override
    public SinkWriter<KlineData> createWriter(WriterInitContext context) throws IOException {
        return new DwsKlineSinkWriter(clickhouseUrl, password, tableName);
    }

    private static class DwsKlineSinkWriter extends AbstractClickHouseSinkWriter<KlineData> {

        private final String tableName;

        DwsKlineSinkWriter(String clickhouseUrl, String password, String tableName) {
            super(clickhouseUrl, password, LOW_LATENCY_BATCH_SIZE);
            this.tableName = tableName;
        }

        @Override
        protected String getInsertSql() {
            return "INSERT INTO " + tableName +
                   " (std_symbol, open_time, close_time, open, high, low, close, volume, quote_volume, trades)" +
                   " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        }

        @Override
        protected String getTableName() {
            return tableName;
        }

        @Override
        protected void bindRow(PreparedStatement ps, KlineData kline) throws SQLException {
            ps.setString(1, kline.getSymbol());
            ps.setTimestamp(2, toTimestamp(kline.getOpenTime()));
            ps.setTimestamp(3, toTimestamp(kline.getCloseTime()));
            ps.setBigDecimal(4, safeBD(kline.getOpen()));
            ps.setBigDecimal(5, safeBD(kline.getHigh()));
            ps.setBigDecimal(6, safeBD(kline.getLow()));
            ps.setBigDecimal(7, safeBD(kline.getClose()));
            ps.setBigDecimal(8, safeBD(kline.getVolume()));
            ps.setBigDecimal(9, safeBD(kline.getQuoteVolume()));
            ps.setInt(10, kline.getTrades() != null ? kline.getTrades() : 0);
        }

        /** 避免科学计数法格式导致 ClickHouse JDBC 担閔 */
        private static java.math.BigDecimal safeBD(java.math.BigDecimal v) {
            if (v == null) return java.math.BigDecimal.ZERO;
            return new java.math.BigDecimal(v.toPlainString());
        }
    }
}
