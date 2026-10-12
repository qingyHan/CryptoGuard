package com.crypto.api.repository;

import com.crypto.api.dto.FundingRateSnapshot;
import com.crypto.common.utils.DateTimeUtil;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** 资金费率小时事实表访问层。 */
@Repository
public class FundingRateRepository {

    private static final String SELECT_COLUMNS = "exchange, std_symbol, exchange_symbol, bucket_time, "
            + "observed_at, funding_interval_hours, funding_rate, annualized_rate, "
            + "mark_price, index_price, basis, basis_rate, "
            + "next_funding_time, source, processed_at";
    private static final String INSERT_SQL = "INSERT INTO dws_funding_rate_1h (" + SELECT_COLUMNS + ") "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private final JdbcTemplate clickHouseJdbcTemplate;

    @SuppressFBWarnings(
            value = "EI_EXPOSE_REP2",
            justification = "JdbcTemplate 是由 Spring 管理并按设计共享的线程安全查询依赖")
    public FundingRateRepository(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    public boolean existsBucket(String exchange, String stdSymbol, LocalDateTime bucketTime) {
        Long count = clickHouseJdbcTemplate.queryForObject(
                "SELECT count() FROM dws_funding_rate_1h "
                        + "WHERE exchange = ? AND std_symbol = ? AND bucket_time = ?",
                Long.class,
                exchange,
                stdSymbol,
                bucketTime);
        return count != null && count > 0L;
    }

    public void insert(FundingRateSnapshot snapshot) {
        clickHouseJdbcTemplate.update(
                INSERT_SQL,
                snapshot.exchange(),
                snapshot.stdSymbol(),
                snapshot.exchangeSymbol(),
                snapshot.bucketTime(),
                snapshot.observedAt(),
                snapshot.fundingIntervalHours(),
                snapshot.fundingRate(),
                snapshot.annualizedRate(),
                snapshot.markPrice(),
                snapshot.indexPrice(),
                snapshot.basis(),
                snapshot.basisRate(),
                snapshot.nextFundingTime(),
                snapshot.source(),
                snapshot.processedAt());
    }

    public FundingRateSnapshot findLatest(String exchange, String stdSymbol) {
        List<FundingRateSnapshot> rows = clickHouseJdbcTemplate.query(
                "SELECT " + SELECT_COLUMNS + " FROM dws_funding_rate_1h FINAL "
                        + "WHERE exchange = ? AND std_symbol = ? ORDER BY bucket_time DESC LIMIT 1",
                ROW_MAPPER,
                exchange,
                stdSymbol);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public List<FundingRateSnapshot> findHistory(
            String exchange, String stdSymbol, LocalDateTime since, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 2_000));
        return clickHouseJdbcTemplate.query(
                "SELECT " + SELECT_COLUMNS + " FROM dws_funding_rate_1h FINAL "
                        + "WHERE exchange = ? AND std_symbol = ? AND bucket_time >= ? "
                        + "ORDER BY bucket_time DESC LIMIT " + safeLimit,
                ROW_MAPPER,
                exchange,
                stdSymbol,
                // bucket_time 为秒精度 DateTime，不能传 JDBC 默认生成的纳秒字符串。
                since.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
    }

    private static final RowMapper<FundingRateSnapshot> ROW_MAPPER = (rs, rowNum) -> new FundingRateSnapshot(
            rs.getString("exchange"),
            rs.getString("std_symbol"),
            rs.getString("exchange_symbol"),
            dateTime(rs, "bucket_time"),
            dateTime(rs, "observed_at"),
            rs.getInt("funding_interval_hours"),
            rs.getBigDecimal("funding_rate"),
            rs.getBigDecimal("annualized_rate"),
            rs.getBigDecimal("mark_price"),
            rs.getBigDecimal("index_price"),
            rs.getBigDecimal("basis"),
            rs.getBigDecimal("basis_rate"),
            nullableDateTime(rs, "next_funding_time"),
            rs.getString("source"),
            dateTime(rs, "processed_at"));

    private static LocalDateTime dateTime(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        if (value == null) {
            throw new SQLException("资金费率事实缺少时间列: " + column);
        }
        return DateTimeUtil.timestampToUtcDateTime(value.getTime());
    }

    private static LocalDateTime nullableDateTime(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : DateTimeUtil.timestampToUtcDateTime(value.getTime());
    }
}
