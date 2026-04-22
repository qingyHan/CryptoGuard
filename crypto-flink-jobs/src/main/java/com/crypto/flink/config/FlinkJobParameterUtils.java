package com.crypto.flink.config;

import org.apache.flink.util.ParameterTool;

/**
 * Flink 作业参数辅助方法。
 */
public final class FlinkJobParameterUtils {

    private FlinkJobParameterUtils() {
    }

    public static String resolveClickHousePassword(ParameterTool params) {
        String password = firstNonBlank(
                params.get("clickhouse.password"),
                System.getProperty("clickhouse.password"),
                System.getenv("CLICKHOUSE_PASSWORD"));
        if (password == null) {
            throw new IllegalArgumentException(
                    "Missing required ClickHouse password. "
                            + "Provide --clickhouse.password, -Dclickhouse.password, "
                            + "or environment variable CLICKHOUSE_PASSWORD.");
        }
        return password;
    }

    public static String resolveString(ParameterTool params,
                                       String paramKey,
                                       String systemPropertyKey,
                                       String envKey,
                                       String defaultValue) {
        return firstNonBlank(
                params != null && paramKey != null ? params.get(paramKey) : null,
                systemPropertyKey != null ? System.getProperty(systemPropertyKey) : null,
                envKey != null ? System.getenv(envKey) : null,
                defaultValue);
    }

    private static String firstNonBlank(String... candidates) {
        if (candidates == null) {
            return null;
        }
        for (String candidate : candidates) {
            if (candidate != null && !candidate.isBlank()) {
                return candidate;
            }
        }
        return null;
    }
}
