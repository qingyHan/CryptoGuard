package com.crypto.flink.sink;

import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.connector.sink2.Sink;
import org.apache.flink.api.connector.sink2.SinkWriter;
import org.apache.flink.api.connector.sink2.WriterInitContext;
import org.apache.flink.api.java.tuple.Tuple5;

import java.io.IOException;
import java.math.BigDecimal;
import java.sql.*;
import java.time.Instant;

/**
 * ADS 应用层 ClickHouse Sink — 特征快照
 * <p>
 * 将 Flink 计算的实时技术特征（RSI、MACD、Volume、Trend）写入 {@code ads_feature_snapshot_1m} 表。
 * 作为数据仓库应用层（ADS）的核心组成，直接服务于 API 查询和策略引擎。
 * </p>
 *
 * <h3>ADS 层定位</h3>
 * <ul>
 *   <li>DWS（汇总层）→ <strong>ADS（应用层）</strong></li>
 *   <li>ADS 对 DWS K 线数据计算衍生特征（技术指标），预计算存储</li>
 *   <li>面向 API 直接查询，无需实时计算</li>
 * </ul>
 *
 * <p>输入 Tuple5: (symbol, rsi, macd, volume, trend)</p>
 *
 * @author Qingyang Han
 * @since 2.0.0
 */
@Slf4j
public class AdsFeatureClickHouseSink implements Sink<Tuple5<String, BigDecimal, BigDecimal, BigDecimal, String>> {

    private static final long serialVersionUID = 1L;

    private final String clickhouseUrl;
    private final String password;

    public AdsFeatureClickHouseSink(String clickhouseUrl, String password) {
        this.clickhouseUrl = clickhouseUrl;
        this.password = password;
    }

    @Override
    public SinkWriter<Tuple5<String, BigDecimal, BigDecimal, BigDecimal, String>> createWriter(
            WriterInitContext context) throws IOException {
        return new AdsFeatureSinkWriter(clickhouseUrl, password);
    }

    // ========== Inner Writer ==========

    private static class AdsFeatureSinkWriter
            extends AbstractClickHouseSinkWriter<Tuple5<String, BigDecimal, BigDecimal, BigDecimal, String>> {

        AdsFeatureSinkWriter(String clickhouseUrl, String password) {
            super(clickhouseUrl, password);
        }

        @Override
        protected String getInsertSql() {
            return "INSERT INTO ads_feature_snapshot_1m (std_symbol, ts, rsi, macd, vol, trend) " +
                   "VALUES (?, ?, ?, ?, ?, ?)";
        }

        @Override
        protected String getTableName() {
            return "ads_feature_snapshot_1m";
        }

        @Override
        protected void bindRow(PreparedStatement ps,
                Tuple5<String, BigDecimal, BigDecimal, BigDecimal, String> feature) throws SQLException {
            ps.setString(1, feature.f0);
            ps.setTimestamp(2, Timestamp.from(Instant.now()));
            ps.setBigDecimal(3, feature.f1);
            ps.setBigDecimal(4, feature.f2);
            ps.setBigDecimal(5, feature.f3);
            ps.setString(6, feature.f4);
        }
    }
}
