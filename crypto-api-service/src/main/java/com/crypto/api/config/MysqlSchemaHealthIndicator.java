package com.crypto.api.config;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * MySQL 迁移版本与关键 fencing 结构的 readiness 门禁。
 */
@Component("mysqlSchema")
public final class MysqlSchemaHealthIndicator implements HealthIndicator {

    /** API 需要的最低迁移版本：20261104 新增 backtest_jobs。 */
    static final long MINIMUM_COMPATIBLE_VERSION = 20261104L;
    static final long MINIMUM_COMPATIBLE_MINOR = 0L;
    private static final Pattern VERSION_PATTERN = Pattern.compile("([0-9]+)(?:\\.([0-9]+))?");
    private static final Pattern MYSQL_DEFINER_PATTERN = Pattern.compile(
            "([A-Za-z0-9_]{1,32})@([A-Za-z0-9_.:%-]{1,255})");

    private static final String LATEST_SUCCESSFUL_VERSION_SQL = """
            SELECT version
            FROM flyway_schema_history
            WHERE success = 1 AND version IS NOT NULL
            ORDER BY installed_rank DESC
            LIMIT 1
            """;

    private static final String SCHEMA_CONTRACT_SQL = """
            SELECT
              EXISTS (
                SELECT 1 FROM information_schema.TABLES
                WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'alert_ingestion_receipts'
              ) AS alert_receipt_ready,
              EXISTS (
                SELECT 1 FROM information_schema.STATISTICS
                WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'backtest_jobs'
                  AND INDEX_NAME = 'uk_backtest_job_id' AND NON_UNIQUE = 0
              ) AS backtest_jobs_ready,
              3 = (
                SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'alert_notification_deliveries'
                  AND COLUMN_NAME IN ('attempt_count', 'next_attempt_at', 'claim_token')
              ) AS alert_outbox_ready,
              3 = (
                SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'lifecycle_job_runs'
                  AND COLUMN_NAME IN ('claim_token', 'lease_until', 'attempt_count')
              ) AS lifecycle_claim_ready,
              EXISTS (
                SELECT 1 FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'alert_records'
                  AND COLUMN_NAME = 'current_price' AND IS_NULLABLE = 'YES'
              ) AS alert_optional_price_ready,
              NOT EXISTS (
                SELECT 1 FROM flyway_schema_history WHERE success = 0
              ) AS history_clean,
              EXISTS (
                SELECT 1 FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'model_training_runs'
                  AND COLUMN_NAME = 'lifecycle_deadline_at'
                  AND COLUMN_TYPE = 'datetime(3)'
                  AND IS_NULLABLE = 'NO'
              ) AS lifecycle_deadline_ready,
              EXISTS (
                SELECT 1 FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'model_training_runs'
                  AND COLUMN_NAME = 'running_slot'
                  AND DATA_TYPE = 'tinyint'
                  AND IS_NULLABLE = 'YES'
                  AND EXTRA LIKE '%STORED GENERATED%'
                  AND LOWER(GENERATION_EXPRESSION)
                      LIKE '%upper%status%running%then%1%else%null%'
              ) AS running_slot_ready,
              1 = (
                SELECT COUNT(*) FROM information_schema.STATISTICS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'model_training_runs'
                  AND INDEX_NAME = 'uk_model_training_running_slot'
                  AND NON_UNIQUE = 0
                  AND SEQ_IN_INDEX = 1
                  AND COLUMN_NAME = 'running_slot'
                  AND SUB_PART IS NULL
                  AND COLLATION = 'A'
              ) AND 1 = (
                SELECT COUNT(*) FROM information_schema.STATISTICS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'model_training_runs'
                  AND INDEX_NAME = 'uk_model_training_running_slot'
              ) AS training_lease_index_ready,
              3 = (
                SELECT COUNT(*) FROM information_schema.STATISTICS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'paper_trading_position'
                  AND INDEX_NAME = 'uk_paper_source_owner_run'
                  AND NON_UNIQUE = 0
                  AND INDEX_TYPE = 'BTREE'
                  AND SUB_PART IS NULL
                  AND COLLATION = 'A'
                  AND (
                    (SEQ_IN_INDEX = 1 AND COLUMN_NAME = 'tenant_id')
                    OR (SEQ_IN_INDEX = 2 AND COLUMN_NAME = 'source_owner_key')
                    OR (SEQ_IN_INDEX = 3 AND COLUMN_NAME = 'source_backtest_run_id')
                  )
              ) AND 3 = (
                SELECT COUNT(*) FROM information_schema.STATISTICS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'paper_trading_position'
                  AND INDEX_NAME = 'uk_paper_source_owner_run'
              ) AS paper_provenance_index_ready,
              EXISTS (
                SELECT 1 FROM information_schema.TABLES
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'model_shadow_comparisons'
                  AND TABLE_TYPE = 'BASE TABLE'
              ) AS shadow_audit_ready,
              1 = (
                SELECT COUNT(*) FROM information_schema.VIEWS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'v_unread_alerts_summary'
                  AND SECURITY_TYPE = 'DEFINER'
                  AND BINARY DEFINER = BINARY ?
              ) AS alert_view_ownership_ready,
              2 = (
                SELECT COUNT(*) FROM information_schema.ROUTINES
                WHERE ROUTINE_SCHEMA = DATABASE()
                  AND ROUTINE_NAME IN ('sp_cleanup_old_alerts', 'sp_cleanup_storage_data')
                  AND ROUTINE_TYPE = 'PROCEDURE'
                  AND SECURITY_TYPE = 'DEFINER'
                  AND BINARY DEFINER = BINARY ?
              ) AS cleanup_routine_ownership_ready,
              1 = (
                SELECT COUNT(DISTINCT object_owner)
                FROM (
                  SELECT DEFINER AS object_owner
                  FROM information_schema.VIEWS
                  WHERE TABLE_SCHEMA = DATABASE()
                    AND TABLE_NAME = 'v_unread_alerts_summary'
                  UNION ALL
                  SELECT DEFINER AS object_owner
                  FROM information_schema.ROUTINES
                  WHERE ROUTINE_SCHEMA = DATABASE()
                    AND ROUTINE_NAME IN ('sp_cleanup_old_alerts', 'sp_cleanup_storage_data')
                ) schema_object_owners
                WHERE BINARY object_owner = BINARY ?
              ) AS schema_object_common_owner_ready
            """;

    private final JdbcTemplate jdbcTemplate;
    private final String expectedObjectDefiner;

    public MysqlSchemaHealthIndicator(
            @Qualifier("mysqlJdbcTemplate") JdbcTemplate jdbcTemplate,
            @Value("${crypto.mysql.schema.expected-migration-definer:crypto_migrator@%}")
                    String expectedMigrationDefiner) {
        this.jdbcTemplate = jdbcTemplate;
        Matcher definerMatcher = expectedMigrationDefiner == null
                ? null
                : MYSQL_DEFINER_PATTERN.matcher(expectedMigrationDefiner);
        if (definerMatcher == null
                || !definerMatcher.matches()
                || "root".equalsIgnoreCase(definerMatcher.group(1))
                || "crypto_app".equalsIgnoreCase(definerMatcher.group(1))) {
            throw new IllegalArgumentException(
                    "crypto.mysql.schema.expected-migration-definer must be a valid dedicated MySQL definer");
        }
        this.expectedObjectDefiner = expectedMigrationDefiner;
    }

    @Override
    public Health health() {
        try {
            String latestVersion = jdbcTemplate.queryForObject(
                    LATEST_SUCCESSFUL_VERSION_SQL,
                    String.class);
            if (!isCompatibleVersion(latestVersion)) {
                return Health.down()
                        .withDetail("reason", "incompatible_migration_version")
                        .withDetail("latestSuccessfulVersion", String.valueOf(latestVersion))
                        .build();
            }

            Map<String, Object> contract = jdbcTemplate.queryForMap(
                    SCHEMA_CONTRACT_SQL,
                    expectedObjectDefiner,
                    expectedObjectDefiner,
                    expectedObjectDefiner);
            if (contract.values().stream().anyMatch(value -> !isTrue(value))) {
                return Health.down()
                        .withDetail("reason", "schema_contract_mismatch")
                        .withDetail("latestSuccessfulVersion", latestVersion)
                        .withDetails(contract)
                        .build();
            }

            return Health.up()
                    .withDetail("latestSuccessfulVersion", latestVersion)
                    .withDetail("contract", "20261104-backtest-jobs")
                    .build();
        } catch (RuntimeException ex) {
            return Health.down()
                    .withDetail("reason", "schema_history_unavailable")
                    .withDetail("errorType", ex.getClass().getSimpleName())
                    .build();
        }
    }

    private boolean isCompatibleVersion(String version) {
        if (version == null) {
            return false;
        }
        Matcher matcher = VERSION_PATTERN.matcher(version);
        if (!matcher.matches()) {
            return false;
        }
        try {
            long major = Long.parseLong(matcher.group(1));
            long minor = matcher.group(2) == null ? 0L : Long.parseLong(matcher.group(2));
            return major > MINIMUM_COMPATIBLE_VERSION
                    || (major == MINIMUM_COMPATIBLE_VERSION && minor >= MINIMUM_COMPATIBLE_MINOR);
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private boolean isTrue(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        return value instanceof Number number && number.intValue() == 1;
    }
}
