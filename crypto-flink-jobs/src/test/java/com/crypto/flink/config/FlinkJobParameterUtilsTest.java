package com.crypto.flink.config;

import org.apache.flink.util.ParameterTool;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FlinkJobParameterUtilsTest {

    @Test
    void resolveClickHousePasswordShouldPreferArgs() {
        ParameterTool params = ParameterTool.fromArgs(new String[]{"--clickhouse.password", "from-args"});
        assertEquals("from-args", FlinkJobParameterUtils.resolveClickHousePassword(params));
    }

    @Test
    void resolveClickHousePasswordShouldFallbackToSystemProperty() {
        String previous = System.getProperty("clickhouse.password");
        try {
            System.setProperty("clickhouse.password", "from-system-property");
            ParameterTool params = ParameterTool.fromArgs(new String[0]);
            assertEquals("from-system-property", FlinkJobParameterUtils.resolveClickHousePassword(params));
        } finally {
            restoreSystemProperty("clickhouse.password", previous);
        }
    }

    @Test
    void resolveClickHousePasswordShouldFailWhenAllSourcesMissing() {
        String previous = System.getProperty("clickhouse.password");
        try {
            System.clearProperty("clickhouse.password");
            ParameterTool params = ParameterTool.fromArgs(new String[0]);
            assertThrows(IllegalArgumentException.class,
                    () -> FlinkJobParameterUtils.resolveClickHousePassword(params));
        } finally {
            restoreSystemProperty("clickhouse.password", previous);
        }
    }

    private static void restoreSystemProperty(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }
}
