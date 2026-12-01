package com.crypto.flink.sink;

import com.crypto.common.entity.KlineData;
import com.crypto.common.constants.MarketDataTables;
import com.crypto.common.lineage.CanonicalKlineContract;
import com.crypto.common.lineage.MarketDataJdbc;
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
 */
@Slf4j
public final class DwsKlineClickHouseSink implements Sink<KlineData> {

    private static final long serialVersionUID = 1L;
    private static final int BATCH_SIZE = 100;
    private static final long FLUSH_INTERVAL_MS = 1000L;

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
        if (!MarketDataTables.canonicalKlineTables().contains(tableName)) {
            throw new IllegalArgumentException("Unsupported DWS kline table: " + tableName);
        }
        this.tableName = tableName;
    }

    @Override
    public SinkWriter<KlineData> createWriter(WriterInitContext context) throws IOException {
        return new DwsKlineSinkWriter(clickhouseUrl, password, tableName,
                context.getProcessingTimeService());
    }

    static final class DwsKlineSinkWriter extends AbstractClickHouseSinkWriter<KlineData> {

        private final String tableName;

        DwsKlineSinkWriter(String clickhouseUrl, String password, String tableName,
                org.apache.flink.api.common.operators.ProcessingTimeService processingTimeService) {
            super(clickhouseUrl, password, BATCH_SIZE, processingTimeService, FLUSH_INTERVAL_MS);
            this.tableName = tableName;
        }

        @Override
        protected String getInsertSql() {
            return MarketDataJdbc.dwsInsert(tableName);
        }

        @Override
        protected String getTableName() {
            return tableName;
        }

        @Override
        protected void bindRow(PreparedStatement ps, KlineData kline) throws SQLException {
            CanonicalKlineContract.require(kline);
            if (!MarketDataTables.canonicalKlineTable(kline.getInterval()).filter(tableName::equals).isPresent()) {
                throw new IllegalArgumentException("Candle timeframe does not match its canonical table");
            }
            MarketDataJdbc.bindDws(ps, kline);
        }
    }
}
