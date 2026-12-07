package com.crypto.collector.service;

import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.ClassPathBeanDefinitionScanner;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.type.filter.AssignableTypeFilter;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ClickHouseFusedTickerWriterTest {

    private static final String FAILURE_SAMPLE = "collector_fusion_archive_write_failures_total";
    private final PrometheusMeterRegistry metrics = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);

    @AfterEach
    void closeRegistry() {
        metrics.close();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void configuredPersistenceSelectsOneWriter(boolean enabled) {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource(
                    "persistence-test", Map.of("collector.fusion.clickhouse.enabled", Boolean.toString(enabled))));
            context.getBeanFactory().registerSingleton("meterRegistry", metrics);
            if (enabled) {
                context.registerBean("collectorClickHouseJdbcTemplate",
                        JdbcTemplate.class, () -> mock(JdbcTemplate.class));
            }

            var scanner = new ClassPathBeanDefinitionScanner(context, false);
            scanner.addIncludeFilter(new AssignableTypeFilter(FusedTickerClickHouseWriter.class));
            scanner.scan(ClickHouseFusedTickerWriter.class.getPackageName());
            context.refresh();

            var writer = context.getBean(FusedTickerClickHouseWriter.class);
            if (enabled) {
                assertInstanceOf(ClickHouseFusedTickerWriter.class, writer);
                assertFailureSample(0);
            } else {
                assertInstanceOf(NoopFusedTickerClickHouseWriter.class, writer);
                writer.write(snapshot());
                assertTrue(metrics.scrape().lines().noneMatch(line -> line.startsWith(FAILURE_SAMPLE)));
            }
        }
    }

    @Test
    void writeShouldInsertFusedTickerSnapshot() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        ClickHouseFusedTickerWriter writer = new ClickHouseFusedTickerWriter(jdbcTemplate, metrics, 1_000L);

        writer.write(snapshot());

        verify(jdbcTemplate).update(contains("INSERT INTO dws_fused_ticker_1s"));
        assertFailureSample(0);
    }

    @Test
    void countsEachFailedWriteAndKeepsTheCountOnRecovery() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        when(jdbcTemplate.update(contains("INSERT INTO dws_fused_ticker_1s")))
                .thenThrow(new DataAccessResourceFailureException("归档连接失败"))
                .thenThrow(new DataAccessResourceFailureException("归档连接仍不可用"))
                .thenReturn(1);
        ClickHouseFusedTickerWriter writer = new ClickHouseFusedTickerWriter(jdbcTemplate, metrics, 60_000L);

        writer.write(null);
        assertFailureSample(0);
        writer.write(snapshot());
        assertFailureSample(1);
        writer.write(snapshot());
        assertFailureSample(2);
        writer.write(snapshot());
        assertFailureSample(2);
    }

    @Test
    void buildInsertSqlShouldUseDwsTableAndSortedMaps() {
        ClickHouseFusedTickerWriter writer = new ClickHouseFusedTickerWriter(mock(JdbcTemplate.class), metrics, 1_000L);

        String sql = writer.buildInsertSql(snapshot());

        assertTrue(sql.contains("INSERT INTO dws_fused_ticker_1s"));
        assertTrue(sql.contains("'binance', toDecimal128(101.00000000, 8), 'okx', toDecimal128(100.00000000, 8)"));
        assertTrue(sql.contains("toDateTime(1704067200, 'UTC')"));
    }

    private void assertFailureSample(int count) {
        assertEquals(List.of(FAILURE_SAMPLE + " " + count + ".0"),
                metrics.scrape().lines().filter(line -> line.startsWith(FAILURE_SAMPLE)).toList());
    }

    private FusedTickerClickHouseWriter.FusedTickerSnapshot snapshot() {
        return new FusedTickerClickHouseWriter.FusedTickerSnapshot(
                "BTC-USDT",
                new BigDecimal("100.123456789"),
                Map.of("okx", new BigDecimal("100"), "binance", new BigDecimal("101")),
                Map.of("okx", new BigDecimal("1.0"), "binance", new BigDecimal("0.9")),
                new BigDecimal("0.95"),
                Instant.parse("2024-01-01T00:00:00Z"));
    }
}
