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
