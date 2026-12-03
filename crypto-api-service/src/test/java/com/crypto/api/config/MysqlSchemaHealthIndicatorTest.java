package com.crypto.api.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MysqlSchemaHealthIndicatorTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Test
    void shouldAcceptMinimumAndForwardCompatibleSchemaHeads() {
        for (String version : new String[] {"20261104", "20261104.1", "20261105"}) {
            when(jdbcTemplate.queryForObject(anyString(), eq(String.class))).thenReturn(version);
            when(jdbcTemplate.queryForMap(
                    anyString(),
                    eq("migration_runner@%"),
                    eq("migration_runner@%"),
                    eq("migration_runner@%")))
                    .thenReturn(readyContract());

            Health health = new MysqlSchemaHealthIndicator(jdbcTemplate, "migration_runner@%").health();

            assertEquals(Status.UP, health.getStatus());
            assertEquals(version, health.getDetails().get("latestSuccessfulVersion"));
        }
    }

    @Test
    void shouldRejectSchemaHeadWithoutBacktestJobsMigration() {
        // 上一个迁移头（V20260917）没有 backtest_jobs：回测任务无法落库，API 不得就绪
        when(jdbcTemplate.queryForObject(anyString(), eq(String.class))).thenReturn("20260917");

        Health health = new MysqlSchemaHealthIndicator(jdbcTemplate, "migration_runner@%").health();

        assertEquals(Status.DOWN, health.getStatus());
        assertEquals("incompatible_migration_version", health.getDetails().get("reason"));
    }

    @Test
    void shouldRejectMissingBacktestJobsTable() {
        when(jdbcTemplate.queryForObject(anyString(), eq(String.class))).thenReturn("20261104");
        Map<String, Object> contract = readyContract();
        contract.put("backtest_jobs_ready", 0L);
        when(jdbcTemplate.queryForMap(
                anyString(),
                eq("migration_runner@%"),
                eq("migration_runner@%"),
                eq("migration_runner@%")))
                .thenReturn(contract);

        Health health = new MysqlSchemaHealthIndicator(jdbcTemplate, "migration_runner@%").health();

        assertEquals(Status.DOWN, health.getStatus());
        assertEquals(0L, health.getDetails().get("backtest_jobs_ready"));
    }

    @Test
    void shouldRejectSchemaHeadBelowMinimumBeforeSchemaInspection() {
        when(jdbcTemplate.queryForObject(anyString(), eq(String.class))).thenReturn("20260810");

        Health health = new MysqlSchemaHealthIndicator(jdbcTemplate, "migration_runner@%").health();

        assertEquals(Status.DOWN, health.getStatus());
        assertEquals("incompatible_migration_version", health.getDetails().get("reason"));
        verify(jdbcTemplate).queryForObject(anyString(), eq(String.class));
        verifyNoMoreInteractions(jdbcTemplate);
    }

    @Test
    void shouldFailClosedForMalformedOrOverflowingSchemaVersion() {
        for (String version : new String[] {"20260811.1.2", "999999999999999999999"}) {
            org.mockito.Mockito.reset(jdbcTemplate);
            when(jdbcTemplate.queryForObject(anyString(), eq(String.class))).thenReturn(version);

            Health health = new MysqlSchemaHealthIndicator(jdbcTemplate, "migration_runner@%").health();

            assertEquals(Status.DOWN, health.getStatus());
            assertEquals("incompatible_migration_version", health.getDetails().get("reason"));
        }
    }

    @Test
    void shouldRejectMissingCriticalSchemaContract() {
        when(jdbcTemplate.queryForObject(anyString(), eq(String.class))).thenReturn("20261104");
        Map<String, Object> contract = readyContract();
        contract.put("training_lease_index_ready", 0L);
        when(jdbcTemplate.queryForMap(
                anyString(),
                eq("migration_runner@%"),
                eq("migration_runner@%"),
                eq("migration_runner@%")))
                .thenReturn(contract);

        Health health = new MysqlSchemaHealthIndicator(jdbcTemplate, "migration_runner@%").health();

        assertEquals(Status.DOWN, health.getStatus());
        assertEquals("schema_contract_mismatch", health.getDetails().get("reason"));
        assertEquals(0L, health.getDetails().get("training_lease_index_ready"));
    }

    @Test
    void shouldRejectRootOwnedOrMissingSchemaObjects() {
        when(jdbcTemplate.queryForObject(anyString(), eq(String.class))).thenReturn("20261104");
        Map<String, Object> contract = readyContract();
        contract.put("cleanup_routine_ownership_ready", 0L);
        when(jdbcTemplate.queryForMap(
                anyString(),
                eq("migration_runner@%"),
                eq("migration_runner@%"),
                eq("migration_runner@%")))
                .thenReturn(contract);

        Health health = new MysqlSchemaHealthIndicator(jdbcTemplate, "migration_runner@%").health();

        assertEquals(Status.DOWN, health.getStatus());
        assertEquals("schema_contract_mismatch", health.getDetails().get("reason"));
        assertEquals(0L, health.getDetails().get("cleanup_routine_ownership_ready"));
    }

    @Test
    void shouldBindExpectedMigrationPrincipalIntoEveryOwnershipCheck() {
        when(jdbcTemplate.queryForObject(anyString(), eq(String.class))).thenReturn("20261104");
        when(jdbcTemplate.queryForMap(
                anyString(),
                eq("expected_migrator@10.%"),
                eq("expected_migrator@10.%"),
                eq("expected_migrator@10.%")))
                .thenReturn(readyContract());

        Health health = new MysqlSchemaHealthIndicator(
                jdbcTemplate,
                "expected_migrator@10.%").health();

        assertEquals(Status.UP, health.getStatus());
        verify(jdbcTemplate).queryForMap(
                anyString(),
                eq("expected_migrator@10.%"),
                eq("expected_migrator@10.%"),
                eq("expected_migrator@10.%"));
    }

    @Test
    void shouldRejectInvalidExpectedMigrationPrincipalAtStartup() {
        for (String principal : new String[] {"bad user@host", "root@%", "crypto_app@%", "missing-host"}) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new MysqlSchemaHealthIndicator(jdbcTemplate, principal));
        }
    }

    @Test
    void shouldFailClosedWithoutLeakingDatabaseErrorText() {
        when(jdbcTemplate.queryForObject(anyString(), eq(String.class)))
                .thenThrow(new IllegalStateException("jdbc:mysql://secret-user:secret-password@db"));

        Health health = new MysqlSchemaHealthIndicator(jdbcTemplate, "migration_runner@%").health();

        assertEquals(Status.DOWN, health.getStatus());
        assertEquals("schema_history_unavailable", health.getDetails().get("reason"));
        assertEquals("IllegalStateException", health.getDetails().get("errorType"));
        assertFalse(health.getDetails().toString().contains("secret-password"));
    }

    private Map<String, Object> readyContract() {
        Map<String, Object> contract = new LinkedHashMap<>();
        contract.put("history_clean", 1L);
        contract.put("alert_outbox_ready", 1L);
        contract.put("alert_receipt_ready", 1L);
        contract.put("backtest_jobs_ready", 1L);
        contract.put("alert_optional_price_ready", 1L);
        contract.put("lifecycle_deadline_ready", true);
        contract.put("running_slot_ready", 1);
        contract.put("training_lease_index_ready", true);
        contract.put("paper_provenance_index_ready", 1L);
        contract.put("shadow_audit_ready", true);
        contract.put("alert_view_ownership_ready", 1L);
        contract.put("cleanup_routine_ownership_ready", true);
        contract.put("schema_object_common_owner_ready", 1);
        return contract;
    }
}
