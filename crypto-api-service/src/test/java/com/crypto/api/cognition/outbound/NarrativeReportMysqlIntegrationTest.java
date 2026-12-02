package com.crypto.api.cognition.outbound;

import com.crypto.api.entity.AlertRecordPO;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.testfixture.MysqlTestDatabase;
import com.crypto.cognition.evidence.model.CaseReader;
import com.crypto.cognition.report.NarrativeReportType;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** 真实 MySQL 迁移、订阅关联与 MyBatis 映射；仅连接本类新建的合成数据容器。 */
@Tag("integration")
class NarrativeReportMysqlIntegrationTest {
    private static MysqlTestDatabase database;
    private static AlertRecordMapper alerts;
    private static JdbcNarrativeReportStore store;
    private static final LocalDateTime START = LocalDateTime.of(2026, 12, 1, 0, 0);
    private static final LocalDateTime END = START.plusDays(1);
    private static final CaseReader OWNER = new CaseReader(73001, 73001, false);

    @BeforeAll
    static void start() {
        database = MysqlTestDatabase.start();
        alerts = database.mappers(AlertRecordMapper.class).getMapper(AlertRecordMapper.class);
        store = new JdbcNarrativeReportStore(database.jdbc(), mock(JdbcTemplate.class), alerts, new ObjectMapper());
    }

    @AfterAll
    static void stop() {
        if (database != null) database.close();
    }

    @BeforeEach
    void seed() {
        var jdbc = database.jdbc();
        jdbc.update("DELETE FROM alert_records WHERE tenant_id IN (73001,73002)");
        jdbc.update("DELETE FROM user_report_subscriptions WHERE user_id BETWEEN 73001 AND 73004");
        jdbc.update("DELETE FROM user_roles WHERE user_id BETWEEN 73001 AND 73004");
        jdbc.update("DELETE FROM users WHERE id BETWEEN 73001 AND 73004");
        jdbc.update("DELETE FROM tenants WHERE id IN (73001,73002)");
        jdbc.update("INSERT INTO tenants(id,tenant_code,tenant_name,status) VALUES(73001,'report-one','Synthetic one',1),(73002,'report-two','Synthetic two',1)");
        for (long id = 73001; id <= 73004; id++) {
            jdbc.update("INSERT INTO users(id,tenant_id,username,password_hash,status) VALUES(?,?,?,?,?)",
                    id, id == 73003 ? 73002 : 73001, "report-user-" + id, "unused-synthetic-password", id == 73004 ? 0 : 1);
            jdbc.update("INSERT INTO user_report_subscriptions(id,user_id,email,report_type,enabled) VALUES(?,?,?,?,true)",
                    "report-sub-" + id, id, "user-" + id + "@example.test", "DAILY");
        }
        jdbc.update("INSERT INTO user_roles(user_id,role_id) SELECT 73002,id FROM roles WHERE role_code='ROLE_ADMIN'");
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM user_roles WHERE user_id=73002", Integer.class));
    }

    @Test
    void subscriptionsUseCurrentTenantStatusAndRolesAndAreRecheckedBeforeDelivery() {
        database.jdbc().update("INSERT INTO roles(role_code,role_name) VALUES('admin','Synthetic alias'),('ROLE_USER,ROLE_ADMIN','Synthetic literal code')");
        database.jdbc().update("INSERT INTO user_roles(user_id,role_id) SELECT 73003,id FROM roles WHERE role_code='admin'");
        database.jdbc().update("INSERT INTO user_roles(user_id,role_id) SELECT 73001,id FROM roles WHERE role_code='ROLE_USER,ROLE_ADMIN'");
        var subscribers = store.findSubscribers(NarrativeReportType.DAILY);
        assertEquals(List.of(73001L, 73002L, 73003L), subscribers.stream().map(s -> s.reader().userId()).toList());
        assertFalse(subscribers.get(0).reader().admin());
        assertTrue(subscribers.get(1).reader().admin());
        assertEquals(73002, subscribers.get(2).reader().tenantId());
        assertTrue(subscribers.get(2).reader().admin());
        assertTrue(store.isCurrentSubscriber(subscribers.get(1), NarrativeReportType.DAILY));
        database.jdbc().update("DELETE FROM user_roles WHERE user_id=73002");
        assertFalse(store.isCurrentSubscriber(subscribers.get(1), NarrativeReportType.DAILY));
        database.jdbc().update("UPDATE user_report_subscriptions SET email='changed@example.test' WHERE user_id=73001");
        assertFalse(store.isCurrentSubscriber(subscribers.get(0), NarrativeReportType.DAILY));
        database.jdbc().update("UPDATE tenants SET status=0 WHERE id=73002");
        assertFalse(store.isCurrentSubscriber(subscribers.get(2), NarrativeReportType.DAILY));
        assertTrue(store.findSubscribers(NarrativeReportType.WEEKLY).isEmpty());
    }

    @Test
    void theAlertQueryEnforcesTenantOwnerAdminTimeAndSeverityWhilePreservingVersionedFacts() {
        insert("own", 73001, 73001L, AlertSeverity.HIGH, START.plusHours(1));
        insert("shared", 73001, null, AlertSeverity.CRITICAL, START.plusHours(2));
        insert("other-owner", 73001, 73002L, AlertSeverity.HIGH, START.plusHours(3));
        insert("other-tenant", 73002, 73003L, AlertSeverity.CRITICAL, START.plusHours(4));
        insert("low", 73001, null, AlertSeverity.LOW, START.plusHours(5));
        insert("before", 73001, null, AlertSeverity.HIGH, START.minusSeconds(1));
        insert("at-end", 73001, null, AlertSeverity.HIGH, END);
        var own = store.readAlerts(OWNER, START, END, 200);
        assertEquals(List.of("shared", "own"), own.events().stream().map(e -> e.getEventId()).toList());
        assertFalse(own.truncated());
        assertTrue(own.events().stream().allMatch(e -> e.getCaseReader().equals(OWNER)
                && e.getCaseReference().eventRevision() == 2 && e.getPayloadJson().contains("synthetic")));
        var admin = new CaseReader(73001, 73002, true);
        assertEquals(List.of("other-owner", "shared", "own"),
                store.readAlerts(admin, START, END, 200).events().stream().map(e -> e.getEventId()).toList());
        assertEquals(List.of("other-tenant"), store.readAlerts(new CaseReader(73002, 73003, true), START, END, 200)
                .events().stream().map(e -> e.getEventId()).toList());
        var limited = store.readAlerts(OWNER, START, END, 1);
        assertTrue(limited.truncated());
        assertEquals("shared", limited.events().getFirst().getEventId());
        assertThrows(IllegalArgumentException.class, () -> store.readAlerts(OWNER, START, END, 201));
    }

    private static void insert(String id, long tenant, Long owner, AlertSeverity severity, LocalDateTime at) {
        var fact = AlertRecordPO.builder().alertId(id).tenantId(tenant).userId(owner).dedupCount(2)
                .alertType(AlertType.PRICE_SPIKE).severity(severity).symbol("BTC-USDT").triggerTime(at)
                .message("Synthetic scoped alert").metadata(Map.of("source", "synthetic")).build();
        assertEquals(1, alerts.insert(fact));
    }
}
