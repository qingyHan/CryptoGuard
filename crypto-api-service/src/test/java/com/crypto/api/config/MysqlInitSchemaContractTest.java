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
        String initSql = Files.readString(Path.of("..", "docker", "mysql", "init", "schema.sql").normalize());
        Matcher matcher = Pattern.compile(
                        "(?s)CREATE TABLE model_training_runs \\((.*?)\\) ENGINE")
                .matcher(initSql);

        assertTrue(matcher.find(), "model_training_runs DDL must exist");
        String ddlBody = matcher.group(1).toUpperCase(java.util.Locale.ROOT);
        assertTrue(ddlBody.contains("`LEASE_TOKEN` VARCHAR(64)"));
        assertTrue(ddlBody.contains("`HEARTBEAT_AT` DATETIME(3)"));
        assertTrue(ddlBody.contains("`LEASE_EXPIRES_AT` DATETIME(3)"));
        assertTrue(ddlBody.contains("`LIFECYCLE_DEADLINE_AT` DATETIME(3) NOT NULL"));
        assertTrue(ddlBody.contains("UPPER(`STATUS`) = _UTF8MB4'RUNNING'"));
        assertTrue(ddlBody.contains("KEY `IDX_MODEL_TRAINING_LEASE` (`STATUS`,`LEASE_EXPIRES_AT`)"));
        assertTrue(ddlBody.contains("UNIQUE KEY `UK_MODEL_TRAINING_RUNNING_SLOT` (`RUNNING_SLOT`)"));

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
        String sql = Files.readString(Path.of("..", "docker", "mysql", "init", "schema.sql").normalize());
        Matcher matcher = Pattern.compile(
                        "(?s)CREATE TABLE paper_trading_trade \\((.*?)\\) ENGINE")
                .matcher(sql);

        assertTrue(matcher.find(), "paper_trading_trade DDL must exist");
        String ddlBody = matcher.group(1).toUpperCase(java.util.Locale.ROOT);
        assertTrue(ddlBody.contains("`SIGNAL` VARCHAR(128)"), "MySQL keyword column must be quoted");
        assertFalse(Pattern.compile("(?im)^\\s+signal\\s+VARCHAR").matcher(ddlBody).find(),
                "bare signal column breaks MySQL initialization");

        Field signalField = PaperTradingTrade.class.getDeclaredField("signal");
        TableField tableField = signalField.getAnnotation(TableField.class);
        assertTrue(tableField != null && "`signal`".equals(tableField.value()),
                "MyBatis Plus mapping must quote the signal column too");
    }

    @Test
    void paperTradingPositionShouldNormalizeBacktestSourceOwnershipForConcurrentIdempotency() throws Exception {
        String sql = Files.readString(Path.of("..", "docker", "mysql", "init", "schema.sql").normalize());
        Matcher matcher = Pattern.compile(
                        "(?s)CREATE TABLE paper_trading_position \\((.*?)\\) ENGINE")
                .matcher(sql);

        assertTrue(matcher.find(), "paper_trading_position DDL must exist");
        String ddlBody = matcher.group(1).toUpperCase(java.util.Locale.ROOT);
        assertTrue(ddlBody.contains("`SOURCE_BACKTEST_RUN_ID` VARCHAR(64)"));
        assertTrue(ddlBody.contains("`SOURCE_OWNER_KEY` VARCHAR(80)"));
        assertTrue(ddlBody.contains("UNIQUE KEY `UK_PAPER_SOURCE_OWNER_RUN` (`TENANT_ID`,`SOURCE_OWNER_KEY`,`SOURCE_BACKTEST_RUN_ID`)"));

        Field ownerKeyField = PaperTradingPosition.class.getDeclaredField("sourceOwnerKey");
        TableField tableField = ownerKeyField.getAnnotation(TableField.class);
        assertTrue(tableField != null && "source_owner_key".equals(tableField.value()),
                "MyBatis Plus mapping must persist the normalized source owner key");
    }

    @Test
    void paperTradingPositionShouldEscapeMysqlIntervalKeywordInDdlAndEntityMapping() throws Exception {
        String sql = Files.readString(Path.of("..", "docker", "mysql", "init", "schema.sql").normalize());
        Matcher matcher = Pattern.compile(
                        "(?s)CREATE TABLE paper_trading_position \\((.*?)\\) ENGINE")
                .matcher(sql);

        assertTrue(matcher.find(), "paper_trading_position DDL must exist");
        String ddlBody = matcher.group(1).toUpperCase(java.util.Locale.ROOT);
        assertTrue(ddlBody.contains("`INTERVAL` VARCHAR(16)"), "MySQL keyword column must be quoted");
        assertFalse(Pattern.compile("(?im)^\\s+interval\\s+VARCHAR").matcher(ddlBody).find(),
                "bare interval column is ambiguous in MySQL initialization");

        Field intervalField = PaperTradingPosition.class.getDeclaredField("interval");
        TableField tableField = intervalField.getAnnotation(TableField.class);
        assertTrue(tableField != null && "`interval`".equals(tableField.value()),
                "MyBatis Plus mapping must quote the interval column too");
    }
}
