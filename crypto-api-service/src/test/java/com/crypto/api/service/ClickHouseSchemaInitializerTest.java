package com.crypto.api.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ClickHouseSchemaInitializerTest {

    @Mock
    private JdbcTemplate jdbc;

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void diagnosisUnknownValuesRequireTheForwardNullableSchema(boolean migrated) {
        var initializer = initializer("""
                CREATE TABLE IF NOT EXISTS ads_dq_diagnosis (cause String) ENGINE = ReplacingMergeTree;
                CREATE TABLE IF NOT EXISTS cog_ops_diagnosis_records (cpu_usage Float32) ENGINE = ReplacingMergeTree;
                """);
        tables(Map.of("ads_dq_diagnosis", "ReplacingMergeTree", "cog_ops_diagnosis_records", "ReplacingMergeTree"));
        String metricType = migrated ? "Nullable(Float32)" : "Float32";
        Map<String, Map<String, String>> metadata = Map.of(
                "cog_ops_diagnosis_records", Map.of("cpu_usage", metricType, "memory_usage", metricType,
                        "jvm_heap_usage", metricType, "runtime_evidence", "String"),
                "ads_dq_diagnosis", Map.of("cause", migrated ? "Nullable(Enum8('unknown' = 99))" : "Enum8('unknown' = 99)",
                        "confidence", metricType, "suggested_action", migrated ? "Nullable(String)" : "String",
                        "execution_path", "LowCardinality(String)", "degraded_reason", "String"));
        doAnswer(call -> {
            RowCallbackHandler handler = call.getArgument(1);
            for (var table : metadata.entrySet()) {
                for (var column : table.getValue().entrySet()) {
                    ResultSet row = mock(ResultSet.class);
                    when(row.getString("table")).thenReturn(table.getKey());
                    when(row.getString("name")).thenReturn(column.getKey());
                    when(row.getString("type")).thenReturn(column.getValue());
                    handler.processRow(row);
                }
            }
            return null;
        }).when(jdbc).query(contains("FROM system.columns"), any(RowCallbackHandler.class));
        if (migrated) initializer.validateSchema();
        else assertTrue(assertThrows(IllegalStateException.class, initializer::validateSchema).getMessage().contains("Nullable(Float32)"));
        verify(jdbc).query(contains("FROM system.tables"), any(RowCallbackHandler.class));
        verify(jdbc).query(contains("FROM system.columns"), any(RowCallbackHandler.class));
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void acceptsCurrentSchemaUsingOnlyMetadataQueries() {
        var initializer = initializer("""
                CREATE DATABASE IF NOT EXISTS crypto_data;
                USE crypto_data;
                CREATE TABLE IF NOT EXISTS dwd_trade_norm (event_id String) ENGINE = ReplacingMergeTree;
                CREATE VIEW IF NOT EXISTS sample_view AS SELECT 1;
                """);
        tables(Map.of("dwd_trade_norm", "ReplacingMergeTree", "sample_view", "View"));
        columns("dwd_trade_norm", "ingest_time", "event_id", "trade_id");

        initializer.validateSchema();

        verify(jdbc).query(contains("FROM system.tables"), any(RowCallbackHandler.class));
        verify(jdbc).query(contains("FROM system.columns"), any(RowCallbackHandler.class));
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void refusesLegacyShapeAndMissingObjectsWithoutModifyingThem() {
        var initializer = initializer("""
                CREATE TABLE IF NOT EXISTS dwd_trade_norm (event_id String) ENGINE = ReplacingMergeTree;
                CREATE TABLE IF NOT EXISTS cog_kpi_event (event_origin String) ENGINE = MergeTree;
                CREATE VIEW IF NOT EXISTS sample_view AS SELECT 1;
                """);
        tables(Map.of("dwd_trade_norm", "MergeTree", "cog_kpi_event", "MergeTree"));
        columns("dwd_trade_norm", "ingest_time", "trade_id");

        var failure = assertThrows(IllegalStateException.class, initializer::validateSchema);

        assertTrue(failure.getMessage().contains("dwd_trade_norm requires ReplacingMergeTree"));
        assertTrue(failure.getMessage().contains("dwd_trade_norm missing columns [event_id]"));
        assertTrue(failure.getMessage().contains("cog_kpi_event missing columns [event_origin]"));
        assertTrue(failure.getMessage().contains("sample_view missing"));
        verify(jdbc).query(contains("FROM system.tables"), any(RowCallbackHandler.class));
        verify(jdbc).query(contains("FROM system.columns"), any(RowCallbackHandler.class));
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void refusesVersionColumnsWithoutTheVersionedSortingKey() {
        var initializer = initializer("""
                CREATE TABLE IF NOT EXISTS ads_signal_outcome_eval_1m (model_version String)
                """);
        tables(Map.of("ads_signal_outcome_eval_1m", "ReplacingMergeTree"));
        columns("ads_signal_outcome_eval_1m", "max_adverse_excursion_bps", "model_version", "feature_version");

        var failure = assertThrows(IllegalStateException.class, initializer::validateSchema);

        assertTrue(failure.getMessage().contains("requires a version-aware sorting key"));
        verify(jdbc).query(contains("FROM system.tables"), any(RowCallbackHandler.class));
        verify(jdbc).query(contains("FROM system.columns"), any(RowCallbackHandler.class));
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void metadataFailureStopsStartup() {
        var initializer = initializer("CREATE TABLE IF NOT EXISTS dws_kline_1m (std_symbol String)");
        doThrow(new DataAccessResourceFailureException("clickhouse down")).when(jdbc)
                .query(contains("FROM system.tables"), any(RowCallbackHandler.class));

        assertThrows(DataAccessResourceFailureException.class, initializer::validateSchema);
        verify(jdbc).query(contains("FROM system.tables"), any(RowCallbackHandler.class));
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void bundledSchemaDeclaresTheReadModelsAndOptionalMarketFacts() throws Exception {
        var resource = new ClassPathResource(ClickHouseSchemaInitializer.SHARED_SCHEMA_RESOURCE_PATH);
        assertTrue(resource.exists());
        var objects = new ClickHouseSchemaInitializer(jdbc, resource).expectedObjects();

        for (String view : new String[] {"ads_decision_trace_event", "ads_paper_trading_fixed_horizon_outcome_1m",
                "ads_decision_quality_fact", "ads_decision_quality_horizon_fact"}) {
            assertEquals(Boolean.TRUE, objects.get(view), view);
        }
        assertEquals(Boolean.FALSE, objects.get("dws_depth_liquidity_1m"));
        assertEquals(Boolean.FALSE, objects.get("dws_funding_rate_1h"));
        assertEquals(Boolean.TRUE, new ClickHouseSchemaInitializer(jdbc).expectedObjects().get("ads_model_active_decision"));
        assertEquals(Boolean.FALSE, new ClickHouseSchemaInitializer(jdbc).expectedObjects().get("ads_model_decision_publication"));
        String ddl = resource.getContentAsString(StandardCharsets.UTF_8);
        assertFalse(ddl.contains("DROP VIEW"));
        assertTrue(ddl.contains("ORDER BY (std_symbol, event_time, exchange, event_id)"));
    }

    private ClickHouseSchemaInitializer initializer(String sql) {
        return new ClickHouseSchemaInitializer(jdbc, new ByteArrayResource(sql.getBytes(StandardCharsets.UTF_8)));
    }

    private void tables(Map<String, String> tables) {
        doAnswer(call -> {
            RowCallbackHandler handler = call.getArgument(1);
            for (var table : tables.entrySet()) {
                ResultSet row = mock(ResultSet.class);
                when(row.getString("name")).thenReturn(table.getKey());
                when(row.getString("engine")).thenReturn(table.getValue());
                handler.processRow(row);
            }
            return null;
        }).when(jdbc).query(contains("FROM system.tables"), any(RowCallbackHandler.class));
    }

    private void columns(String table, String... names) {
        doAnswer(call -> {
            RowCallbackHandler handler = call.getArgument(1);
            for (String name : names) {
                ResultSet row = mock(ResultSet.class);
                when(row.getString("table")).thenReturn(table);
                when(row.getString("name")).thenReturn(name);
                handler.processRow(row);
            }
            return null;
        }).when(jdbc).query(contains("FROM system.columns"), any(RowCallbackHandler.class));
    }
}
