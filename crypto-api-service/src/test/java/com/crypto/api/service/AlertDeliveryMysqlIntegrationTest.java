package com.crypto.api.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.crypto.api.entity.AlertNotificationDelivery;
import com.crypto.api.entity.AlertRecordPO;
import com.crypto.api.repository.AlertIngestionReceiptMapper;
import com.crypto.api.repository.AlertNotificationDeliveryMapper;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.repository.UserMapper;
import com.crypto.api.repository.UserSymbolPreferenceMapper;
import com.crypto.api.port.outbound.RealtimeEventPublisher;
import com.crypto.api.service.impl.AlertServiceImpl;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;

/** 仅连接调用方显式提供的隔离 MySQL，验证真实事务、JSON 映射和并发领取。 */
@EnabledIfSystemProperty(named = "test.alert.mysql.url", matches = ".+")
@Timeout(120)
class AlertDeliveryMysqlIntegrationTest {
    @Test
    void rollbackReplayRestartAndConcurrentDispatchPreserveIntent() throws Exception {
        String url = System.getProperty("test.alert.mysql.url");
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url,
                System.getProperty("test.alert.mysql.user", "root"),
                System.getProperty("test.alert.mysql.password"));
        Flyway.configure().dataSource(dataSource).locations("filesystem:"
                + Path.of("..", "docker", "mysql", "migrations").toAbsolutePath()).load().migrate();
        MybatisConfiguration config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        config.setCacheEnabled(false);
        config.addMapper(AlertRecordMapper.class);
        config.addMapper(AlertNotificationDeliveryMapper.class);
        config.addMapper(AlertIngestionReceiptMapper.class);
        MybatisSqlSessionFactoryBean factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(dataSource);
        factory.setConfiguration(config);
        SqlSessionTemplate session = new SqlSessionTemplate(factory.getObject());
        AlertRecordMapper alerts = session.getMapper(AlertRecordMapper.class);
        AlertNotificationDeliveryMapper deliveries = session.getMapper(AlertNotificationDeliveryMapper.class);
        AlertIngestionReceiptMapper receipts = session.getMapper(AlertIngestionReceiptMapper.class);
        var manager = new DataSourceTransactionManager(dataSource);
        var transaction = new TransactionTemplate(manager);
        var jdbc = new JdbcTemplate(dataSource);
        var realtime = mock(RealtimeEventPublisher.class);
        var channel = mock(AlertNotificationChannelClient.class);
        var routing = new AlertNotificationRoutingService(deliveries,
                mock(UserSymbolPreferenceMapper.class), mock(UserMapper.class), null, channel);
        var brokenRouting = mock(AlertNotificationRoutingService.class);
        doThrow(new IllegalStateException("故障注入：任务写入失败")).when(brokenRouting).enqueueAlert(any());
        var broken = new AlertServiceImpl(alerts, null, null, receipts, brokenRouting);
        String eventId = "outbox-test-" + UUID.randomUUID();
        assertThrows(IllegalStateException.class,
                () -> transaction.execute(tx -> broken.ingestAlert(alert(eventId))));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM alert_records WHERE alert_id = ?", Integer.class, eventId));
        var service = new AlertServiceImpl(alerts, null, null, receipts, routing);
        AlertIngestionResult created = transaction.execute(tx -> service.ingestAlert(alert(eventId)));
        assertEquals(AlertIngestionResult.Status.CREATED, created.status());
        long id = created.alertRecord().getId();
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM alert_notification_deliveries WHERE alert_record_id = ?",
                Integer.class, id));
        // 数据库提交之后尚未发送；相同输入重放不能增加聚合次数或创建新通知。
        verifyNoInteractions(realtime);
        var restarted = new AlertServiceImpl(alerts, null, null, receipts, routing);
        assertEquals(AlertIngestionResult.Status.DEDUPED,
                transaction.execute(tx -> restarted.ingestAlert(alert(eventId))).status());
        assertEquals(1, alerts.selectById(id).getDedupCount());

        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(call -> { entered.countDown(); assertTrue(release.await(10, TimeUnit.SECONDS)); return null; })
                .when(realtime).pushAlert(any());
        var dispatcher = new AlertNotificationDispatcher(deliveries, realtime, channel,
                new AlertNotificationRecipientAccess(mock(UserMapper.class)), manager,
                new com.crypto.api.config.NotificationProperties());
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(dispatcher::dispatchPending);
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            // 第二个副本跳过被第一个副本锁定的任务，不能重复发送。
            pool.submit(dispatcher::dispatchPending).get(5, TimeUnit.SECONDS);
            release.countDown();
            first.get(10, TimeUnit.SECONDS);
        } finally {
            release.countDown();
        }
        verify(realtime, times(1)).pushAlert(any());
        assertEquals("DELIVERED", jdbc.queryForObject("SELECT delivery_status FROM alert_notification_deliveries"
                + " WHERE alert_record_id = ? AND notification_type = 'ALERT_EVENT'", String.class, id));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM alert_ingestion_receipts WHERE alert_record_id = ?",
                Integer.class, id));
    }

    private AlertRecord alert(String id) {
        AlertRecord alert = AlertRecord.builder().alertId(id).tenantId(1L).symbol("TEST-USDT")
                .alertType(AlertType.PRICE_SPIKE).severity(AlertSeverity.MEDIUM).message("事务验证")
                .fingerprint(id).build();
        var metadata = new java.util.LinkedHashMap<String, Object>();
        metadata.put("optional", null);
        alert.setMetadata(metadata);
        return alert;
    }
}
