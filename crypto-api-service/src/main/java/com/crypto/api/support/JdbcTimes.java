package com.crypto.api.support;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/**
 * 从结果集读取库中的 UTC 时间。
 *
 * <p>ClickHouse、MySQL 中的时间都按 UTC 存储；{@link ResultSet#getTimestamp} 会按 JVM 默认时区解释，
 * 非 UTC 的 JVM 上读出的时间整体偏移。这里一律以 {@link LocalDateTime} 读取，库里是什么就是什么。</p>
 */
public final class JdbcTimes {

    private static final DateTimeFormatter CLICKHOUSE_DATETIME64_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSSSSSSSS");

    private JdbcTimes() {
    }

    /** 显式查询边界保留全部小数秒，避免向下取整后读入窗口外的记录。 */
    public static String clickHouseDateTime64(LocalDateTime value) {
        return value.format(CLICKHOUSE_DATETIME64_FORMATTER);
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
