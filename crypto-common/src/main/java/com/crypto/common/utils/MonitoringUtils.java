package com.crypto.common.utils;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * 监控工具类——统一类型安全的转换方法。
 * <p>
 * 解决项目中 toLong / toDouble / formatBytes / formatDuration 在 6+ 个类中重复定义的问题。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
public final class MonitoringUtils {

    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");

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
     * 将未知类型转换为 LocalDateTime（SHANGHAI 时区）。
     */
    public static LocalDateTime toLocalDateTime(Object value) {
        if (value == null) return null;
        if (value instanceof LocalDateTime time) return time;
        if (value instanceof java.sql.Timestamp ts) return ts.toLocalDateTime();
        if (value instanceof java.util.Date date) {
            return Instant.ofEpochMilli(date.getTime()).atZone(SHANGHAI_ZONE).toLocalDateTime();
        }
        try {
            return LocalDateTime.parse(value.toString());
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
     * LocalDateTime → epoch millis（SHANGHAI 时区）。
     */
    public static long toEpochMillis(LocalDateTime time) {
        if (time == null) return 0L;
        return time.atZone(SHANGHAI_ZONE).toInstant().toEpochMilli();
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
