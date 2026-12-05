package com.crypto.api.service;

import jakarta.annotation.PostConstruct;
import com.crypto.common.constants.MarketDataTables;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** API 只读取模式元数据。变更由部署迁移或停写维护执行。 */
@Slf4j
@Service
public class ClickHouseSchemaInitializer {

    static final String SHARED_SCHEMA_RESOURCE_PATH = "db/clickhouse/schema-00-layered.sql";
    private static final Pattern DECLARATION = Pattern.compile(
            "^[ \\t]*CREATE[ \\t]+(TABLE IF NOT EXISTS|OR REPLACE TABLE|OR REPLACE VIEW)[ \\t]+([a-z_][a-z0-9_]*)\\b",
            Pattern.MULTILINE);

    private static final List<String> KLINE_COLUMNS = List.of(
            "std_symbol", "open_time", "close_time", "open", "high", "low", "close",
            "volume", "quote_volume", "trades", "version", "updated_at", "source_times", "source_revisions");
    private static final Map<String, List<String>> REQUIRED_TABLE_COLUMNS = Map.ofEntries(
            Map.entry("dws_kline_1m", KLINE_COLUMNS),
            Map.entry("dws_kline_5m", KLINE_COLUMNS),
            Map.entry("dws_kline_15m", KLINE_COLUMNS),
            Map.entry("dws_kline_1h", KLINE_COLUMNS),
            Map.entry("ads_feature_snapshot_1m", List.of(
                    "std_symbol", "timeframe", "ts", "rsi", "macd", "vol", "macd_ratio",
                    "realized_volatility_20", "trend", "feature_version", "source_window_start",
                    "source_window_end", "lookback_bars", "feature_set_hash", "closed_at",
                    "available_at", "feature_spec_digest", "updated_at", "source_revisions", "fact_id")),
            Map.entry(MarketDataTables.FEATURE_PUBLICATIONS, List.of("fact_id", "feature_ts", "acknowledged_at")),
            Map.entry(MarketDataTables.SOURCE_BINDING, List.of("pipeline", "topic", "topic_id", "partitions", "contract_version", "bound_at")),
            Map.entry(MarketDataTables.LEGACY_KLINES, List.of("symbol", "interval", "open_time", "close_time", "open", "high", "low", "close", "volume", "quote_volume", "trades", "version", "insert_time")),
            Map.entry("ads_model_signal_1m", List.of(
                    "std_symbol", "timeframe", "ts", "model_name", "signal", "score", "model_version",
                    "feature_version", "feature_ts", "training_window", "updated_at", "decision_id", "decision_context_hash", "decision_context_json",
                    "decided_at", "evaluation_ts", "snapshot_digest", "input_json", "active_path",
                    "gate_status", "gate_action", "recommendation_status", "publication_required")),
            Map.entry("ads_model_decision_publication", List.of("std_symbol", "decision_id", "decision_ts", "acknowledged_at")),
            Map.entry("ads_dq_event_quarantine", List.of(
                    "exchange", "source_symbol", "std_symbol", "event_time", "quarantined_at",
                    "trade_id", "side", "price", "qty", "quote_qty", "latency_ms", "dq_score",
                    "reason_code", "reason_detail", "stage", "raw_event_json")),
            Map.entry("ads_dq_metrics_1m", List.of(
                    "ts", "avg_score", "missing_rate", "outlier_rate", "coverage", "total_events", "outliers")),
            Map.entry("ads_source_health_1m", List.of(
                    "ts", "global_coverage", "healthy_symbols", "degraded_symbols", "active_symbols",
                    "tracked_symbols", "source_okx_active", "source_binance_active", "source_bybit_active", "status")),
            Map.entry("ads_arbitrage_alerts", List.of(
                    "symbol", "detected_at", "high_exchange", "high_price", "low_exchange", "low_price",
                    "spread", "spread_pct", "duration_ms", "exchange_count")),
            Map.entry("dwd_trade_norm", List.of("ingest_time", "event_id", "trade_id")),
            Map.entry("ads_dq_diagnosis", List.of("cause", "confidence", "suggested_action", "execution_path", "degraded_reason")),
            Map.entry("cog_ops_diagnosis_records", List.of("cpu_usage", "memory_usage", "jvm_heap_usage", "runtime_evidence")),
            Map.entry("cog_narrative_reports", List.of("report_id", "tenant_id", "user_id", "tenant_admin",
                    "report_type", "window_start", "window_end", "alert_count", "truncated", "aggregation_mode",
                    "title", "content", "summary", "severity_distribution", "generated_at")),
            Map.entry("ads_signal_outcome_eval_1m", List.of(
                    "max_adverse_excursion_bps", "model_version", "feature_version", "decision_id", "decided_at", "evaluation_ts")));

    private static final Set<String> APPEND_ONLY_TABLES = Set.of(
            "dws_kline_5m", "dws_kline_15m", "dws_kline_1h", MarketDataTables.FEATURE_FACTS,
            MarketDataTables.FEATURE_PUBLICATIONS, MarketDataTables.SOURCE_BINDING, "ads_model_decision_publication", "cog_narrative_reports");

    private final JdbcTemplate jdbc;
    private final List<Resource> sharedSchemas;

    @Autowired
    public ClickHouseSchemaInitializer(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate jdbc) {
        this(jdbc, new ClassPathResource(SHARED_SCHEMA_RESOURCE_PATH),
                new ClassPathResource("db/clickhouse/schema-02-ops-diagnosis.sql"),
                new ClassPathResource("db/clickhouse/schema-03-narrative-reports.sql"),
                new ClassPathResource("db/clickhouse/schema-v202611110002-model-decision-lineage.sql"),
                new ClassPathResource("db/clickhouse/schema-v202612010001-market-data-revisions.sql"),
                new ClassPathResource("db/clickhouse/schema-v202612050001-model-decision-publication.sql"));
    }

    ClickHouseSchemaInitializer(JdbcTemplate jdbc, Resource... sharedSchemas) {
        this.jdbc = jdbc;
        this.sharedSchemas = List.of(sharedSchemas);
    }

    @PostConstruct
    public void validateSchema() {
        Map<String, Boolean> expectedObjects = expectedObjects();
        Map<String, String> engines = new HashMap<>();
        Map<String, String> sortingKeys = new HashMap<>();
        Map<String, String> sourceVersionColumns = new HashMap<>();
        jdbc.query("SELECT name, engine, sorting_key, if(name IN ('dws_kline_1m', 'kline_data'), "
                + "extract(engine_full, '^.*?ReplacingMergeTree[(][^)]*?([A-Za-z_][A-Za-z0-9_]*)[)]'), '') AS source_version_column "
                + "FROM system.tables WHERE database = currentDatabase()", rs -> {
            engines.put(rs.getString("name"), rs.getString("engine"));
            sortingKeys.put(rs.getString("name"), rs.getString("sorting_key"));
            sourceVersionColumns.put(rs.getString("name"), rs.getString("source_version_column"));
        });
        Map<String, Set<String>> columns = new HashMap<>();
        Map<String, Map<String, String>> columnTypes = new HashMap<>();
        jdbc.query("SELECT table, name, type FROM system.columns WHERE database = currentDatabase()", rs -> {
            columns.computeIfAbsent(rs.getString("table"), ignored -> new HashSet<>()).add(rs.getString("name"));
            columnTypes.computeIfAbsent(rs.getString("table"), ignored -> new HashMap<>())
                    .put(rs.getString("name"), rs.getString("type"));
        });
        List<String> problems = new ArrayList<>();
        if (expectedObjects.containsKey("cog_narrative_reports")) {
            checkTypes("cog_narrative_reports", Map.of("tenant_id", "UInt64", "user_id", "UInt64",
                    "tenant_admin", "UInt8", "window_start", "DateTime64(3, 'UTC')",
                    "window_end", "DateTime64(3, 'UTC')", "generated_at", "DateTime64(3, 'UTC')",
                    "alert_count", "UInt32", "truncated", "UInt8"), columnTypes, problems);
        }
        if (expectedObjects.containsKey("cog_ops_diagnosis_records")) {
            checkTypes("cog_ops_diagnosis_records", Map.of("cpu_usage", "Nullable(Float32)",
                    "memory_usage", "Nullable(Float32)", "jvm_heap_usage", "Nullable(Float32)"), columnTypes, problems);
        }
        if (expectedObjects.containsKey("ads_dq_diagnosis")) {
            checkTypes("ads_dq_diagnosis", Map.of("confidence", "Nullable(Float32)",
                    "suggested_action", "Nullable(String)"), columnTypes, problems);
            String causeType = columnTypes.getOrDefault("ads_dq_diagnosis", Map.of()).get("cause");
            if (causeType == null || !causeType.startsWith("Nullable(Enum8(")) {
                problems.add("ads_dq_diagnosis.cause requires Nullable(Enum8)");
            }
        }

        expectedObjects.forEach((name, isView) -> {
            String engine = engines.get(name);
            if (engine == null) {
                problems.add(name + " missing");
            } else if (isView != "View".equals(engine)) {
                problems.add(name + " unexpected engine " + engine);
            } else if (REQUIRED_TABLE_COLUMNS.containsKey(name)) {
                String requiredEngine = APPEND_ONLY_TABLES.contains(name) ? "MergeTree" : "ReplacingMergeTree";
                if (!engine.equals(requiredEngine) && !engine.equals("Replicated" + requiredEngine)) {
                    problems.add(name + " requires " + requiredEngine + ", found " + engine);
                }
                checkColumns(name, REQUIRED_TABLE_COLUMNS.get(name), columns, problems);
            }
        });
        for (String table : MarketDataTables.canonicalKlineTables()) {
            if (expectedObjects.containsKey(table)) {
                checkTypes(table, Map.of("source_times", "Array(Int64)", "source_revisions", "Array(UInt64)",
                        "version", "UInt64"), columnTypes, problems);
            }
        }
        if (expectedObjects.containsKey(MarketDataTables.FEATURE_FACTS)) {
            checkTypes(MarketDataTables.FEATURE_FACTS, Map.of("source_revisions", "Array(UInt64)",
                    "fact_id", "FixedString(64)", "closed_at", "DateTime64(3, 'UTC')",
                    "available_at", "DateTime64(3, 'UTC')", "updated_at", "DateTime64(3, 'UTC')"), columnTypes, problems);
        }
        if (expectedObjects.containsKey(MarketDataTables.FEATURE_PUBLICATIONS)) {
            checkTypes(MarketDataTables.FEATURE_PUBLICATIONS, Map.of("fact_id", "FixedString(64)",
                    "acknowledged_at", "DateTime64(3, 'UTC')"), columnTypes, problems);
        }
        if (expectedObjects.containsKey("ads_model_decision_publication")) {
            checkTypes("ads_model_decision_publication", Map.of("std_symbol", "String", "decision_id", "String",
                    "decision_ts", "DateTime", "acknowledged_at", "DateTime64(6, 'UTC')"), columnTypes, problems);
            checkTypes("ads_model_signal_1m", Map.of("publication_required", "UInt8"), columnTypes, problems);
        }
        for (String table : List.of("dws_kline_1m", MarketDataTables.LEGACY_KLINES)) {
            if (expectedObjects.containsKey(table) && !"version".equals(sourceVersionColumns.get(table))) {
                problems.add(table + " requires version as the replacement column");
            }
        }
        if (expectedObjects.containsKey("cog_kpi_event")) {
            checkColumns("cog_kpi_event", List.of("event_origin"), columns, problems);
        }
        for (String object : List.of("cog_kpi_event", "cog_feedback_log", "ads_decision_trace_event",
                "ads_decision_quality_fact", "ads_decision_quality_horizon_fact",
                "ads_paper_trading_fixed_horizon_outcome_1m")) {
            if (expectedObjects.containsKey(object)) {
                checkTypes(object, Map.of("tenant_id", "UInt64"), columnTypes, problems);
            }
        }
        if (engines.containsKey("ads_signal_outcome_eval_1m")) {
            String key = sortingKeys.get("ads_signal_outcome_eval_1m");
            if (key == null || !key.replaceAll("\\s+", "").equals(
                    "std_symbol,timeframe,model_name,signal_ts,horizon_minutes,model_version,feature_version,decision_id")) {
                problems.add("ads_signal_outcome_eval_1m requires a version-aware sorting key");
            }
        }
        if (engines.containsKey("ads_model_signal_1m")) {
            String key = sortingKeys.get("ads_model_signal_1m");
            if (key == null || !key.replaceAll("\\s+", "").equals(
                    "std_symbol,timeframe,ts,model_name,model_version,feature_version,decision_id")) {
                problems.add("ads_model_signal_1m requires a decision-aware sorting key");
            }
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException("ClickHouse schema is incompatible. Apply deployment migrations first. "
                    + String.join("; ", problems));
        }
        log.info("ClickHouse schema validated: objects={}", expectedObjects.size());
    }

    private static void checkColumns(String name, List<String> required, Map<String, Set<String>> columns,
            List<String> problems) {
        Set<String> existing = columns.getOrDefault(name, Set.of());
        List<String> missing = required.stream().filter(column -> !existing.contains(column)).toList();
        if (!missing.isEmpty()) {
            problems.add(name + " missing columns " + missing);
        }
    }

    private static void checkTypes(String table, Map<String, String> required,
            Map<String, Map<String, String>> existing, List<String> problems) {
        required.forEach((column, type) -> {
            if (!type.equals(existing.getOrDefault(table, Map.of()).get(column))) {
                problems.add(table + "." + column + " requires " + type);
            }
        });
    }

    Map<String, Boolean> expectedObjects() {
        Map<String, Boolean> objects = new LinkedHashMap<>();
        for (Resource sharedSchema : sharedSchemas) {
            try {
                String sql = sharedSchema.getContentAsString(StandardCharsets.UTF_8);
                DECLARATION.matcher(sql).results()
                        .forEach(match -> objects.put(match.group(2), "OR REPLACE VIEW".equals(match.group(1))));
            } catch (IOException ex) {
                throw new IllegalStateException("Cannot read shared ClickHouse schema: " + sharedSchema.getDescription(), ex);
            }
        }
        if (objects.isEmpty()) {
            throw new IllegalStateException("No objects found in shared ClickHouse schema");
        }
        return objects;
    }
}
