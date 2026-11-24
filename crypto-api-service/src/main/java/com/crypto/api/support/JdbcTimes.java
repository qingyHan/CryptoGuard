package com.crypto.api.support;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * 从结果集读取库中的 UTC 时间（N-17）。
 *
 * <p>ClickHouse、MySQL 中的时间都按 UTC 存储；{@link ResultSet#getTimestamp} 会按 JVM 默认时区解释，
 * 非 UTC 的 JVM 上读出的时间整体偏移。这里一律以 {@link LocalDateTime} 读取，库里是什么就是什么。</p>
 */
public final class JdbcTimes {

    private JdbcTimes() {
    }

    public static LocalDateTime utcDateTime(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, LocalDateTime.class);
    }

    public static LocalDateTime utcDateTime(ResultSet rs, int columnIndex) throws SQLException {
        return rs.getObject(columnIndex, LocalDateTime.class);
    }

    /** 库中 UTC 时间的 epoch 毫秒；没有值为 null。 */
    public static Long utcEpochMillis(ResultSet rs, String column) throws SQLException {
        LocalDateTime value = utcDateTime(rs, column);
        return value == null ? null : value.toInstant(ZoneOffset.UTC).toEpochMilli();
    }
}
