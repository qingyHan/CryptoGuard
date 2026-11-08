package com.crypto.api.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class ClickHouseSchemaInitializerTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Test
    void ensureTablesShouldExecuteOnlyTableDdlsFromSharedSchema() {
        String sql = """
                -- comment line
                CREATE DATABASE IF NOT EXISTS crypto_data;

                USE crypto_data;

                CREATE TABLE IF NOT EXISTS ods_trade_raw (
                    exchange String
                ) ENGINE = MergeTree()
                ORDER BY exchange;

                CREATE TABLE IF NOT EXISTS dwd_trade_norm (
                    exchange String
                ) ENGINE = MergeTree()
                ORDER BY exchange;
                """;

        ClickHouseSchemaInitializer initializer = new ClickHouseSchemaInitializer(
                jdbcTemplate,
                new ByteArrayResource(sql.getBytes(StandardCharsets.UTF_8)));

        initializer.ensureTables();

        ArgumentCaptor<String> ddlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, times(2)).execute(ddlCaptor.capture());
        List<String> executedStatements = ddlCaptor.getAllValues();
        assertEquals(2, executedStatements.size());
        assertTrue(executedStatements.stream().allMatch(statement -> statement.startsWith("CREATE TABLE IF NOT EXISTS")));
    }

    @Test
    void aStatementThatFailsStopsStartupNamingIt() {
        // C-12：此前 DDL 失败只记 warn，API 照常启动，读这些表与视图时才出错
        String sql = """
                CREATE TABLE IF NOT EXISTS ods_trade_raw (exchange String) ENGINE = MergeTree() ORDER BY exchange;
                CREATE TABLE IF NOT EXISTS broken (x Nope) ENGINE = MergeTree() ORDER BY x;
                """;
        org.mockito.Mockito.doNothing().when(jdbcTemplate).execute(org.mockito.ArgumentMatchers.startsWith(
                "CREATE TABLE IF NOT EXISTS ods_trade_raw"));
        org.mockito.Mockito.doThrow(new org.springframework.jdbc.BadSqlGrammarException("ddl", "x",
                new java.sql.SQLException("Unknown data type Nope"))).when(jdbcTemplate).execute(
                org.mockito.ArgumentMatchers.startsWith("CREATE TABLE IF NOT EXISTS broken"));

        ClickHouseSchemaInitializer initializer = new ClickHouseSchemaInitializer(
                jdbcTemplate, new ByteArrayResource(sql.getBytes(StandardCharsets.UTF_8)));

        IllegalStateException failure = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                initializer::ensureTables);
        assertTrue(failure.getMessage().contains("CREATE TABLE IF NOT EXISTS broken"), failure.getMessage());
    }

    @Test
    void aTableShapeThatCannotBeReadIsNotTakenForAMissingTable() {
        // C-12：此前读不到 system.tables 时按「表不存在」处理，跳过规范化迁移后照常启动
        String sql = """
                CREATE TABLE IF NOT EXISTS dws_kline_1m (std_symbol String) ENGINE = MergeTree() ORDER BY std_symbol;
                """;
        org.mockito.Mockito.when(jdbcTemplate.queryForObject(org.mockito.ArgumentMatchers.contains("system.tables"),
                org.mockito.ArgumentMatchers.eq(String.class), org.mockito.ArgumentMatchers.any(Object[].class)))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("clickhouse down"));

        ClickHouseSchemaInitializer initializer = new ClickHouseSchemaInitializer(
                jdbcTemplate, new ByteArrayResource(sql.getBytes(StandardCharsets.UTF_8)));

        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.dao.DataAccessResourceFailureException.class,
                initializer::ensureTables);
    }

    @Test
    void readModelViewsAreReplacedInPlaceNeverDroppedOnStartup() {
        // C-12：此前每次启动先 DROP VIEW ×4 再 CREATE，重启期间 KPI 视图短暂缺失
        ClickHouseSchemaInitializer initializer = new ClickHouseSchemaInitializer(
                jdbcTemplate, new ClassPathResource(ClickHouseSchemaInitializer.SHARED_SCHEMA_RESOURCE_PATH));
        List<String> statements = initializer.loadBootstrapStatements();

        assertTrue(statements.stream().noneMatch(sql -> sql.toUpperCase(java.util.Locale.ROOT).startsWith("DROP VIEW")));
        for (String view : List.of("ads_decision_trace_event", "ads_paper_trading_fixed_horizon_outcome_1m",
                "ads_decision_quality_fact", "ads_decision_quality_horizon_fact")) {
            assertTrue(statements.stream().anyMatch(sql -> sql.startsWith("CREATE OR REPLACE VIEW " + view + " AS")), view);
        }
    }

    @Test
    void sharedSchemaResourceShouldBeOnClasspath() {
        ClassPathResource resource = new ClassPathResource(ClickHouseSchemaInitializer.SHARED_SCHEMA_RESOURCE_PATH);
        assertTrue(resource.exists());
    }

    @Test
    void sharedSchemaShouldContainOptionalDepthAndFundingFacts() {
        ClickHouseSchemaInitializer initializer = new ClickHouseSchemaInitializer(
                jdbcTemplate,
                new ClassPathResource(ClickHouseSchemaInitializer.SHARED_SCHEMA_RESOURCE_PATH));

        List<String> statements = initializer.loadBootstrapStatements();

        assertTrue(statements.stream().anyMatch(sql -> sql.contains("dws_depth_liquidity_1m")));
        assertTrue(statements.stream().anyMatch(sql -> sql.contains("dws_funding_rate_1h")));
    }

    @Test
    void dwdSchemaMustDeclareTheEventIdUsedByItsReplacingKey() {
        ClickHouseSchemaInitializer initializer = new ClickHouseSchemaInitializer(
                jdbcTemplate,
                new ClassPathResource(ClickHouseSchemaInitializer.SHARED_SCHEMA_RESOURCE_PATH));

        String dwd = initializer.loadBootstrapStatements().stream()
                .filter(sql -> sql.contains("CREATE TABLE IF NOT EXISTS dwd_trade_norm"))
                .findFirst()
                .orElseThrow();

        assertTrue(dwd.matches("(?s).*ingest_time\\s+DateTime.*event_id\\s+String.*trade_id\\s+String.*"));
        assertTrue(dwd.contains("ORDER BY (std_symbol, event_time, exchange, event_id)"));
    }
}
