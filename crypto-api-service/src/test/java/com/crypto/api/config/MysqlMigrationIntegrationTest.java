package com.crypto.api.config;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("integration")
@SuppressWarnings("resource")
class MysqlMigrationIntegrationTest {

    private static final String ROOT_PASSWORD = "migration-test-root-password";
    private static final String MIGRATION_USER = "migration_runner";
    private static final String MIGRATION_PASSWORD = "migration-test-ddl-password";
    private static final Path MIGRATIONS = Path.of("..", "docker", "mysql", "migrations")
            .toAbsolutePath().normalize();
    private static final Path RELEASED_LEGACY_SCHEMA = Path.of(
            "src", "test", "resources", "db", "mysql", "legacy-20260807")
            .toAbsolutePath().normalize();

    @Test
    void cleanInstallShouldUseFrozenBaselineAndRejectVersionedTampering() throws Exception {
        try (GenericContainer<?> mysql = mysql()) {
            mysql.start();

            Flyway first = flyway(mysql, MIGRATIONS);
            Set<String> planned = pendingVersions(first);
            first.migrate();
            Map<String, MigrationRow> firstHistory = readHistory(mysql);

            assertEquals(planned, firstHistory.keySet());
            assertTrue(firstHistory.get("20260917").success());
            assertTrue(firstHistory.get("20261104").success());
            assertTrue(firstHistory.get("20261108").success());
            assertTrue(firstHistory.get("20261108.1").success());
            assertTrue(firstHistory.get("20261110").success());
            assertTrue(firstHistory.get("20261114").success());
            assertTrue(firstHistory.get("20261114.1").success());
            MigrationRow baseline = firstHistory.get("20260810.99");
            assertNotNull(baseline);
            assertEquals("B20260810_99__baseline_schema.sql", baseline.script());
            assertTrue(baseline.success());
            MigrationRow definerNormalization = firstHistory.get("20260811");
            assertNotNull(definerNormalization);
            assertEquals("V20260811__normalize_schema_object_definers.sql",
                    definerNormalization.script());
            assertTrue(definerNormalization.success());
            assertSchemaIsCurrent(mysql);

            first.migrate();
            assertEquals(firstHistory, readHistory(mysql));
            assertThrows(java.sql.SQLException.class, () -> {
                try (Connection connection = connection(mysql, MIGRATION_USER, MIGRATION_PASSWORD);
                        Statement statement = connection.createStatement()) {
                    statement.execute("CREATE USER 'forbidden_global_user'@'%'");
                }
            });

            Path tampered = Files.createTempDirectory("flyway-migration-tampered");
            try {
                copyMigrations(tampered);
                Files.writeString(
                        tampered.resolve("B20260810_99__baseline_schema.sql"),
                        "\n-- tampered in disposable integration test\n",
                        StandardCharsets.UTF_8,
                        java.nio.file.StandardOpenOption.APPEND);

                // Flyway 13.2 不校验已应用 baseline 本身；其冻结字节由根级 SHA-256 门禁负责。
                assertDoesNotThrow(flyway(mysql, tampered)::validate);
                Files.writeString(
                        tampered.resolve("V20260812__normalize_model_registry_identity.sql"),
                        "\n-- 篡改仅发生在独立临时目录\n",
                        StandardCharsets.UTF_8,
                        java.nio.file.StandardOpenOption.APPEND);
                assertThrows(FlywayException.class, flyway(mysql, tampered)::validate);
                assertEquals(firstHistory, readHistory(mysql));
            } finally {
                deleteTree(tampered);
            }
        }
    }

    @Test
    void releasedLegacySchemaShouldRequireExplicitBaselineAndMatchCleanInstall() throws Exception {
        try (GenericContainer<?> legacyMysql = mysql();
                GenericContainer<?> cleanMysql = mysql()) {
            legacyMysql.start();
            cleanMysql.start();
            createReleasedLegacySchema(legacyMysql);

            assertThrows(FlywayException.class, flyway(legacyMysql, MIGRATIONS)::migrate);
            assertFalse(tableExists(legacyMysql, "flyway_schema_history"));
            assertEquals(0, runAdoptionPreflight(legacyMysql));

            Flyway adopted = configuredFlyway(legacyMysql, MIGRATIONS)
                    .baselineVersion(MigrationVersion.fromVersion("20260807"))
                    .baselineDescription("verified released schema at 2a90ba1")
                    .load();
            adopted.baseline();
            // 真实旧库的 root-definer 不能由普通迁移主体删除，接管明确经过管理员边界。
            assertThrows(java.sql.SQLException.class, () -> {
                try (Connection connection = connection(legacyMysql, MIGRATION_USER, MIGRATION_PASSWORD);
                        Statement statement = connection.createStatement()) {
                    statement.execute("DROP PROCEDURE sp_cleanup_old_alerts");
                }
            });
            releaseLegacyDefiners(legacyMysql);
            execute(legacyMysql, """
                    INSERT INTO decision_journals (id, user_id, action_type, action_detail)
                    VALUES ('legacy-journal-scope', 42, 'SIGNAL_VERDICT', '{}')
                    """);
            Set<String> planned = pendingVersions(adopted);
            planned.add("20260807");
            adopted.migrate();
            flyway(cleanMysql, MIGRATIONS).migrate();

            Map<String, MigrationRow> history = readHistory(legacyMysql);
            assertEquals(planned, history.keySet());
            assertTrue(history.get("20260917").success());
            assertTrue(history.get("20261104").success());
            assertTrue(history.get("20261108").success());
            assertTrue(history.get("20261108.1").success());
            assertTrue(history.get("20261110").success());
            assertTrue(history.get("20261114").success());
            assertTrue(history.get("20261114.1").success());
            assertTrue(history.get("20260807").success());
            assertTrue(history.get("20260808").success());
            assertTrue(history.get("20260809").success());
            assertTrue(history.get("20260810").success());
            assertTrue(history.get("20260811").success());
            assertSchemaIsCurrent(legacyMysql);
            assertEquals(1, scalarLong(legacyMysql, """
                    SELECT COUNT(*) FROM decision_journals
                    WHERE id = 'legacy-journal-scope' AND user_id = 42 AND tenant_id IS NULL
                    """));
            execute(legacyMysql, "DELETE FROM decision_journals WHERE id = 'legacy-journal-scope'");
            assertEquals(readSchemaSignature(cleanMysql), readSchemaSignature(legacyMysql));
            assertEquals(readStableDataSignature(cleanMysql), readStableDataSignature(legacyMysql));
            assertEquals(1, runAdoptionPreflight(legacyMysql));
            assertEquals(0, scalarLong(legacyMysql, """
                    SELECT COUNT(*) FROM mysql.global_grants
                    WHERE USER = 'migration_runner' AND PRIV = 'SYSTEM_USER'
                    """));
        }
    }

    @Test
    void duplicateRunningRowsInInspectedPartialSchemaShouldFailClosed() throws Exception {
        try (GenericContainer<?> mysql = mysql()) {
            mysql.start();
            createReleasedLegacySchema(mysql);
            createPartialTrainingSchema(mysql, 2);

            Flyway adopted = configuredFlyway(mysql, MIGRATIONS)
                    .baselineVersion(MigrationVersion.fromVersion("20260807"))
                    .baselineDescription("inspected partial training schema")
                    .load();
            adopted.baseline();

            assertThrows(FlywayException.class, adopted::migrate);
            assertEquals(2, scalarLong(mysql,
                    "SELECT COUNT(*) FROM model_training_runs WHERE status = 'RUNNING'"));
            assertEquals(0, scalarLong(mysql, """
                    SELECT COUNT(*) FROM information_schema.columns
                    WHERE table_schema = 'crypto_analysis'
                      AND table_name = 'model_training_runs'
                      AND column_name = 'lifecycle_deadline_at'
                      AND is_nullable = 'NO'
                    """));
        }
    }

    @Test
    void sameNamedMalformedPaperIndexShouldFailClosed() throws Exception {
        try (GenericContainer<?> mysql = mysql()) {
            mysql.start();
            createReleasedLegacySchema(mysql);
            execute(mysql, """
                    ALTER TABLE paper_trading_position
                    ADD INDEX uk_paper_source_owner_run (tenant_id)
                    """);

            Flyway adopted = configuredFlyway(mysql, MIGRATIONS)
                    .baselineVersion(MigrationVersion.fromVersion("20260807"))
                    .baselineDescription("malformed paper index fixture")
                    .load();
            adopted.baseline();

            assertThrows(FlywayException.class, adopted::migrate);
            assertEquals(0, scalarLong(mysql, """
                    SELECT COUNT(*) FROM flyway_schema_history
                    WHERE version = '20260808' AND success = 1
                    """));
            assertEquals(1, scalarLong(mysql, """
                    SELECT COUNT(*) FROM information_schema.statistics
                    WHERE table_schema = 'crypto_analysis'
                      AND table_name = 'paper_trading_position'
                      AND index_name = 'uk_paper_source_owner_run'
                      AND non_unique = 1
                    """));
        }
    }

    @Test
    void cleanupProceduresShouldExposeStableSignaturesAndExecuteWithLeastPrivilege() throws Exception {
        try (GenericContainer<?> mysql = mysql()) {
            mysql.start();
            execute(mysql,
                    "CREATE USER 'cleanup_runner'@'%' IDENTIFIED BY 'cleanup-runner-password'");
            execute(mysql, """
                    GRANT EXECUTE ON crypto_analysis.*
                    TO 'cleanup_runner'@'%'
                    """);

            flyway(mysql, MIGRATIONS).migrate();

            assertEquals(List.of(
                    "sp_cleanup_old_alerts|1|IN|days|int",
                    "sp_cleanup_storage_data|1|IN|p_alert_days|int",
                    "sp_cleanup_storage_data|2|IN|p_audit_days|int",
                    "sp_cleanup_storage_data|3|IN|p_backtest_days|int"),
                    readRoutineParameters(mysql));
            insertCleanupFixtures(mysql, "first");

            try (Connection connection = connection(
                    mysql, "cleanup_runner", "cleanup-runner-password");
                    Statement statement = connection.createStatement()) {
                statement.execute("CALL sp_cleanup_old_alerts(30)");
            }
            assertEquals(0, scalarLong(mysql,
                    "SELECT COUNT(*) FROM alert_records WHERE alert_id = 'old-alert-first'"));
            assertEquals(1, scalarLong(mysql,
                    "SELECT COUNT(*) FROM alert_records WHERE alert_id = 'new-alert-first'"));

            insertCleanupFixtures(mysql, "second");
            try (Connection connection = connection(
                    mysql, "cleanup_runner", "cleanup-runner-password");
                    Statement statement = connection.createStatement()) {
                statement.execute("CALL sp_cleanup_storage_data(30, 30, 30)");
            }
            assertEquals(0, scalarLong(mysql, """
                    SELECT COUNT(*) FROM alert_records
                    WHERE alert_id = 'old-alert-second'
                    """));
            assertEquals(0, scalarLong(mysql, """
                    SELECT COUNT(*) FROM api_audit_logs
                    WHERE request_id = 'old-audit-second'
                    """));
            assertEquals(0, scalarLong(mysql, """
                    SELECT COUNT(*) FROM backtest_runs
                    WHERE run_id = 'old-backtest-second'
                    """));
            assertEquals(1, scalarLong(mysql, """
                    SELECT COUNT(*) FROM alert_records
                    WHERE alert_id = 'new-alert-second'
                    """));
            assertEquals(1, scalarLong(mysql, """
                    SELECT COUNT(*) FROM api_audit_logs
                    WHERE request_id = 'new-audit-second'
                    """));
            assertEquals(1, scalarLong(mysql, """
                    SELECT COUNT(*) FROM backtest_runs
                    WHERE run_id = 'new-backtest-second'
                    """));

            insertCleanupFixtures(mysql, "invalid");
            for (String invalidDays : List.of("NULL", "0", "-1")) {
                assertCleanupCallFails(mysql, "CALL sp_cleanup_old_alerts(" + invalidDays + ")");
            }
            assertCleanupCallFails(mysql, "CALL sp_cleanup_storage_data(NULL, 30, 30)");
            assertCleanupCallFails(mysql, "CALL sp_cleanup_storage_data(30, 0, 30)");
            assertCleanupCallFails(mysql, "CALL sp_cleanup_storage_data(30, 30, -1)");
            assertEquals(1, scalarLong(mysql, """
                    SELECT COUNT(*) FROM alert_records
                    WHERE alert_id = 'old-alert-invalid'
                    """));
            assertEquals(1, scalarLong(mysql, """
                    SELECT COUNT(*) FROM api_audit_logs
                    WHERE request_id = 'old-audit-invalid'
                    """));
            assertEquals(1, scalarLong(mysql, """
                    SELECT COUNT(*) FROM backtest_runs
                    WHERE run_id = 'old-backtest-invalid'
                    """));

            assertThrows(java.sql.SQLException.class, () -> {
                try (Connection connection = connection(
                        mysql, "cleanup_runner", "cleanup-runner-password");
                        Statement statement = connection.createStatement()) {
                    statement.executeUpdate("DELETE FROM alert_records");
                }
            });
        }
    }

    @Test
    void trainingLeaseSqlShouldUseDatabaseTimeAndFenceStaleOwners() throws Exception {
        try (GenericContainer<?> mysql = mysql()) {
            mysql.start();
            flyway(mysql, MIGRATIONS).migrate();
            String runId = "mapper-semantics-" + java.util.UUID.randomUUID().toString().replace("-", "");
            String firstToken = "a".repeat(32);
            executeAs(mysql, MIGRATION_USER, MIGRATION_PASSWORD, """
                    INSERT INTO model_training_runs (
                        run_id, operator, status, lease_token, heartbeat_at, lease_expires_at,
                        lifecycle_deadline_at, request_json, model_name, model_version,
                        created_at, updated_at
                    ) VALUES (
                        '%s', 'integration', 'RUNNING', '%s', NOW(3),
                        TIMESTAMPADD(MICROSECOND, 120000000, NOW(3)),
                        TIMESTAMPADD(MICROSECOND, 300000000, NOW(3)), '{}',
                        'dl-v1', 'dl-v1.real-1', NOW(3), NOW(3)
                    )
                    """.formatted(runId, firstToken));

            assertTrue(scalarLong(mysql, """
                    SELECT TIMESTAMPDIFF(MICROSECOND, NOW(3), lease_expires_at)
                    FROM model_training_runs WHERE run_id = '%s'
                    """.formatted(runId)) > 0L);
            assertEquals(0L, updateAs(mysql, MIGRATION_USER, MIGRATION_PASSWORD, """
                    UPDATE model_training_runs
                    SET lease_expires_at = TIMESTAMPADD(MICROSECOND, 120000000, NOW(3))
                    WHERE run_id = '%s' AND lease_token = 'stale-token'
                      AND status = 'RUNNING' AND lease_expires_at > NOW(3)
                      AND lifecycle_deadline_at > NOW(3)
                    """.formatted(runId)));
            assertEquals(1L, updateAs(mysql, MIGRATION_USER, MIGRATION_PASSWORD, """
                    UPDATE model_training_runs
                    SET heartbeat_at = NOW(3),
                        lease_expires_at = TIMESTAMPADD(MICROSECOND, 120000000, NOW(3))
                    WHERE run_id = '%s' AND lease_token = '%s'
                      AND status = 'RUNNING' AND lease_expires_at > NOW(3)
                      AND lifecycle_deadline_at > NOW(3)
                    """.formatted(runId, firstToken)));
            assertEquals(1L, updateAs(mysql, MIGRATION_USER, MIGRATION_PASSWORD, """
                    UPDATE model_training_runs
                    SET status = 'FAILED', failure_code = 'TRAINING_TIMEOUT',
                        failure_reason = 'integration terminal fence', completed_at = NOW(3),
                        updated_at = NOW(3), lease_token = NULL, lease_expires_at = NOW(3)
                    WHERE run_id = '%s' AND lease_token = '%s' AND status = 'RUNNING'
                    """.formatted(runId, firstToken)));
            assertEquals(0L, updateAs(mysql, MIGRATION_USER, MIGRATION_PASSWORD, """
                    UPDATE model_training_runs
                    SET heartbeat_at = NOW(3)
                    WHERE run_id = '%s' AND lease_token = '%s' AND status = 'RUNNING'
                    """.formatted(runId, firstToken)));
        }
    }

    @Test
    void concurrentMigratorsShouldSerializeWithoutDuplicateHistory() throws Exception {
        try (GenericContainer<?> mysql = mysql()) {
            mysql.start();
            CountDownLatch start = new CountDownLatch(1);

            CompletableFuture<Void> first = CompletableFuture.runAsync(() -> migrateAfter(start, mysql));
            CompletableFuture<Void> second = CompletableFuture.runAsync(() -> migrateAfter(start, mysql));
            start.countDown();

            CompletableFuture.allOf(first, second).get(3, TimeUnit.MINUTES);
            assertEquals(2, scalarLong(mysql, """
                    SELECT COUNT(*) FROM flyway_schema_history
                    WHERE version IN ('20260810.99', '20260811')
                      AND success = 1
                    """));
            assertSchemaIsCurrent(mysql);
        }
    }

    private void migrateAfter(CountDownLatch start, GenericContainer<?> mysql) {
        try {
            assertTrue(start.await(10, TimeUnit.SECONDS));
            flyway(mysql, MIGRATIONS).migrate();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("migration concurrency test interrupted", ex);
        }
    }

    private void assertCleanupCallFails(GenericContainer<?> mysql, String sql) {
        assertThrows(java.sql.SQLException.class, () -> {
            try (Connection connection = connection(
                    mysql, "cleanup_runner", "cleanup-runner-password");
                    Statement statement = connection.createStatement()) {
                statement.execute(sql);
            }
        });
    }

    private GenericContainer<?> mysql() {
        return new GenericContainer<>(
                "mysql:8.0.46@sha256:7dcddc01f13bab2f15cde676d44d01f61fc9f99fe7785e86196dfc07d358ae2b")
                .withEnv("MYSQL_ROOT_PASSWORD", ROOT_PASSWORD)
                .withEnv("MYSQL_ROOT_HOST", "%")
                .withEnv("MYSQL_DATABASE", "crypto_analysis")
                .withExposedPorts(3306);
    }

    private Flyway flyway(GenericContainer<?> mysql, Path locations) {
        return configuredFlyway(mysql, locations).load();
    }

    private org.flywaydb.core.api.configuration.FluentConfiguration configuredFlyway(
            GenericContainer<?> mysql,
            Path locations) {
        ensureMigrationPrincipal(mysql);
        return Flyway.configure()
                .dataSource(jdbcUrl(mysql), MIGRATION_USER, MIGRATION_PASSWORD)
                .locations("filesystem:" + locations)
                .validateMigrationNaming(true)
                .validateOnMigrate(true)
                .outOfOrder(false)
                .baselineOnMigrate(false)
                .cleanDisabled(true);
    }

    private void ensureMigrationPrincipal(GenericContainer<?> mysql) {
        synchronized (mysql) {
            try {
                execute(mysql, """
                        CREATE USER IF NOT EXISTS '%s'@'%%'
                        IDENTIFIED BY '%s'
                        """.formatted(MIGRATION_USER, MIGRATION_PASSWORD));
                execute(mysql, """
                        GRANT ALL PRIVILEGES ON crypto_analysis.*
                        TO '%s'@'%%'
                        """.formatted(MIGRATION_USER));
            } catch (Exception ex) {
                throw new IllegalStateException("failed to provision migration test principal", ex);
            }
        }
    }

    private Map<String, MigrationRow> readHistory(GenericContainer<?> mysql) throws Exception {
        Map<String, MigrationRow> history = new LinkedHashMap<>();
        try (Connection connection = connection(mysql);
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("""
                        SELECT version, script, checksum, success
                        FROM flyway_schema_history ORDER BY installed_rank
                        """)) {
            while (rows.next()) {
                history.put(rows.getString("version"), new MigrationRow(
                        rows.getString("script"),
                        rows.getObject("checksum", Integer.class),
                        rows.getBoolean("success")));
            }
        }
        return history;
    }

    private void createReleasedLegacySchema(GenericContainer<?> mysql) throws Exception {
        Flyway.configure()
                .dataSource(jdbcUrl(mysql), "root", ROOT_PASSWORD)
                .locations("filesystem:" + RELEASED_LEGACY_SCHEMA)
                .table("legacy_schema_history")
                .validateMigrationNaming(true)
                .baselineOnMigrate(false)
                .cleanDisabled(true)
                .load()
                .migrate();
        execute(mysql, "DROP TABLE legacy_schema_history");
    }

    private void releaseLegacyDefiners(GenericContainer<?> mysql) throws Exception {
        String script = Files.readString(Path.of("..", "docker", "mysql", "adoption", "release-legacy-definers.sql"));
        for (String statement : script.split(";")) {
            if (!statement.isBlank()) execute(mysql, statement);
        }
    }

    private int runAdoptionPreflight(GenericContainer<?> mysql) throws Exception {
        Path runner = Path.of("..", "deploy", "scripts", "java", "LegacyMysqlFlywayAdoption.java");
        var process = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "--class-path", System.getProperty("java.class.path"), runner.toString(), "--check");
        process.environment().putAll(Map.of(
                "FLYWAY_URL", jdbcUrl(mysql), "FLYWAY_USER", MIGRATION_USER,
                "FLYWAY_PASSWORD", MIGRATION_PASSWORD, "FLYWAY_MIGRATIONS", MIGRATIONS.toString(),
                "CRYPTO_LEGACY_MYSQL_BACKUP", RELEASED_LEGACY_SCHEMA.resolve("V20260807__released_schema.sql").toString(),
                "CRYPTO_LEGACY_MYSQL_ADOPTION", "verified-backup",
                "CRYPTO_LEGACY_MYSQL_BASELINE_VERSION", "20260807"));
        process.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        process.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process running = process.start();
        try {
            assertTrue(running.waitFor(60, TimeUnit.SECONDS), "接管前置检查必须在预算内结束");
            return running.exitValue();
        } finally {
            if (running.isAlive()) running.destroyForcibly();
        }
    }

    private void createPartialTrainingSchema(GenericContainer<?> mysql, int runningRows) throws Exception {
        execute(mysql, """
                CREATE TABLE model_training_runs (
                    id BIGINT PRIMARY KEY AUTO_INCREMENT,
                    run_id VARCHAR(64) NOT NULL,
                    operator VARCHAR(64) NOT NULL,
                    status VARCHAR(32) NOT NULL,
                    request_json JSON NOT NULL,
                    model_name VARCHAR(128) NOT NULL,
                    model_version VARCHAR(128) NOT NULL,
                    failure_code VARCHAR(64) NULL,
                    failure_reason VARCHAR(512) NULL,
                    created_at DATETIME(3) NOT NULL,
                    completed_at DATETIME(3) NULL,
                    updated_at DATETIME(3) NOT NULL,
                    UNIQUE KEY uk_model_training_run_id (run_id)
                ) ENGINE=InnoDB
                """);
        for (int index = 1; index <= runningRows; index++) {
            execute(mysql, """
                    INSERT INTO model_training_runs
                        (run_id, operator, status, request_json, model_name, model_version,
                         created_at, updated_at)
                    VALUES ('legacy-running-%d', 'legacy-operator', 'RUNNING', '{}',
                            'signal-model', 'legacy', NOW(3), NOW(3))
                    """.formatted(index));
        }
    }

    private List<String> readSchemaSignature(GenericContainer<?> mysql) throws Exception {
        List<String> signature = new ArrayList<>();
        collectRows(mysql, """
                SELECT TABLE_NAME, ENGINE, TABLE_COLLATION
                FROM information_schema.TABLES
                WHERE TABLE_SCHEMA = 'crypto_analysis'
                  AND TABLE_TYPE = 'BASE TABLE'
                  AND TABLE_NAME <> 'flyway_schema_history'
                ORDER BY TABLE_NAME
                """, signature);
        collectRows(mysql, """
                SELECT TABLE_NAME, DEFINER, CHECK_OPTION, IS_UPDATABLE, SECURITY_TYPE,
                       CHARACTER_SET_CLIENT, COLLATION_CONNECTION,
                       COALESCE(VIEW_DEFINITION, '')
                FROM information_schema.VIEWS
                WHERE TABLE_SCHEMA = 'crypto_analysis'
                ORDER BY TABLE_NAME
                """, signature);
        collectRows(mysql, """
                SELECT TABLE_NAME, COLUMN_NAME, ORDINAL_POSITION, COLUMN_TYPE, IS_NULLABLE,
                       COALESCE(COLUMN_DEFAULT, '<NULL>'), EXTRA,
                       COALESCE(GENERATION_EXPRESSION, '')
                FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = 'crypto_analysis'
                  AND TABLE_NAME <> 'flyway_schema_history'
                ORDER BY TABLE_NAME, ORDINAL_POSITION
                """, signature);
        collectRows(mysql, """
                SELECT TABLE_NAME, INDEX_NAME, NON_UNIQUE, SEQ_IN_INDEX, COLUMN_NAME,
                       COALESCE(SUB_PART, 0), COALESCE(COLLATION, ''), INDEX_TYPE
                FROM information_schema.STATISTICS
                WHERE TABLE_SCHEMA = 'crypto_analysis'
                  AND TABLE_NAME <> 'flyway_schema_history'
                ORDER BY TABLE_NAME, INDEX_NAME, SEQ_IN_INDEX
                """, signature);
        collectRows(mysql, """
                SELECT TABLE_NAME, CONSTRAINT_NAME, CONSTRAINT_TYPE, ENFORCED
                FROM information_schema.TABLE_CONSTRAINTS
                WHERE CONSTRAINT_SCHEMA = 'crypto_analysis'
                  AND TABLE_NAME <> 'flyway_schema_history'
                ORDER BY TABLE_NAME, CONSTRAINT_NAME
                """, signature);
        collectRows(mysql, """
                SELECT TABLE_NAME, CONSTRAINT_NAME, ORDINAL_POSITION,
                       COALESCE(POSITION_IN_UNIQUE_CONSTRAINT, 0), COLUMN_NAME,
                       COALESCE(REFERENCED_TABLE_SCHEMA, ''),
                       COALESCE(REFERENCED_TABLE_NAME, ''),
                       COALESCE(REFERENCED_COLUMN_NAME, '')
                FROM information_schema.KEY_COLUMN_USAGE
                WHERE CONSTRAINT_SCHEMA = 'crypto_analysis'
                  AND TABLE_NAME <> 'flyway_schema_history'
                ORDER BY TABLE_NAME, CONSTRAINT_NAME, ORDINAL_POSITION
                """, signature);
        collectRows(mysql, """
                SELECT CONSTRAINT_NAME, UNIQUE_CONSTRAINT_SCHEMA,
                       UNIQUE_CONSTRAINT_NAME, MATCH_OPTION, UPDATE_RULE,
                       DELETE_RULE, TABLE_NAME, REFERENCED_TABLE_NAME
                FROM information_schema.REFERENTIAL_CONSTRAINTS
                WHERE CONSTRAINT_SCHEMA = 'crypto_analysis'
                ORDER BY TABLE_NAME, CONSTRAINT_NAME
                """, signature);
        collectRows(mysql, """
                SELECT CONSTRAINT_NAME, CHECK_CLAUSE
                FROM information_schema.CHECK_CONSTRAINTS
                WHERE CONSTRAINT_SCHEMA = 'crypto_analysis'
                ORDER BY CONSTRAINT_NAME
                """, signature);
        collectRows(mysql, """
                SELECT TRIGGER_NAME, DEFINER, EVENT_MANIPULATION, EVENT_OBJECT_TABLE,
                       ACTION_ORDER, COALESCE(ACTION_CONDITION, ''), ACTION_STATEMENT,
                       ACTION_ORIENTATION, ACTION_TIMING, SQL_MODE
                FROM information_schema.TRIGGERS
                WHERE TRIGGER_SCHEMA = 'crypto_analysis'
                ORDER BY EVENT_OBJECT_TABLE, TRIGGER_NAME
                """, signature);
        collectRows(mysql, """
                SELECT EVENT_NAME, DEFINER, EVENT_TYPE,
                       COALESCE(CAST(EXECUTE_AT AS CHAR), ''),
                       COALESCE(INTERVAL_VALUE, ''), COALESCE(INTERVAL_FIELD, ''),
                       COALESCE(CAST(STARTS AS CHAR), ''), COALESCE(CAST(ENDS AS CHAR), ''),
                       STATUS, ON_COMPLETION, SQL_MODE, TIME_ZONE,
                       COALESCE(EVENT_DEFINITION, '')
                FROM information_schema.EVENTS
                WHERE EVENT_SCHEMA = 'crypto_analysis'
                ORDER BY EVENT_NAME
                """, signature);
        collectRows(mysql, """
                SELECT ROUTINE_NAME, DEFINER, ROUTINE_TYPE, DATA_TYPE, SECURITY_TYPE,
                       SQL_DATA_ACCESS, CHARACTER_SET_CLIENT, COLLATION_CONNECTION,
                       DATABASE_COLLATION, COALESCE(ROUTINE_DEFINITION, '')
                FROM information_schema.ROUTINES
                WHERE ROUTINE_SCHEMA = 'crypto_analysis'
                ORDER BY ROUTINE_NAME
                """, signature);
        collectRows(mysql, """
                SELECT SPECIFIC_NAME, ORDINAL_POSITION, PARAMETER_MODE,
                       COALESCE(PARAMETER_NAME, ''), DTD_IDENTIFIER
                FROM information_schema.PARAMETERS
                WHERE SPECIFIC_SCHEMA = 'crypto_analysis'
                ORDER BY SPECIFIC_NAME, ORDINAL_POSITION
                """, signature);
        return signature;
    }

    private List<String> readStableDataSignature(GenericContainer<?> mysql) throws Exception {
        List<String> signature = new ArrayList<>();
        List<String> tables = new ArrayList<>();
        try (Connection connection = connection(mysql);
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("""
                        SELECT TABLE_NAME
                        FROM information_schema.TABLES
                        WHERE TABLE_SCHEMA = 'crypto_analysis'
                          AND TABLE_TYPE = 'BASE TABLE'
                          AND TABLE_NAME <> 'flyway_schema_history'
                        ORDER BY TABLE_NAME
                        """)) {
            while (rows.next()) {
                tables.add(rows.getString(1));
            }
        }

        for (String table : tables) {
            List<String> columns = new ArrayList<>();
            try (Connection connection = connection(mysql);
                    var statement = connection.prepareStatement("""
                            SELECT COLUMN_NAME
                            FROM information_schema.COLUMNS
                            WHERE TABLE_SCHEMA = 'crypto_analysis'
                              AND TABLE_NAME = ?
                              AND DATA_TYPE NOT IN ('timestamp', 'datetime')
                              AND EXTRA NOT LIKE '%auto_increment%'
                            ORDER BY ORDINAL_POSITION
                            """)) {
                statement.setString(1, table);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        columns.add(rows.getString(1));
                    }
                }
            }
            if (columns.isEmpty()) {
                continue;
            }

            List<String> tableRows = new ArrayList<>();
            String projection = columns.stream()
                    .map(column -> "`" + column + "`")
                    .reduce((left, right) -> left + ", " + right)
                    .orElseThrow();
            collectRows(mysql, "SELECT " + projection + " FROM `" + table + "`", tableRows);
            tableRows.sort(String::compareTo);
            signature.add(table + "|" + String.join(",", columns) + "|" + tableRows);
        }
        return signature;
    }

    private List<String> readRoutineParameters(GenericContainer<?> mysql) throws Exception {
        List<String> signature = new ArrayList<>();
        collectRows(mysql, """
                SELECT SPECIFIC_NAME, ORDINAL_POSITION, PARAMETER_MODE,
                       PARAMETER_NAME, DTD_IDENTIFIER
                FROM information_schema.PARAMETERS
                WHERE SPECIFIC_SCHEMA = 'crypto_analysis'
                  AND SPECIFIC_NAME IN ('sp_cleanup_old_alerts', 'sp_cleanup_storage_data')
                ORDER BY SPECIFIC_NAME, ORDINAL_POSITION
                """, signature);
        return signature;
    }

    private void insertCleanupFixtures(GenericContainer<?> mysql, String suffix) throws Exception {
        execute(mysql, """
                INSERT INTO alert_records
                    (alert_id, alert_type, symbol, severity, trigger_time,
                     current_price, message, created_at)
                VALUES
                    ('old-alert-%1$s', 'PRICE', 'BTC-USDT', 'LOW', NOW(3),
                     1.0, 'old', NOW() - INTERVAL 40 DAY),
                    ('new-alert-%1$s', 'PRICE', 'BTC-USDT', 'LOW', NOW(3),
                     1.0, 'new', NOW())
                """.formatted(suffix));
        execute(mysql, """
                INSERT INTO api_audit_logs
                    (endpoint, method, request_id, created_at)
                VALUES
                    ('/old', 'GET', 'old-audit-%1$s', NOW() - INTERVAL 40 DAY),
                    ('/new', 'GET', 'new-audit-%1$s', NOW())
                """.formatted(suffix));
        execute(mysql, """
                INSERT INTO backtest_runs
                    (run_id, tenant_id, user_id, strategy_type, symbol,
                     interval_val, start_time, end_time, initial_cash, created_at)
                VALUES
                    ('old-backtest-%1$s', 1, 1, 'TEST', 'BTC-USDT',
                     '1h', NOW() - INTERVAL 2 DAY, NOW() - INTERVAL 1 DAY,
                     1000, NOW() - INTERVAL 40 DAY),
                    ('new-backtest-%1$s', 1, 1, 'TEST', 'BTC-USDT',
                     '1h', NOW() - INTERVAL 2 DAY, NOW() - INTERVAL 1 DAY,
                     1000, NOW())
                """.formatted(suffix));
    }

    private void collectRows(GenericContainer<?> mysql, String sql, List<String> target) throws Exception {
        try (Connection connection = connection(mysql);
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(sql)) {
            ResultSetMetaData metadata = rows.getMetaData();
            while (rows.next()) {
                StringBuilder row = new StringBuilder();
                for (int index = 1; index <= metadata.getColumnCount(); index++) {
                    if (index > 1) {
                        row.append('|');
                    }
                    row.append(rows.getString(index));
                }
                target.add(row.toString());
            }
        }
    }

    private void assertSchemaIsCurrent(GenericContainer<?> mysql) throws Exception {
        assertEquals(1, scalarLong(mysql, """
                SELECT COUNT(*) FROM information_schema.columns
                WHERE table_schema = 'crypto_analysis' AND table_name = 'paper_trading_position'
                  AND column_name = 'last_feed_attempt_at' AND column_type = 'datetime(3)' AND is_nullable = 'YES'
                """));
        assertEquals(4, scalarLong(mysql, """
                SELECT COUNT(*) FROM information_schema.statistics
                WHERE table_schema = 'crypto_analysis' AND table_name = 'paper_trading_position'
                  AND index_name = 'idx_paper_feed_attempt'
                  AND ((seq_in_index = 1 AND column_name = 'feed_mode')
                    OR (seq_in_index = 2 AND column_name = 'status')
                    OR (seq_in_index = 3 AND column_name = 'last_feed_attempt_at')
                    OR (seq_in_index = 4 AND column_name = 'id'))
                """));
        assertEquals(1, scalarLong(mysql, """
                SELECT COUNT(*) FROM information_schema.columns
                WHERE table_schema = 'crypto_analysis' AND table_name = 'paper_trading_position'
                  AND column_name = 'feed_progress_json' AND column_type = 'text' AND is_nullable = 'YES'
                """));
        assertEquals(2, scalarLong(mysql, """
                SELECT COUNT(*) FROM information_schema.columns
                WHERE table_schema = 'crypto_analysis' AND table_name = 'paper_trading_trade'
                  AND is_nullable = 'YES'
                  AND ((column_name = 'calculation_mode' AND column_type = 'varchar(24)')
                    OR (column_name = 'calculated_at_ms' AND column_type = 'bigint'))
                """));
        assertEquals(3, scalarLong(mysql, """
                SELECT COUNT(*) FROM information_schema.statistics
                WHERE table_schema = 'crypto_analysis'
                  AND table_name = 'decision_journals'
                  AND index_name = 'idx_decision_journal_scope_time'
                  AND ((seq_in_index = 1 AND column_name = 'tenant_id')
                    OR (seq_in_index = 2 AND column_name = 'user_id')
                    OR (seq_in_index = 3 AND column_name = 'created_at'))
                """));
        assertEquals(1, scalarLong(mysql, """
                SELECT COUNT(*) FROM information_schema.statistics
                WHERE table_schema = 'crypto_analysis'
                  AND table_name = 'backtest_jobs'
                  AND index_name = 'uk_backtest_job_id'
                  AND non_unique = 0
                """));
        assertTrue(tableExists(mysql, "model_training_runs"));
        assertTrue(tableExists(mysql, "model_shadow_comparisons"));
        assertEquals(1, scalarLong(mysql, """
                SELECT COUNT(*) FROM information_schema.columns
                WHERE table_schema = 'crypto_analysis'
                  AND table_name = 'model_training_runs'
                  AND column_name = 'lifecycle_deadline_at'
                  AND is_nullable = 'NO'
                """));
        assertEquals(3, scalarLong(mysql, """
                SELECT COUNT(*) FROM information_schema.statistics
                WHERE table_schema = 'crypto_analysis'
                  AND table_name = 'paper_trading_position'
                  AND index_name = 'uk_paper_source_owner_run'
                  AND non_unique = 0
                  AND index_type = 'BTREE'
                  AND column_name IN ('tenant_id', 'source_owner_key', 'source_backtest_run_id')
                """));
        assertEquals(1, scalarLong(mysql, """
                SELECT COUNT(*) FROM information_schema.statistics
                WHERE table_schema = 'crypto_analysis'
                  AND table_name = 'model_training_runs'
                  AND index_name = 'uk_model_training_running_slot'
                  AND non_unique = 0
                  AND seq_in_index = 1
                  AND column_name = 'running_slot'
                """));
        assertEquals(1, scalarLong(mysql, """
                SELECT COUNT(*) FROM information_schema.views
                WHERE table_schema = 'crypto_analysis'
                  AND table_name = 'v_unread_alerts_summary'
                  AND BINARY definer = BINARY 'migration_runner@%'
                  AND security_type = 'DEFINER'
                """));
        assertEquals(2, scalarLong(mysql, """
                SELECT COUNT(*) FROM information_schema.routines
                WHERE routine_schema = 'crypto_analysis'
                  AND routine_name IN ('sp_cleanup_old_alerts', 'sp_cleanup_storage_data')
                  AND BINARY definer = BINARY 'migration_runner@%'
                  AND security_type = 'DEFINER'
                """));
    }

    private boolean tableExists(GenericContainer<?> mysql, String table) throws Exception {
        return scalarLong(mysql, "SELECT COUNT(*) FROM information_schema.tables "
                + "WHERE table_schema = 'crypto_analysis' AND table_name = '" + table + "'") == 1;
    }

    private Set<String> pendingVersions(Flyway flyway) {
        Set<String> versions = new LinkedHashSet<>();
        for (var migration : flyway.info().pending()) {
            versions.add(migration.getVersion().getVersion());
        }
        return versions;
    }

    private long updateAs(GenericContainer<?> mysql, String username, String password, String sql)
            throws Exception {
        try (Connection connection = connection(mysql, username, password);
                Statement statement = connection.createStatement()) {
            return statement.executeUpdate(sql);
        }
    }

    private void executeAs(GenericContainer<?> mysql, String username, String password, String sql)
            throws Exception {
        try (Connection connection = connection(mysql, username, password);
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private void execute(GenericContainer<?> mysql, String sql) throws Exception {
        try (Connection connection = connection(mysql);
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private long scalarLong(GenericContainer<?> mysql, String sql) throws Exception {
        try (Connection connection = connection(mysql);
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(sql)) {
            assertTrue(result.next());
            return result.getLong(1);
        }
    }

    private Connection connection(GenericContainer<?> mysql) throws Exception {
        return connection(mysql, "root", ROOT_PASSWORD);
    }

    private Connection connection(
            GenericContainer<?> mysql,
            String username,
            String password) throws Exception {
        return DriverManager.getConnection(jdbcUrl(mysql), username, password);
    }

    private String jdbcUrl(GenericContainer<?> mysql) {
        return "jdbc:mysql://" + mysql.getHost() + ":" + mysql.getMappedPort(3306)
                + "/crypto_analysis?useSSL=false&allowPublicKeyRetrieval=true";
    }

    private void copyMigrations(Path target) throws Exception {
        try (var files = Files.list(MIGRATIONS)) {
            for (Path source : files.toList()) {
                Files.copy(source, target.resolve(source.getFileName()));
            }
        }
    }

    private void deleteTree(Path root) throws Exception {
        try (var files = Files.walk(root)) {
            for (Path path : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private record MigrationRow(String script, Integer checksum, boolean success) {
    }
}
