package com.crypto.api.config;

import com.crypto.api.testfixture.MysqlTestDatabase;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Tag("integration")
class MysqlInitializationIntegrationTest {

    @Test
    void nativeBootstrapUsesCurrentSchemaAndLeastPrivilegeApplicationAccount() {
        try (var database = MysqlTestDatabase.start()) {
            var app = database.applicationJdbc();
            assertEquals(Status.UP, new MysqlSchemaHealthIndicator(app, "crypto_migrator@%").health().getStatus());
            assertEquals(1, app.queryForObject(
                    "SELECT COUNT(*) FROM tenants WHERE tenant_code='default'", Integer.class));
            assertEquals(90, app.queryForObject("""
                    SELECT ttl_days FROM data_retention_policies
                    WHERE layer = 'CLICKHOUSE_ADS_DQ_EVENT_QUARANTINE'
                    """, Integer.class));
            assertEquals("rule-baseline", app.queryForObject("""
                    SELECT model_name FROM model_registry_entries WHERE role='baseline' AND status='ACTIVE'
                    """, String.class));
            assertEquals(0, app.queryForObject("SELECT COUNT(*) FROM users", Integer.class));
            assertThrows(DataAccessException.class, () -> app.execute("CREATE TABLE forbidden_ddl (id int)"));
            assertThrows(DataAccessException.class, () -> app.execute("CALL sp_cleanup_storage_data(0, 90, 90)"));

            String deliveryReceipt = """
                    INSERT INTO alert_ingestion_receipts (event_key)
                    VALUES (REPEAT('a', 64))
                    """;
            app.update(deliveryReceipt);
            assertThrows(DuplicateKeyException.class, () -> app.update(deliveryReceipt));
        }
    }
}
