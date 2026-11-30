package com.crypto.common.utils;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.*;

/**
 * MonitoringUtils 单元测试
 */
@DisplayName("MonitoringUtils — 类型安全转换工具")
class MonitoringUtilsTest {

    // ========== toLong ==========

    @Test
    @DisplayName("toLong: null → 0L")
    void toLong_null_returnsZero() {
        assertEquals(0L, MonitoringUtils.toLong(null));
    }

    @Test
    @DisplayName("toLong: Number 类型直接转换")
    void toLong_number_convertsCorrectly() {
        assertEquals(42L, MonitoringUtils.toLong(42));
        assertEquals(100L, MonitoringUtils.toLong(100L));
        assertEquals(3L, MonitoringUtils.toLong(3.9));  // truncate
    }

    @Test
    @DisplayName("toLong: String 数字解析")
    void toLong_string_parses() {
        assertEquals(123L, MonitoringUtils.toLong("123"));
        assertEquals(-5L, MonitoringUtils.toLong("-5"));
    }

    @Test
    @DisplayName("toLong: 非法字符串 → 0L")
    void toLong_invalidString_returnsZero() {
        assertEquals(0L, MonitoringUtils.toLong("abc"));
        assertEquals(0L, MonitoringUtils.toLong(""));
    }

    // ========== toDouble ==========

    @Test
    @DisplayName("toDouble: null → 0.0")
    void toDouble_null_returnsZero() {
        assertEquals(0.0, MonitoringUtils.toDouble(null));
    }

    @Test
    @DisplayName("toDouble: Number 类型直接转换")
    void toDouble_number_convertsCorrectly() {
        assertEquals(3.14, MonitoringUtils.toDouble(3.14), 0.001);
        assertEquals(42.0, MonitoringUtils.toDouble(42));
    }

    @Test
    @DisplayName("toDouble: String 数字解析")
    void toDouble_string_parses() {
        assertEquals(1.5, MonitoringUtils.toDouble("1.5"), 0.001);
    }

    @Test
    @DisplayName("toDouble: 非法字符串 → 0.0")
    void toDouble_invalidString_returnsZero() {
        assertEquals(0.0, MonitoringUtils.toDouble("not-a-number"));
    }

    // ========== toLocalDateTime ==========

    @Test
    @DisplayName("toLocalDateTime: null → null")
    void toLocalDateTime_null_returnsNull() {
        assertNull(MonitoringUtils.toLocalDateTime(null));
    }

    @Test
    @DisplayName("toLocalDateTime: LocalDateTime 直接返回")
    void toLocalDateTime_localDateTime_passThrough() {
        LocalDateTime now = LocalDateTime.now();
        assertSame(now, MonitoringUtils.toLocalDateTime(now));
    }

    @Test
    @DisplayName("toLocalDateTime: java.sql.Timestamp 转换")
    void toLocalDateTime_timestamp_converts() {
        LocalDateTime expected = LocalDateTime.of(2024, 1, 15, 10, 30, 0);
        Timestamp ts = Timestamp.valueOf(expected);
        assertEquals(expected, MonitoringUtils.toLocalDateTime(ts));
    }

    @Test
    @DisplayName("toLocalDateTime: java.util.Date 转换(UTC 时区)")
    void toLocalDateTime_date_convertsWithUtcZone() {
        Date date = new Date(0L); // epoch
        LocalDateTime result = MonitoringUtils.toLocalDateTime(date);
        assertNotNull(result);
        LocalDateTime expected = LocalDateTime.of(1970, 1, 1, 0, 0, 0);
        assertEquals(expected, result);
    }

    @Test
    @DisplayName("toLocalDateTime: 带 Z 的字符串按 UTC 解析")
    void toLocalDateTime_instantString_parsesAsUtc() {
        LocalDateTime result = MonitoringUtils.toLocalDateTime("2026-04-22T12:30:45Z");
        assertEquals(LocalDateTime.of(2026, 4, 22, 12, 30, 45), result);
    }

    @Test
    @DisplayName("toLocalDateTime: ISO String 解析")
    void toLocalDateTime_isoString_parses() {
        LocalDateTime result = MonitoringUtils.toLocalDateTime("2024-06-15T14:30:00");
        assertEquals(LocalDateTime.of(2024, 6, 15, 14, 30, 0), result);
    }

    @Test
    @DisplayName("toLocalDateTime: 非法字符串 → null")
    void toLocalDateTime_invalidString_returnsNull() {
        assertNull(MonitoringUtils.toLocalDateTime("not-a-date"));
    }

    // ========== maxDateTime ==========

    @Test
    @DisplayName("maxDateTime: null 输入 → null")
    void maxDateTime_null_returnsNull() {
        assertNull(MonitoringUtils.maxDateTime((LocalDateTime[]) null));
    }

    @Test
    @DisplayName("maxDateTime: 全 null 元素 → null")
    void maxDateTime_allNulls_returnsNull() {
        assertNull(MonitoringUtils.maxDateTime(null, null, null));
    }

    @Test
    @DisplayName("maxDateTime: 返回最大时间")
    void maxDateTime_returnsLatest() {
        LocalDateTime t1 = LocalDateTime.of(2024, 1, 1, 0, 0);
        LocalDateTime t2 = LocalDateTime.of(2024, 6, 15, 12, 0);
        LocalDateTime t3 = LocalDateTime.of(2024, 3, 10, 8, 0);
        assertEquals(t2, MonitoringUtils.maxDateTime(t1, null, t2, t3));
    }

    // ========== toEpochMillis ==========

    @Test
    @DisplayName("toEpochMillis: null → 0L")
    void toEpochMillis_null_returnsZero() {
        assertEquals(0L, MonitoringUtils.toEpochMillis(null));
    }

    @Test
    @DisplayName("toEpochMillis: 正常转换（UTC 时区）")
    void toEpochMillis_convertsWithUtcZone() {
        LocalDateTime ldt = LocalDateTime.of(2024, 1, 1, 8, 0, 0);
        long expected = Instant.parse("2024-01-01T08:00:00Z").toEpochMilli();
        assertEquals(expected, MonitoringUtils.toEpochMillis(ldt));
    }

    // ========== formatBytes ==========

    @Test
    @DisplayName("formatBytes: 负数 → N/A")
    void formatBytes_negative_returnsNA() {
        assertEquals("N/A", MonitoringUtils.formatBytes(-1));
    }

    @Test
    @DisplayName("formatBytes: 字节范围")
    void formatBytes_bytes() {
        assertEquals("0 B", MonitoringUtils.formatBytes(0));
        assertEquals("512 B", MonitoringUtils.formatBytes(512));
    }

    @Test
    @DisplayName("formatBytes: KB/MB/GB 格式化")
    void formatBytes_units() {
        assertEquals("1.00 KB", MonitoringUtils.formatBytes(1024));
        assertEquals("1.00 MB", MonitoringUtils.formatBytes(1024 * 1024));
        assertEquals("1.00 GB", MonitoringUtils.formatBytes(1024L * 1024 * 1024));
    }

    // ========== toNullableLong / toNullableDouble ==========

    @Test
    @DisplayName("toNullable*: 未写入或无法解析的监控读数是未知（null），不是 0")
    void nullableReadsKeepUnknownDistinctFromZero() {
        assertNull(MonitoringUtils.toNullableLong(null));
        assertNull(MonitoringUtils.toNullableLong(" "));
        assertNull(MonitoringUtils.toNullableLong("abc"));
        assertEquals(0L, MonitoringUtils.toNullableLong("0"));
        assertEquals(42L, MonitoringUtils.toNullableLong(42));
        assertNull(MonitoringUtils.toNullableLong(1.5d));
        assertNull(MonitoringUtils.toNullableLong(Double.NaN));
        assertNull(MonitoringUtils.toNullableLong(Double.POSITIVE_INFINITY));
        assertNull(MonitoringUtils.toNullableLong(new java.math.BigInteger("9223372036854775808")));
        assertNull(MonitoringUtils.toNullableDouble(null));
        assertNull(MonitoringUtils.toNullableDouble("NaN"));
        assertNull(MonitoringUtils.toNullableDouble("x"));
        assertEquals(0.0, MonitoringUtils.toNullableDouble("0"));
        assertEquals(0.25, MonitoringUtils.toNullableDouble("0.25"));
    }

    // ========== formatDuration ==========

    @Test
    @DisplayName("formatDuration: 0或负数 → 0s")
    void formatDuration_zeroOrNeg() {
        assertEquals("0s", MonitoringUtils.formatDuration(0));
        assertEquals("0s", MonitoringUtils.formatDuration(-100));
    }

    @Test
    @DisplayName("formatDuration: 秒级")
    void formatDuration_seconds() {
        assertEquals("5s", MonitoringUtils.formatDuration(5000));
    }

    @Test
    @DisplayName("formatDuration: 分钟级")
    void formatDuration_minutes() {
        assertEquals("2m 30s", MonitoringUtils.formatDuration(150_000));
    }

    @Test
    @DisplayName("formatDuration: 小时级")
    void formatDuration_hours() {
        assertEquals("1h 30m", MonitoringUtils.formatDuration(5_400_000));
    }
}
