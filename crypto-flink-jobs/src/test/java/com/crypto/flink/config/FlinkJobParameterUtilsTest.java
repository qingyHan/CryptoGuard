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

    @Test
    void resolveStringShouldPreferArgsOverSystemPropertyAndDefault() {
        String previous = System.getProperty("trade.source.topic");
        try {
            System.setProperty("trade.source.topic", "system-topic");
            ParameterTool params = ParameterTool.fromArgs(new String[]{"--trade.source.topic", "args-topic"});

            assertEquals("args-topic", FlinkJobParameterUtils.resolveString(
                    params,
                    "trade.source.topic",
                    "trade.source.topic",
                    "TRADE_SOURCE_TOPIC",
                    "default-topic"));
        } finally {
            restoreSystemProperty("trade.source.topic", previous);
        }
    }

    @Test
    void resolveStringShouldFallbackToSystemPropertyWhenArgsMissing() {
        String previous = System.getProperty("trade.output.topic");
        try {
            System.setProperty("trade.output.topic", "system-output-topic");
            ParameterTool params = ParameterTool.fromArgs(new String[0]);

            assertEquals("system-output-topic", FlinkJobParameterUtils.resolveString(
                    params,
                    "trade.output.topic",
                    "trade.output.topic",
                    "DWD_TRADE_TOPIC",
                    "default-output-topic"));
        } finally {
            restoreSystemProperty("trade.output.topic", previous);
        }
    }

    @Test
    void resolveStringShouldFallbackToDefaultWhenNoOverridesProvided() {
        ParameterTool params = ParameterTool.fromArgs(new String[0]);

        assertEquals("default-topic", FlinkJobParameterUtils.resolveString(
                params,
                "trade.source.topic",
                "missing.system.property",
                "MISSING_ENV",
                "default-topic"));
    }

    private static void restoreSystemProperty(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }
}
