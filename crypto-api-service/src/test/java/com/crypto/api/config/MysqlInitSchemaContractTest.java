package com.crypto.api.config;

import com.baomidou.mybatisplus.annotation.TableField;
import com.crypto.api.entity.ModelTrainingRunEntity;
import com.crypto.api.entity.PaperTradingPosition;
import com.crypto.api.entity.PaperTradingTrade;
import com.crypto.api.repository.ModelTrainingRunMapper;
import org.apache.ibatis.annotations.Update;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MysqlInitSchemaContractTest {

    @Test
    void modelTrainingRunShouldUseOneDatabaseFencedRunningSlot() throws Exception {
        String initSql = Files.readString(Path.of("..", "docker", "mysql", "migrations",
                "B20260810_99__baseline_schema.sql").normalize());
        String migration = Files.readString(Path.of("..", "docker", "mysql", "migrations",
                "V20260809__model_training_run_lease.sql").normalize());
        String lifecycleMigration = Files.readString(Path.of("..", "docker", "mysql", "migrations",
                "V20260810__model_training_lifecycle_deadline.sql").normalize());
        Matcher matcher = Pattern.compile(
                        "(?s)CREATE TABLE IF NOT EXISTS model_training_runs \\((.*?)\\) ENGINE")
                .matcher(initSql);

        assertTrue(matcher.find(), "model_training_runs DDL must exist");
        String ddlBody = matcher.group(1);
        assertTrue(ddlBody.contains("lease_token VARCHAR(64)"));
        assertTrue(ddlBody.contains("heartbeat_at DATETIME(3)"));
        assertTrue(ddlBody.contains("lease_expires_at DATETIME(3)"));
        assertTrue(ddlBody.contains("lifecycle_deadline_at DATETIME(3) NOT NULL"));
        assertTrue(ddlBody.contains("CASE WHEN UPPER(status) = 'RUNNING' THEN 1 ELSE NULL END"));
        assertTrue(ddlBody.contains("UNIQUE KEY uk_model_training_running_slot (running_slot)"));
        assertTrue(initSql.contains("sp_add_column_if_missing('model_training_runs', 'lease_token'"));
        assertTrue(initSql.contains("sp_add_column_if_missing('model_training_runs', 'running_slot'"));
        assertTrue(initSql.contains("sp_add_index_if_missing('model_training_runs', 'uk_model_training_running_slot'"));
        assertTrue(initSql.contains("sp_add_index_if_missing('model_training_runs', 'idx_model_training_lease'"));
        assertTrue(initSql.contains("sp_add_column_if_missing('model_training_runs', 'lifecycle_deadline_at'"));
        assertTrue(migration.contains("CREATE PROCEDURE sp_v20260809_add_or_require_index"));
        assertTrue(migration.contains("information_schema.STATISTICS"));
        assertTrue(migration.contains("INDEX_NAME = p_index_name"));
        assertTrue(migration.contains("'running_slot::A'"));
        assertTrue(migration.contains(
                "'UNIQUE KEY `uk_model_training_running_slot` (`running_slot`)'"));
        assertTrue(migration.contains("'status::A,lease_expires_at::A'"));
        assertTrue(migration.contains(
                "'INDEX `idx_model_training_lease` (`status`, `lease_expires_at`)'"));
        assertTrue(migration.contains("incompatible training lease index"));
        assertTrue(lifecycleMigration.contains("WHERE status = 'RUNNING' AND lifecycle_deadline_at IS NULL"));
        assertTrue(lifecycleMigration.contains("MODIFY COLUMN lifecycle_deadline_at DATETIME(3) NOT NULL"));

        assertLeaseField("leaseToken", "lease_token");
        assertLeaseField("heartbeatAt", "heartbeat_at");
        assertLeaseField("leaseExpiresAt", "lease_expires_at");
        assertLeaseField("lifecycleDeadlineAt", "lifecycle_deadline_at");
        assertLifecycleFence("renewLease");
        assertLifecycleFence("completeOwnedCandidate");
    }

    private void assertLeaseField(String fieldName, String columnName) throws Exception {
        Field field = ModelTrainingRunEntity.class.getDeclaredField(fieldName);
        TableField tableField = field.getAnnotation(TableField.class);
        assertTrue(tableField != null && columnName.equals(tableField.value()));
    }

    private void assertLifecycleFence(String methodName) {
        java.lang.reflect.Method method = java.util.Arrays.stream(ModelTrainingRunMapper.class.getMethods())
                .filter(candidate -> methodName.equals(candidate.getName()))
                .findFirst()
                .orElseThrow();
        Update update = method.getAnnotation(Update.class);
        assertTrue(update != null, methodName + " must be an annotated database fence");
        String sql = String.join(" ", update.value());
        assertTrue(sql.contains("lease_expires_at > NOW(3)"));
        assertTrue(sql.contains("lifecycle_deadline_at > NOW(3)"));
        if ("renewLease".equals(methodName)) {
            assertFalse(sql.matches("(?s).*SET.*lifecycle_deadline_at\\s*=.*"),
                    "lease renewal must never extend the full lifecycle deadline");
        }
    }

    @Test
    void paperTradingTradeShouldEscapeMysqlSignalKeywordInDdlAndEntityMapping() throws Exception {
        String sql = Files.readString(Path.of("..", "docker", "mysql", "migrations",
                "B20260810_99__baseline_schema.sql").normalize());
        Matcher matcher = Pattern.compile(
                        "(?s)CREATE TABLE IF NOT EXISTS paper_trading_trade \\((.*?)\\) ENGINE")
                .matcher(sql);

        assertTrue(matcher.find(), "paper_trading_trade DDL must exist");
        String ddlBody = matcher.group(1);
        assertTrue(ddlBody.contains("`signal` VARCHAR(128)"), "MySQL keyword column must be quoted");
        assertFalse(Pattern.compile("(?m)^\\s+signal\\s+VARCHAR").matcher(ddlBody).find(),
                "bare signal column breaks MySQL initialization");

        Field signalField = PaperTradingTrade.class.getDeclaredField("signal");
        TableField tableField = signalField.getAnnotation(TableField.class);
        assertTrue(tableField != null && "`signal`".equals(tableField.value()),
                "MyBatis Plus mapping must quote the signal column too");
    }

    @Test
    void paperTradingPositionShouldNormalizeBacktestSourceOwnershipForConcurrentIdempotency() throws Exception {
        String sql = Files.readString(Path.of("..", "docker", "mysql", "migrations",
                "B20260810_99__baseline_schema.sql").normalize());
        String migration = Files.readString(Path.of("..", "docker", "mysql", "migrations",
                "V20260808__paper_trading_provenance.sql").normalize());
        Matcher matcher = Pattern.compile(
                        "(?s)CREATE TABLE IF NOT EXISTS paper_trading_position \\((.*?)\\) ENGINE")
                .matcher(sql);

        assertTrue(matcher.find(), "paper_trading_position DDL must exist");
        String ddlBody = matcher.group(1);
        assertTrue(ddlBody.contains("source_backtest_run_id VARCHAR(64)"));
        assertTrue(ddlBody.contains("source_owner_key VARCHAR(80)"));
        assertTrue(ddlBody.contains("UNIQUE KEY uk_paper_source_owner_run (tenant_id, source_owner_key, source_backtest_run_id)"));
        assertTrue(sql.contains("sp_add_column_if_missing('paper_trading_position', 'source_owner_key'"));
        assertTrue(sql.contains("SET source_owner_key = CASE"));
        assertTrue(sql.contains("sp_add_index_if_missing('paper_trading_position', 'uk_paper_source_owner_run'"));
        assertFalse(migration.toUpperCase().contains("ADD COLUMN IF NOT EXISTS"));
        assertTrue(migration.contains("CREATE PROCEDURE sp_v20260808_add_or_require_column"));
        assertTrue(migration.contains("'source_backtest_run_id'"));
        assertTrue(migration.contains("`source_backtest_run_id` VARCHAR(64) NULL"));
        assertTrue(migration.contains("SET source_owner_key = CASE"));
        assertTrue(migration.contains("information_schema.STATISTICS"));
        assertTrue(migration.contains("INDEX_NAME = 'uk_paper_source_owner_run'"));
        assertTrue(migration.contains(
                "tenant_id::A,source_owner_key::A,source_backtest_run_id::A"));
        assertTrue(migration.contains("incompatible index: uk_paper_source_owner_run"));

        Field ownerKeyField = PaperTradingPosition.class.getDeclaredField("sourceOwnerKey");
        TableField tableField = ownerKeyField.getAnnotation(TableField.class);
        assertTrue(tableField != null && "source_owner_key".equals(tableField.value()),
                "MyBatis Plus mapping must persist the normalized source owner key");
    }

    @Test
    void paperTradingPositionShouldEscapeMysqlIntervalKeywordInDdlAndEntityMapping() throws Exception {
        String sql = Files.readString(Path.of("..", "docker", "mysql", "migrations",
                "B20260810_99__baseline_schema.sql").normalize());
        Matcher matcher = Pattern.compile(
                        "(?s)CREATE TABLE IF NOT EXISTS paper_trading_position \\((.*?)\\) ENGINE")
                .matcher(sql);

        assertTrue(matcher.find(), "paper_trading_position DDL must exist");
        String ddlBody = matcher.group(1);
        assertTrue(ddlBody.contains("`interval` VARCHAR(16)"), "MySQL keyword column must be quoted");
        assertFalse(Pattern.compile("(?m)^\\s+interval\\s+VARCHAR").matcher(ddlBody).find(),
                "bare interval column is ambiguous in MySQL initialization");

        Field intervalField = PaperTradingPosition.class.getDeclaredField("interval");
        TableField tableField = intervalField.getAnnotation(TableField.class);
        assertTrue(tableField != null && "`interval`".equals(tableField.value()),
                "MyBatis Plus mapping must quote the interval column too");
    }
}
