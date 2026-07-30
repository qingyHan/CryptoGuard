package com.crypto.flink.sink;

import com.crypto.common.utils.DateTimeUtil;
import com.crypto.flink.model.DepthLiquidityMetrics;
import org.apache.flink.api.connector.sink2.Sink;
import org.apache.flink.api.connector.sink2.SinkWriter;
import org.apache.flink.api.connector.sink2.WriterInitContext;

import java.io.IOException;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/** 一分钟盘口流动性指标 ClickHouse Sink。 */
public class DepthLiquidityClickHouseSink implements Sink<DepthLiquidityMetrics> {

    private static final long serialVersionUID = 1L;
    static final String INSERT_SQL = "INSERT INTO dws_depth_liquidity_1m "
            + "(exchange, std_symbol, window_start, window_end, avg_relative_spread, "
            + "max_relative_spread, avg_imbalance, max_abs_imbalance, avg_bid_depth_base_qty, "
            + "avg_ask_depth_base_qty, min_total_depth_base_qty, avg_total_depth_base_qty, "
            + "last_total_depth_base_qty, depth_drop_ratio, sample_count, latest_event_time, "
            + "latest_update_id, max_event_lag_ms, latest_mid_price, processed_at) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private final String clickhouseUrl;
    private final String password;

    public DepthLiquidityClickHouseSink(String clickhouseUrl, String password) {
        this.clickhouseUrl = clickhouseUrl;
        this.password = password;
    }

    @Override
    public SinkWriter<DepthLiquidityMetrics> createWriter(WriterInitContext context) throws IOException {
        return new Writer(clickhouseUrl, password);
    }

    private static class Writer extends AbstractClickHouseSinkWriter<DepthLiquidityMetrics> {

        Writer(String clickhouseUrl, String password) {
            // 每分钟每标的仅一行，逐条写入才能满足分钟级新鲜度，不能等待默认 100 行缓冲。
            super(clickhouseUrl, password, 1);
        }

        @Override
        protected String getInsertSql() {
            return INSERT_SQL;
        }

        @Override
        protected String getTableName() {
            return "dws_depth_liquidity_1m";
        }

        @Override
        protected void bindRow(PreparedStatement ps, DepthLiquidityMetrics row) throws SQLException {
            ps.setString(1, safeString(row.getExchange()));
            ps.setString(2, safeString(row.getStdSymbol()));
            ps.setTimestamp(3, toTimestamp(DateTimeUtil.timestampToUtcDateTime(row.getWindowStart())));
            ps.setTimestamp(4, toTimestamp(DateTimeUtil.timestampToUtcDateTime(row.getWindowEnd())));
            ps.setBigDecimal(5, safeDecimal(row.getAvgRelativeSpread()));
            ps.setBigDecimal(6, safeDecimal(row.getMaxRelativeSpread()));
            ps.setBigDecimal(7, safeDecimal(row.getAvgImbalance()));
            ps.setBigDecimal(8, safeDecimal(row.getMaxAbsImbalance()));
            ps.setBigDecimal(9, safeDecimal(row.getAvgBidDepthBaseQty()));
            ps.setBigDecimal(10, safeDecimal(row.getAvgAskDepthBaseQty()));
            ps.setBigDecimal(11, safeDecimal(row.getMinTotalDepthBaseQty()));
            ps.setBigDecimal(12, safeDecimal(row.getAvgTotalDepthBaseQty()));
            ps.setBigDecimal(13, safeDecimal(row.getLastTotalDepthBaseQty()));
            ps.setBigDecimal(14, safeDecimal(row.getDepthDropRatio()));
            ps.setLong(15, Math.max(0L, row.getSampleCount()));
            ps.setTimestamp(16, toTimestamp(DateTimeUtil.timestampToUtcDateTime(row.getLatestEventTime())));
            ps.setLong(17, Math.max(0L, row.getLatestUpdateId()));
            ps.setLong(18, Math.max(0L, row.getMaxEventLagMs()));
            ps.setBigDecimal(19, safeDecimal(row.getLatestMidPrice()));
            ps.setTimestamp(20, toTimestamp(DateTimeUtil.timestampToUtcDateTime(row.getProcessedAt())));
        }

        private static BigDecimal safeDecimal(BigDecimal value) {
            return value == null ? BigDecimal.ZERO : value;
        }

        private static String safeString(String value) {
            return value == null ? "" : value;
        }
    }
}
