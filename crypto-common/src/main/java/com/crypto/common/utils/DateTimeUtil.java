package com.crypto.common.utils;

import com.crypto.common.constants.SystemConstants;

import java.time.*;
import java.time.format.DateTimeParseException;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.sql.Timestamp;

/**
 * 日期时间工具类
 * <p>
 * 封装基于 {@link java.time} 包的常用操作，统一项目内部时间语义。
 * 项目内部统一使用 UTC 存储和计算，展示层若需本地化必须在边界显式转换。
 * </p>
 */
public final class DateTimeUtil {

    /**
     * 项目内部统一使用 UTC。
     */
    public static final ZoneId UTC_ZONE = ZoneOffset.UTC;
    
    private static final DateTimeFormatter DATETIME_FORMATTER = DateTimeFormatter
            .ofPattern(SystemConstants.DATETIME_FORMAT);
    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern(SystemConstants.DATE_FORMAT);

    private DateTimeUtil() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated");
    }

    /**
     * 毫秒时间戳转 UTC LocalDateTime。
     *
     * @param timestamp 毫秒时间戳
     * @return UTC LocalDateTime
     */
    public static LocalDateTime timestampToUtcDateTime(long timestamp) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(timestamp), UTC_ZONE);
    }

    /**
     * UTC LocalDateTime 转毫秒时间戳。
     *
     * @param localDateTime UTC LocalDateTime
     * @return 毫秒时间戳
     */
    public static long utcDateTimeToTimestamp(LocalDateTime localDateTime) {
        if (localDateTime == null) {
            return 0L;
        }
        return utcDateTimeToInstant(localDateTime).toEpochMilli();
    }

    /**
     * UTC LocalDateTime 转 Instant。
     *
     * @param localDateTime UTC LocalDateTime
     * @return Instant
     */
    public static Instant utcDateTimeToInstant(LocalDateTime localDateTime) {
        if (localDateTime == null) {
            return Instant.EPOCH;
        }
        return localDateTime.atZone(UTC_ZONE).toInstant();
    }

    /**
     * 格式化LocalDateTime
     *
     * @param localDateTime LocalDateTime
     * @return 格式化字符串
     */
    public static String format(LocalDateTime localDateTime) {
        if (localDateTime == null) {
            return null;
        }
        return localDateTime.format(DATETIME_FORMATTER);
    }

    /**
     * 格式化LocalDate
     *
     * @param localDate LocalDate
     * @return 格式化字符串
     */
    public static String format(LocalDate localDate) {
        if (localDate == null) {
            return null;
        }
        return localDate.format(DATE_FORMATTER);
    }

    /**
     * 解析日期时间字符串
     *
     * @param dateTimeStr 日期时间字符串
     * @return LocalDateTime
     */
    public static LocalDateTime parseDateTime(String dateTimeStr) {
        if (dateTimeStr == null || dateTimeStr.isEmpty()) {
            return null;
        }
        return LocalDateTime.parse(dateTimeStr, DATETIME_FORMATTER);
    }

    /**
     * 按 UTC 语义解析日期时间字符串。
     *
     * <p>支持无时区字符串、显式 UTC instant 以及带偏移时间。
     *
     * @param dateTimeStr 日期时间字符串
     * @return UTC LocalDateTime
     */
    public static LocalDateTime parseUtcDateTimeFlexible(String dateTimeStr) {
        if (dateTimeStr == null || dateTimeStr.isBlank()) {
            return null;
        }
        String normalized = dateTimeStr.trim().replace(' ', 'T');
        try {
            return LocalDateTime.ofInstant(Instant.parse(normalized), UTC_ZONE);
        } catch (DateTimeParseException ignore) {
            // fall through
        }
        try {
            return OffsetDateTime.parse(normalized).withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
        } catch (DateTimeParseException ignore) {
            // fall through
        }
        return LocalDateTime.parse(normalized);
    }

    /**
     * 解析日期字符串
     *
     * @param dateStr 日期字符串
     * @return LocalDate
     */
    public static LocalDate parseDate(String dateStr) {
        if (dateStr == null || dateStr.isEmpty()) {
            return null;
        }
        return LocalDate.parse(dateStr, DATE_FORMATTER);
    }

    /**
     * 获取当前时间戳(毫秒)
     *
     * @return 毫秒时间戳
     */
    public static long currentTimestamp() {
        return System.currentTimeMillis();
    }

    /**
     * 获取当前 UTC LocalDateTime。
     *
     * @return UTC LocalDateTime
     */
    public static LocalDateTime nowUtc() {
        // 截到毫秒精度：clickhouse-jdbc 0.7.x 在 setObject(LocalDateTime) 时把纳秒粒度
        // 序列化为 "yyyy-MM-dd HH:mm:ss.nnnnnnnnn"；目标列为 DateTime（秒精度）时 CH 抛
        // Code 53 TYPE_MISMATCH。统一在源头截到毫秒，既保留 DateTime64(3) 可用精度，
        // 也让 DateTime 秒级列正常接受（CH 自动截 ms 尾部）。
        return LocalDateTime.now(UTC_ZONE).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
    }

    /**
     * 获取当前 UTC Instant。
     *
     * @return UTC Instant
     */
    public static Instant nowUtcInstant() {
        return Instant.now();
    }

    /**
     * 将项目内部 UTC 墙钟时间安全转换为 JDBC 时间戳。
     * {@link Timestamp#valueOf(LocalDateTime)} 使用 JVM 默认时区解释输入，
     * 在非 UTC 容器中会产生隐蔽的时移；所有数据库边界统一走此方法。
     */
    public static Timestamp toUtcTimestamp(LocalDateTime localDateTime) {
        return localDateTime == null ? null : Timestamp.from(utcDateTimeToInstant(localDateTime));
    }

    /**
     * 将 UTC LocalDateTime 格式化为 ISO-8601 Instant 字符串（带 Z）。
     *
     * @param localDateTime UTC LocalDateTime
     * @return ISO-8601 Instant 字符串
     */
    public static String formatUtcInstant(LocalDateTime localDateTime) {
        if (localDateTime == null) {
            return null;
        }
        return utcDateTimeToInstant(localDateTime).toString();
    }

    /**
     * 将 Instant 格式化为 ISO-8601 Instant 字符串（带 Z）。
     *
     * @param instant Instant
     * @return ISO-8601 Instant 字符串
     */
    public static String formatUtcInstant(Instant instant) {
        if (instant == null) {
            return null;
        }
        return instant.toString();
    }

    /**
     * Date 转 UTC LocalDateTime。
     *
     * @param date Date
     * @return UTC LocalDateTime
     */
    public static LocalDateTime dateToUtcDateTime(Date date) {
        if (date == null) {
            return null;
        }
        return date.toInstant().atZone(UTC_ZONE).toLocalDateTime();
    }

    /**
     * UTC LocalDateTime 转 Date。
     *
     * @param localDateTime UTC LocalDateTime
     * @return Date
     */
    public static Date utcDateTimeToDate(LocalDateTime localDateTime) {
        if (localDateTime == null) {
            return null;
        }
        return Date.from(utcDateTimeToInstant(localDateTime));
    }

    /**
     * 计算两个时间之间的秒数
     *
     * @param start 开始时间
     * @param end   结束时间
     * @return 秒数
     */
    public static long secondsBetween(LocalDateTime start, LocalDateTime end) {
        if (start == null || end == null) {
            return 0L;
        }
        return Duration.between(start, end).getSeconds();
    }

    /**
     * 计算两个时间之间的分钟数
     *
     * @param start 开始时间
     * @param end   结束时间
     * @return 分钟数
     */
    public static long minutesBetween(LocalDateTime start, LocalDateTime end) {
        if (start == null || end == null) {
            return 0L;
        }
        return Duration.between(start, end).toMinutes();
    }

    /**
     * 获取 UTC 分钟开始时间（秒和毫秒归零）。
     *
     * @param timestamp 时间戳
     * @return 分钟开始时间
     */
    public static LocalDateTime getUtcMinuteStart(long timestamp) {
        LocalDateTime dateTime = timestampToUtcDateTime(timestamp);
        return dateTime.withSecond(0).withNano(0);
    }

    /**
     * 获取 UTC 小时开始时间。
     *
     * @param timestamp 时间戳
     * @return 小时开始时间
     */
    public static LocalDateTime getUtcHourStart(long timestamp) {
        LocalDateTime dateTime = timestampToUtcDateTime(timestamp);
        return dateTime.withMinute(0).withSecond(0).withNano(0);
    }

    /**
     * 获取 UTC 天开始时间。
     *
     * @param timestamp 时间戳
     * @return 天开始时间
     */
    public static LocalDateTime getUtcDayStart(long timestamp) {
        LocalDateTime dateTime = timestampToUtcDateTime(timestamp);
        return dateTime.toLocalDate().atStartOfDay();
    }

    /**
     * 毫秒时间戳转 UTC 格式化字符串。
     *
     * @param timestamp 毫秒时间戳
     * @return 格式化字符串
     */
    public static String timestampToUtcString(long timestamp) {
        LocalDateTime localDateTime = timestampToUtcDateTime(timestamp);
        return format(localDateTime);
    }

    /**
     * @deprecated 使用 {@link #timestampToUtcDateTime(long)} 明确 UTC 语义。
     */
    @Deprecated(since = "2026-04-16")
    public static LocalDateTime timestampToLocalDateTime(long timestamp) {
        return timestampToUtcDateTime(timestamp);
    }

    /**
     * @deprecated 使用 {@link #utcDateTimeToTimestamp(LocalDateTime)} 明确 UTC 语义。
     */
    @Deprecated(since = "2026-04-16")
    public static long localDateTimeToTimestamp(LocalDateTime localDateTime) {
        return utcDateTimeToTimestamp(localDateTime);
    }

    /**
     * @deprecated 使用 {@link #nowUtc()} 明确 UTC 语义。
     */
    @Deprecated(since = "2026-04-16")
    public static LocalDateTime now() {
        return nowUtc();
    }

    /**
     * @deprecated 使用 {@link #dateToUtcDateTime(Date)} 明确 UTC 语义。
     */
    @Deprecated(since = "2026-04-16")
    public static LocalDateTime dateToLocalDateTime(Date date) {
        return dateToUtcDateTime(date);
    }

    /**
     * @deprecated 使用 {@link #utcDateTimeToDate(LocalDateTime)} 明确 UTC 语义。
     */
    @Deprecated(since = "2026-04-16")
    public static Date localDateTimeToDate(LocalDateTime localDateTime) {
        return utcDateTimeToDate(localDateTime);
    }

    /**
     * @deprecated 使用 {@link #getUtcMinuteStart(long)} 明确 UTC 语义。
     */
    @Deprecated(since = "2026-04-16")
    public static LocalDateTime getMinuteStart(long timestamp) {
        return getUtcMinuteStart(timestamp);
    }

    /**
     * @deprecated 使用 {@link #getUtcHourStart(long)} 明确 UTC 语义。
     */
    @Deprecated(since = "2026-04-16")
    public static LocalDateTime getHourStart(long timestamp) {
        return getUtcHourStart(timestamp);
    }

    /**
     * @deprecated 使用 {@link #getUtcDayStart(long)} 明确 UTC 语义。
     */
    @Deprecated(since = "2026-04-16")
    public static LocalDateTime getDayStart(long timestamp) {
        return getUtcDayStart(timestamp);
    }

    /**
     * @deprecated 使用 {@link #timestampToUtcString(long)} 明确 UTC 语义。
     */
    @Deprecated(since = "2026-04-16")
    public static String timestampToString(long timestamp) {
        return timestampToUtcString(timestamp);
    }
}
