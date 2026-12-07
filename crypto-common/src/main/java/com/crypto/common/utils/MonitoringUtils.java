package com.crypto.common.utils;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * 监控工具类——统一类型安全的转换方法。
 * <p>
 * 解决项目中 toLong / toDouble / formatBytes / formatDuration 在 6+ 个类中重复定义的问题。
 * </p>
 */
public final class MonitoringUtils {

    private static final ZoneId UTC_ZONE = DateTimeUtil.UTC_ZONE;

    private MonitoringUtils() {
        // utility class
    }

    /**
     * 将未知类型安全转换为 long，null 或无法解析时返回 0L。
     */
    public static long toLong(Object value) {
        if (value == null) return 0L;
        if (value instanceof Number number) return number.longValue();
        try {
            return Long.parseLong(value.toString());
        } catch (Exception e) {
            return 0L;
        }
    }

    /**
     * 将未知类型安全转换为 double，null 或无法解析时返回 0.0。
     */
    public static double toDouble(Object value) {
        if (value == null) return 0.0;
        if (value instanceof Number number) return number.doubleValue();
        try {
            return Double.parseDouble(value.toString());
        } catch (Exception e) {
            return 0.0;
        }
    }

    /**
     * 将监控读数转换为 Long；null、空白或无法解析时返回 null（未测量），不以 0 代替。
     * 读取「可能尚未写入」的监控键时应使用本方法，而不是 {@link #toLong(Object)}。
     */
    public static Long toNullableLong(Object value) {
        if (value == null) return null;
        if (value instanceof Number number) {
            try {
                return new BigDecimal(number.toString()).longValueExact();
            } catch (NumberFormatException | ArithmeticException e) {
                return null;
            }
        }
        String text = value.toString().trim();
        if (text.isEmpty()) return null;
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 将监控读数转换为 Double；null、空白、无法解析或非有限值时返回 null（未测量），不以 0 代替。
     */
    public static Double toNullableDouble(Object value) {
        if (value == null) return null;
        double parsed;
        if (value instanceof Number number) {
            parsed = number.doubleValue();
        } else {
            String text = value.toString().trim();
            if (text.isEmpty()) return null;
            try {
                parsed = Double.parseDouble(text);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return Double.isFinite(parsed) ? parsed : null;
    }

    /**
     * 将未知类型转换为 UTC LocalDateTime。
     */
    public static LocalDateTime toLocalDateTime(Object value) {
        if (value == null) return null;
        if (value instanceof LocalDateTime time) return time;
        if (value instanceof java.sql.Timestamp ts) return ts.toLocalDateTime();
        if (value instanceof java.util.Date date) {
            return Instant.ofEpochMilli(date.getTime()).atZone(UTC_ZONE).toLocalDateTime();
        }
        try {
            return DateTimeUtil.parseUtcDateTimeFlexible(value.toString());
        } catch (Exception ignore) {
            return null;
        }
    }

    /**
     * 从多个 LocalDateTime 中返回最晚的一个。
     */
    public static LocalDateTime maxDateTime(LocalDateTime... times) {
        if (times == null) return null;
        LocalDateTime max = null;
        for (LocalDateTime t : times) {
            if (t != null && (max == null || t.isAfter(max))) max = t;
        }
        return max;
    }

    /**
     * UTC LocalDateTime → epoch millis。
     */
    public static long toEpochMillis(LocalDateTime time) {
        if (time == null) return 0L;
        return time.atZone(UTC_ZONE).toInstant().toEpochMilli();
    }

    /**
     * 人可读的字节大小格式化（B / KB / MB / GB）。
     */
    public static String formatBytes(long bytes) {
        if (bytes < 0) return "N/A";
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format("%.2f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format("%.2f MB", mb);
        double gb = mb / 1024.0;
        return String.format("%.2f GB", gb);
    }

    /**
     * 毫秒时长 → 人可读格式（Xh Ym Zs）。
     */
    public static String formatDuration(long millis) {
        if (millis <= 0) return "0s";
        long seconds = millis / 1000;
        long minutes = seconds / 60;
        long hours = minutes / 60;
        if (hours > 0) return hours + "h " + (minutes % 60) + "m";
        if (minutes > 0) return minutes + "m " + (seconds % 60) + "s";
        return seconds + "s";
    }
}
