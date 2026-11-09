package com.crypto.api.service;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * ClickHouse schema bootstrap for existing volumes.
 * Ensures required ODS/DWD/DWS/ADS tables exist when API starts.
 */
@Slf4j
@Service
public class ClickHouseSchemaInitializer {

    static final String SHARED_SCHEMA_RESOURCE_PATH = "db/clickhouse/schema-00-layered.sql";

    private static final List<CanonicalTableMigration> CANONICAL_TABLE_MIGRATIONS = List.of(
            klineMigration("dws_kline_1m"),
            klineMigration("dws_kline_5m"),
            klineMigration("dws_kline_15m"),
            klineMigration("dws_kline_1h"),
            new CanonicalTableMigration(
                    "ads_feature_snapshot_1m",
                    List.of("std_symbol", "timeframe", "ts", "rsi", "macd", "vol", "macd_ratio",
                            "realized_volatility_20", "trend",
                            "feature_version", "source_window_start", "source_window_end",
                            "lookback_bars", "feature_set_hash", "closed_at", "available_at",
                            "feature_spec_digest", "updated_at"),
                    List.of("std_symbol", "ts", "rsi", "macd", "vol", "macd_ratio",
                            "realized_volatility_20", "trend")),
            new CanonicalTableMigration(
                    "ads_model_signal_1m",
                    List.of("std_symbol", "timeframe", "ts", "model_name", "signal", "score",
                            "model_version", "feature_version", "feature_ts", "training_window", "updated_at"),
                    List.of("std_symbol", "ts", "model_name", "signal", "score")),
            new CanonicalTableMigration(
                    "ads_dq_event_quarantine",
                    List.of("exchange", "source_symbol", "std_symbol", "event_time", "quarantined_at",
                            "trade_id", "side", "price", "qty", "quote_qty", "latency_ms", "dq_score",
                            "reason_code", "reason_detail", "stage", "raw_event_json"),
                    List.of("exchange", "source_symbol", "std_symbol", "event_time", "quarantined_at",
                            "trade_id", "side", "price", "qty", "quote_qty", "latency_ms", "dq_score",
                            "reason_code", "reason_detail", "stage", "raw_event_json")),
            new CanonicalTableMigration(
                    "ads_dq_metrics_1m",
                    List.of("ts", "avg_score", "missing_rate", "outlier_rate", "coverage", "total_events", "outliers"),
                    List.of("ts", "avg_score", "missing_rate", "outlier_rate", "coverage", "total_events", "outliers")),
            new CanonicalTableMigration(
                    "ads_source_health_1m",
                    List.of("ts", "global_coverage", "healthy_symbols", "degraded_symbols", "active_symbols",
                            "tracked_symbols", "source_okx_active", "source_binance_active", "source_bybit_active", "status"),
                    List.of("ts", "global_coverage", "healthy_symbols", "degraded_symbols", "active_symbols",
                            "tracked_symbols", "source_okx_active", "source_binance_active", "source_bybit_active", "status")),
            new CanonicalTableMigration(
                    "ads_arbitrage_alerts",
                    List.of("symbol", "detected_at", "high_exchange", "high_price", "low_exchange", "low_price",
                            "spread", "spread_pct", "duration_ms", "exchange_count"),
                    List.of("symbol", "detected_at", "high_exchange", "high_price", "low_exchange", "low_price",
                            "spread", "spread_pct", "duration_ms", "exchange_count"))
    );

    private final JdbcTemplate clickHouseJdbcTemplate;
    private final Resource sharedSchemaResource;

    @Autowired
    public ClickHouseSchemaInitializer(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this(clickHouseJdbcTemplate, new ClassPathResource(SHARED_SCHEMA_RESOURCE_PATH));
    }

    ClickHouseSchemaInitializer(JdbcTemplate clickHouseJdbcTemplate, Resource sharedSchemaResource) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.sharedSchemaResource = sharedSchemaResource;
    }

    @PostConstruct
    @SuppressWarnings("null")
    public void ensureTables() {
        List<String> ddls = loadBootstrapStatements();
        Map<String, String> canonicalCreateStatements = canonicalCreateStatements(ddls);

        int successCount = 0;
        for (String ddl : ddls) {
            try {
                clickHouseJdbcTemplate.execute(ddl); // NOSONAR ddl is non-null from List
                successCount++;
            } catch (RuntimeException ex) {
                // C-12：DDL 失败即启动失败，不再记 warn 后带着缺失的表或视图继续运行
                throw new IllegalStateException("ClickHouse schema statement failed: "
                        + ddl.substring(0, Math.min(ddl.length(), 120)).replaceAll("\\s+", " "), ex);
            }
        }
        int migrationCount = applyCanonicalMigrations(canonicalCreateStatements);
        log.info("ClickHouse schema initializer finished from {}: {}/{} statements applied",
                sharedSchemaResource.getDescription(),
                successCount,
                ddls.size());
        if (migrationCount > 0) {
            log.info("ClickHouse schema initializer migrated {} legacy tables to canonical idempotent schemas",
                    migrationCount);
        }
    }

    List<String> loadBootstrapStatements() {
        String sqlContent = readSharedSchemaSql();
        return parseStatements(sqlContent).stream()
                .filter(statement -> !shouldSkipBootstrapStatement(statement))
                .toList();
    }

    private String readSharedSchemaSql() {
        if (!sharedSchemaResource.exists()) {
            throw new IllegalStateException("Missing shared ClickHouse schema resource: " + SHARED_SCHEMA_RESOURCE_PATH);
        }
        try (var inputStream = sharedSchemaResource.getInputStream()) {
            return new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to read shared ClickHouse schema resource: "
                    + sharedSchemaResource.getDescription(), ex);
        }
    }

    static List<String> parseStatements(String sqlContent) {
        String sanitizedSql = Arrays.stream(sqlContent.split("\\R"))
                .filter(line -> !line.stripLeading().startsWith("--"))
                .collect(Collectors.joining("\n"));
        return Arrays.stream(sanitizedSql.split(";"))
                .map(String::trim)
                .filter(StringUtils::hasText)
                .toList();
    }

    private boolean shouldSkipBootstrapStatement(String statement) {
        String normalized = statement.stripLeading().toUpperCase(Locale.ROOT);
        return normalized.startsWith("CREATE DATABASE")
                || normalized.startsWith("USE ");
    }

    private int applyCanonicalMigrations(Map<String, String> canonicalCreateStatements) {
        int migrated = 0;
        for (CanonicalTableMigration migration : CANONICAL_TABLE_MIGRATIONS) {
            String canonicalCreate = canonicalCreateStatements.get(migration.tableName());
            if (!StringUtils.hasText(canonicalCreate)) {
                continue;
            }
            TableShape shape = queryTableShape(migration.tableName());
            if (shape.tableMissing()) {
                continue;
            }
            if (shape.isCanonical(migration.requiredColumns())) {
                continue;
            }
            try {
                migrateTableToCanonicalShape(migration, shape, canonicalCreate);
                migrated++;
            } catch (RuntimeException ex) {
                // C-12：迁移失败时表仍是旧形状，代码按规范形状读写；启动失败而不是带着旧表继续
                throw new IllegalStateException("ClickHouse canonical migration failed: table=" + migration.tableName(), ex);
            }
        }
        return migrated;
    }

    private void migrateTableToCanonicalShape(
            CanonicalTableMigration migration,
            TableShape currentShape,
            String canonicalCreateStatement
    ) {
        String suffix = String.valueOf(System.currentTimeMillis());
        String tempTable = migration.tableName() + "__canonical_" + suffix;
        String legacyTable = migration.tableName() + "__legacy_" + suffix;
        String tempCreateStatement = canonicalCreateStatement.replaceFirst(
                "(?i)CREATE\\s+TABLE\\s+IF\\s+NOT\\s+EXISTS\\s+" + migration.tableName(),
                "CREATE TABLE " + tempTable);

        List<String> copyColumns = migration.copyColumns().stream()
                .filter(currentShape.columns()::contains)
                .toList();

        clickHouseJdbcTemplate.execute("DROP TABLE IF EXISTS " + quoteIdentifier(tempTable));
        clickHouseJdbcTemplate.execute(tempCreateStatement);
        if (!copyColumns.isEmpty()) {
            String columns = copyColumns.stream()
                    .map(ClickHouseSchemaInitializer::quoteIdentifier)
                    .collect(Collectors.joining(", "));
            clickHouseJdbcTemplate.execute("INSERT INTO " + quoteIdentifier(tempTable)
                    + " (" + columns + ") SELECT " + columns + " FROM " + quoteIdentifier(migration.tableName()));
        }
        clickHouseJdbcTemplate.execute("RENAME TABLE "
                + quoteIdentifier(migration.tableName()) + " TO " + quoteIdentifier(legacyTable) + ", "
                + quoteIdentifier(tempTable) + " TO " + quoteIdentifier(migration.tableName()));
        log.info("ClickHouse table migrated to canonical schema: table={}, previousEngine={}, legacyTable={}",
                migration.tableName(), currentShape.engine(), legacyTable);
    }

    private TableShape queryTableShape(String tableName) {
        String engine;
        try {
            engine = clickHouseJdbcTemplate.queryForObject(
                    "SELECT engine FROM system.tables WHERE database = currentDatabase() AND name = ?",
                    String.class,
                    tableName);
        } catch (org.springframework.dao.EmptyResultDataAccessException absent) {
            // 只有「查询成功但没有这张表」才是不存在；读不到 system.tables 上抛（C-12）
            return TableShape.absent();
        }
        if (!StringUtils.hasText(engine)) {
            return TableShape.absent();
        }

        List<String> columns = clickHouseJdbcTemplate.queryForList(
                "SELECT name FROM system.columns WHERE database = currentDatabase() AND table = ? ORDER BY position",
                String.class,
                tableName);
        return new TableShape(engine, columns, false);
    }

    private static Map<String, String> canonicalCreateStatements(List<String> statements) {
        Map<String, String> result = new LinkedHashMap<>();
        for (String statement : statements) {
            String normalized = statement.stripLeading().toUpperCase(Locale.ROOT);
            if (!normalized.startsWith("CREATE TABLE IF NOT EXISTS ")) {
                continue;
            }
            String tableName = statement.stripLeading()
                    .replaceFirst("(?is)^CREATE\\s+TABLE\\s+IF\\s+NOT\\s+EXISTS\\s+([A-Za-z0-9_]+).*", "$1");
            if (StringUtils.hasText(tableName) && !tableName.equals(statement.stripLeading())) {
                result.put(tableName, statement);
            }
        }
        return result;
    }

    /** 表/列标识符白名单 + 长度上限，杜绝拼 DDL 时的注入面。 */
    private static String quoteIdentifier(String identifier) {
        if (identifier == null || identifier.isBlank() || identifier.length() > 96
                || !identifier.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            throw new IllegalArgumentException("Unsafe ClickHouse identifier: " + identifier);
        }
        return "`" + identifier + "`";
    }

    private static CanonicalTableMigration klineMigration(String tableName) {
        return new CanonicalTableMigration(
                tableName,
                List.of("std_symbol", "open_time", "close_time", "open", "high", "low",
                        "close", "volume", "quote_volume", "trades", "updated_at"),
                List.of("std_symbol", "open_time", "close_time", "open", "high", "low",
                        "close", "volume", "quote_volume", "trades"));
    }

    private record CanonicalTableMigration(
            String tableName,
            List<String> requiredColumns,
            List<String> copyColumns
    ) {}

    private record TableShape(String engine, List<String> columns, boolean tableMissing) {

        static TableShape absent() {
            return new TableShape("", List.of(), true);
        }

        boolean isCanonical(List<String> requiredColumns) {
            return engine.toLowerCase(Locale.ROOT).contains("replacingmergetree")
                    && columns.containsAll(requiredColumns);
        }
    }
}
