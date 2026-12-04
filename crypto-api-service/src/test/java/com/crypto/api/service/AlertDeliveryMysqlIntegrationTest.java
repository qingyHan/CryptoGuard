package com.crypto.api.service;

import com.crypto.api.config.GlobalExceptionHandler;
import com.crypto.api.config.NotificationProperties;
import com.crypto.api.config.StorageGovernanceProperties;
import com.crypto.api.controller.AlertNotificationController;
import com.crypto.api.dto.auth.AuthUserProfile;
import com.crypto.api.entity.AlertNotificationDelivery;
import com.crypto.api.entity.AlertNotificationRule;
import com.crypto.api.entity.DataRetentionPolicy;
import com.crypto.api.entity.LifecycleJobRun;
import com.crypto.api.entity.StorageUsageSnapshot;
import com.crypto.api.entity.User;
import com.crypto.api.port.outbound.RealtimeEventPublisher;
import com.crypto.api.repository.AlertIngestionReceiptMapper;
import com.crypto.api.repository.AlertNotificationDeliveryMapper;
import com.crypto.api.repository.AlertNotificationRuleMapper;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.repository.DataRetentionPolicyMapper;
import com.crypto.api.repository.LifecycleJobRunMapper;
import com.crypto.api.repository.RoleMapper;
import com.crypto.api.repository.StorageUsageSnapshotMapper;
import com.crypto.api.repository.UserMapper;
import com.crypto.api.repository.UserSymbolPreferenceMapper;
import com.crypto.api.security.JwtAccessAuthentication;
import com.crypto.api.security.JwtAuthenticationFilter;
import com.crypto.api.security.JwtRevocationService;
import com.crypto.api.security.JwtTokenProvider;
import com.crypto.api.security.SecurityConfigProperties;
import com.crypto.api.service.impl.AlertServiceImpl;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;

import com.alibaba.druid.pool.DruidDataSource;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.sun.net.httpserver.HttpServer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.boot.restclient.RestTemplateBuilder;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 仅连接调用方显式提供的隔离 MySQL，验证真实事务、JSON 映射和并发领取。 */
@EnabledIfSystemProperty(named = "test.alert.mysql.url", matches = ".+")
@Timeout(120)
@SuppressWarnings("resource")
class AlertDeliveryMysqlIntegrationTest {
    @Test
    void lifecycleRejectsTransactionalCallersAndReleasesPoolBeforeExternalWork() throws Exception {
        try (var dataSource = new DruidDataSource()) {
            dataSource.setUrl(System.getProperty("test.alert.mysql.url"));
            dataSource.setUsername(System.getProperty("test.alert.mysql.user", "root"));
            dataSource.setPassword(System.getProperty("test.alert.mysql.password"));
            dataSource.setMaxActive(2);
            dataSource.setMaxWait(1000);
            Flyway.configure().dataSource(dataSource).locations("filesystem:"
                    + Path.of("..", "docker", "mysql", "migrations").toAbsolutePath()).load().migrate();
            dataSource.setMaxActive(1);
            var config = new MybatisConfiguration();
            config.setMapUnderscoreToCamelCase(true);
            config.setCacheEnabled(false);
            config.addMapper(LifecycleJobRunMapper.class);
            var sqlFactory = new MybatisSqlSessionFactoryBean();
            sqlFactory.setDataSource(dataSource);
            sqlFactory.setConfiguration(config);
            var runs = new SqlSessionTemplate(sqlFactory.getObject()).getMapper(LifecycleJobRunMapper.class);
            var policies = mock(DataRetentionPolicyMapper.class);
            when(policies.selectList(any())).thenReturn(List.of(DataRetentionPolicy.builder()
                    .layer("CLICKHOUSE_KLINE_DATA").ttlDays(30).enabled(1).build()));
            var jdbc = new JdbcTemplate(dataSource);
            var external = mock(JdbcTemplate.class);
            when(external.update(anyString(), any(Object.class))).thenAnswer(call -> {
                assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                assertFalse(TransactionSynchronizationManager.isSynchronizationActive());
                assertEquals(0, dataSource.getActiveCount());
                assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM lifecycle_job_runs WHERE created_by = 222 AND status = 'RUNNING'", Integer.class));
                assertEquals(0, dataSource.getActiveCount());
                throw new DataAccessResourceFailureException("synthetic external failure");
            });
            var properties = new StorageGovernanceProperties();
            properties.setSnapshotEnabled(false);
            var manager = new DataSourceTransactionManager(dataSource);
            var snapshots = mock(StorageUsageSnapshotMapper.class);
            var target = new StorageGovernanceService(policies, runs, snapshots, jdbc, external, properties,
                    new StorageLifecycleJobStore(runs, snapshots, manager, properties));
            assertThrows(IllegalStateException.class, () -> new TransactionTemplate(manager).execute(tx ->
                    target.triggerLifecycleJob("RETENTION_CYCLE", "manual", 222L, true, false)));
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM lifecycle_job_runs WHERE created_by = 222", Integer.class));
            var result = target.triggerLifecycleJob("RETENTION_CYCLE", "manual", 222L, true, false);
            assertNotNull(result);
            assertEquals("FAILED", result.getStatus());
            assertEquals("CLICKHOUSE_KLINE_DATA: DataAccessResourceFailureException", result.getErrorSummary());
            assertEquals("FAILED", jdbc.queryForObject("SELECT status FROM lifecycle_job_runs WHERE job_id = ?", String.class, result.getJobId()));
            verify(external).update(contains("SETTINGS mutations_sync = 1"), any(Object.class));
            runs.deleteById(result.getId());
        }
    }

    @ParameterizedTest
    @CsvSource({"true, ALERT", "false, ALERT", "true, ALERT_DIGEST", "false, ALERT_DIGEST"})
    void expiredHttpClaimCannotOverwriteItsSuccessor(boolean successorSucceeds, String type) throws Exception {
        var database = deliveryDatabase();
        var deliveries = database.deliveries();
        var manager = database.manager();
        var users = mock(UserMapper.class);
        when(users.selectById(42L)).thenReturn(User.builder().id(42L).tenantId(1L).username("claim-test").status(1).build());
        var recipients = new AlertNotificationRecipientAccess(users);
        var now = new AtomicReference<>(LocalDateTime.of(2026, 11, 21, 12, 0));
        var row = retryableDelivery(now.get());
        row.setNotificationType(type);
        if (AlertNotificationDelivery.TYPE_ALERT_DIGEST.equals(type)) row.setDeliveryStatus("PENDING");
        deliveries.insert(row);
        var slow = mock(AlertNotificationChannelClient.class);
        var fast = mock(AlertNotificationChannelClient.class);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(slow.sendPayload(any(), any(), any())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            entered.countDown();
            assertTrue(release.await(15, TimeUnit.SECONDS));
            return successorSucceeds ? AlertNotificationChannelClient.DeliveryAttempt.failed("OLD_TIMEOUT")
                    : AlertNotificationChannelClient.DeliveryAttempt.delivered("OLD_ACCEPTED");
        });
        when(fast.sendPayload(any(), any(), any())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return successorSucceeds ? AlertNotificationChannelClient.DeliveryAttempt.delivered("NEW_ACCEPTED")
                    : AlertNotificationChannelClient.DeliveryAttempt.failed("NEW_FAILED");
        });
        var realtime = mock(RealtimeEventPublisher.class);
        var first = new AlertNotificationDispatcher(deliveries, realtime, slow, recipients, manager, now::get, 8);
        var second = new AlertNotificationDispatcher(deliveries, realtime, fast, recipients, manager, now::get, 8);
        try (var pool = Executors.newFixedThreadPool(1)) {
            var running = pool.submit(() -> dispatch(first, row));
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            var claimed = deliveries.selectById(row.getId());
            assertNotNull(claimed.getClaimToken());
            assertEquals(1, claimed.getAttemptCount());
            assertNull(dispatch(second, row), "未过期的认领不能被第二个执行者重复发送");
            now.set(now.get().plusSeconds(31));
            dispatch(second, row);
            release.countDown();
            assertNull(running.get(10, TimeUnit.SECONDS));
        } finally {
            release.countDown();
        }
        var result = deliveries.selectById(row.getId());
        assertEquals(successorSucceeds ? "DELIVERED" : "FAILED", result.getDeliveryStatus());
        assertEquals(successorSucceeds ? "NEW_ACCEPTED" : "NEW_FAILED", result.getRoutingReason());
        assertEquals(2, result.getAttemptCount());
        assertNull(result.getClaimToken());
        verify(slow).sendPayload(any(), any(), eq(outboundKey(row)));
        verify(fast).sendPayload(any(), any(), eq(outboundKey(row)));
        deliveries.deleteById(row.getId());
    }

    @ParameterizedTest
    @CsvSource({"ALERT, 1", "ALERT, 2", "ALERT_DIGEST, 1", "ALERT_DIGEST, 2"})
    void acceptedHttpDeliveryCanBeReclaimedAfterWritebackFailureAndRestart(String type, int maxAttempts) throws Exception {
        var database = deliveryDatabase();
        var deliveries = database.deliveries();
        var faulty = mock(AlertNotificationDeliveryMapper.class, delegatesTo(deliveries));
        var writes = new AtomicInteger();
        doAnswer(call -> {
            if (writes.incrementAndGet() == 2) throw new DataAccessResourceFailureException("synthetic final write failure");
            return deliveries.updateById((AlertNotificationDelivery) call.getArgument(0));
        }).when(faulty).updateById(any(AlertNotificationDelivery.class));
        var now = new AtomicReference<>(LocalDateTime.of(2026, 11, 21, 12, 0));
        var row = retryableDelivery(now.get());
        row.setNotificationType(type);
        if (AlertNotificationDelivery.TYPE_ALERT_DIGEST.equals(type)) row.setDeliveryStatus("PENDING");
        deliveries.insert(row);
        var client = mock(AlertNotificationChannelClient.class);
        when(client.sendPayload(any(), any(), any())).thenReturn(AlertNotificationChannelClient.DeliveryAttempt.delivered("ACCEPTED"));
        var recipients = recipientAccess();
        var first = new AlertNotificationDispatcher(faulty, mock(RealtimeEventPublisher.class), client, recipients,
                database.manager(), now::get, maxAttempts);
        if (AlertNotificationDelivery.TYPE_ALERT_DIGEST.equals(type)) {
            assertThrows(DataAccessResourceFailureException.class, () -> first.dispatchDigest(row.getId()));
        } else {
            assertEquals(1, first.retryFailedDeliveries(1L, 42L, 1).get("failed"));
        }
        var claimed = deliveries.selectById(row.getId());
        assertEquals(AlertNotificationDelivery.TYPE_ALERT_DIGEST.equals(type) ? "PENDING" : "FAILED", claimed.getDeliveryStatus());
        assertNotNull(claimed.getClaimToken());
        assertEquals(1, claimed.getAttemptCount());
        now.set(now.get().plusSeconds(31));
        var restarted = new AlertNotificationDispatcher(deliveries, mock(RealtimeEventPublisher.class), client, recipients,
                database.manager(), now::get, maxAttempts);
        assertEquals(maxAttempts == 1 ? "DEAD_LETTER" : "DELIVERED", dispatch(restarted, row));
        assertEquals(maxAttempts, deliveries.selectById(row.getId()).getAttemptCount());
        assertNull(deliveries.selectById(row.getId()).getClaimToken());
        assertNull(dispatch(restarted, row), "终态任务不应再次进入外送");
        verify(client, times(maxAttempts)).sendPayload(any(), any(), eq(outboundKey(row)));
        deliveries.deleteById(row.getId());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ALERT", "ALERT_DIGEST"})
    void lostWorkersConsumeAttemptBudgetAndCannotSendAfterItIsExhausted(String type) throws Exception {
        var database = deliveryDatabase();
        var deliveries = database.deliveries();
        var now = new AtomicReference<>(LocalDateTime.of(2026, 11, 21, 12, 0));
        var row = retryableDelivery(now.get());
        row.setNotificationType(type);
        deliveries.insert(row);
        var client = mock(AlertNotificationChannelClient.class);
        when(client.sendPayload(any(), any(), any())).thenThrow(new AssertionError("synthetic worker loss after claim"));
        var dispatcher = new AlertNotificationDispatcher(deliveries, mock(RealtimeEventPublisher.class), client, recipientAccess(),
                database.manager(), now::get, 2);
        for (int attempt = 1; attempt <= 2; attempt++) {
            assertThrows(AssertionError.class, () -> dispatch(dispatcher, row));
            assertEquals(attempt, deliveries.selectById(row.getId()).getAttemptCount());
            now.set(now.get().plusSeconds(31));
        }
        assertEquals("DEAD_LETTER", dispatch(dispatcher, row));
        var exhausted = deliveries.selectById(row.getId());
        assertEquals("DEAD_LETTER", exhausted.getDeliveryStatus());
        assertEquals(2, exhausted.getAttemptCount());
        assertNull(exhausted.getClaimToken());
        assertNull(exhausted.getNextAttemptAt());
        verify(client, times(2)).sendPayload(any(), any(), any());
        deliveries.deleteById(row.getId());
    }

    private String dispatch(AlertNotificationDispatcher dispatcher, AlertNotificationDelivery row) {
        if (AlertNotificationDelivery.TYPE_ALERT_DIGEST.equals(row.getNotificationType())) {
            return dispatcher.dispatchDigest(row.getId());
        }
        var result = dispatcher.retryFailedDeliveries(1L, 42L, 1);
        if (Integer.valueOf(1).equals(result.get("delivered"))) return "DELIVERED";
        if (Integer.valueOf(1).equals(result.get("deadLettered"))) return "DEAD_LETTER";
        return null;
    }

    private String outboundKey(AlertNotificationDelivery row) {
        return row.getIdempotencyKey() + (AlertNotificationDelivery.TYPE_ALERT_DIGEST.equals(row.getNotificationType())
                ? ":t1:u42" : "");
    }

    @Test
    void interruptedLifecycleIsRecoveredUnderTheSameIdAndOldOwnerCannotPublish() throws Exception {
        var database = deliveryDatabase();
        var now = new AtomicReference<>(LocalDateTime.of(2026, 11, 21, 12, 0));
        var properties = new StorageGovernanceProperties();
        properties.setLifecycleLeaseMs(1000);
        var brokenSnapshots = mock(StorageUsageSnapshotMapper.class, delegatesTo(database.snapshots()));
        doThrow(new DataAccessResourceFailureException("synthetic snapshot write failure"))
                .when(brokenSnapshots).insert(any(StorageUsageSnapshot.class));
        var firstStore = new StorageLifecycleJobStore(database.runs(), brokenSnapshots, database.manager(), properties, now::get);
        var policies = mock(DataRetentionPolicyMapper.class);
        when(policies.selectList(any())).thenReturn(List.of(DataRetentionPolicy.builder()
                .layer("CLICKHOUSE_KLINE_DATA").ttlDays(30).enabled(1).build()));
        var external = mock(JdbcTemplate.class);
        var jdbc = new JdbcTemplate(database.manager().getDataSource());
        when(external.update(anyString(), any(Object.class))).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isSynchronizationActive());
            return 0;
        });
        var first = new StorageGovernanceService(policies, database.runs(), database.snapshots(), jdbc, external, properties, firstStore);
        assertThrows(DataAccessResourceFailureException.class,
                () -> first.triggerLifecycleJob("RETENTION_CYCLE", "manual", 333L, true, false));
        var run = database.runs().selectOne(new QueryWrapper<LifecycleJobRun>()
                .eq("created_by", 333L).eq("status", "RUNNING"));
        assertNotNull(run);
        assertNotNull(run.getClaimToken());
        assertEquals(1, run.getAttemptCount());
        var abandoned = new StorageLifecycleJobStore.Claim(run, run.getClaimToken());
        now.set(now.get().plusSeconds(2));
        var restartedStore = new StorageLifecycleJobStore(database.runs(), database.snapshots(), database.manager(), properties, now::get);
        var restarted = new StorageGovernanceService(policies, database.runs(), database.snapshots(), jdbc, external, properties, restartedStore);
        var recovered = restarted.recoverExpiredLifecycleJob();
        assertNotNull(recovered);
        assertEquals(run.getJobId(), recovered.getJobId());
        assertEquals("SUCCESS", recovered.getStatus());
        assertEquals(2, recovered.getAttemptCount());
        run.setStatus("FAILED");
        assertThrows(StorageLifecycleJobStore.OwnershipLostException.class, () -> firstStore.complete(abandoned, null));
        var finalRun = database.runs().selectById(run.getId());
        assertEquals("SUCCESS", finalRun.getStatus());
        assertEquals(2, finalRun.getAttemptCount());
        assertNull(finalRun.getClaimToken());
        assertNull(finalRun.getLeaseUntil());
        assertNull(restarted.recoverExpiredLifecycleJob());
        verify(external, times(2)).update(contains("SETTINGS mutations_sync = 1"), any(Object.class));
        database.runs().deleteById(run.getId());
    }

    @ParameterizedTest
    @CsvSource({"ALERT, WEBHOOK", "ALERT_DIGEST, EMAIL"})
    void dispatchReadsCurrentTenantFromMysqlBeforeSending(String type, String channel) throws Exception {
        var database = deliveryDatabase();
        User active = storedRecipient(database.users());
        User moved = storedRecipient(database.users());
        var now = LocalDateTime.of(2026, 8, 11, 12, 0);
        var allowed = queuedFor(active, type, channel, now);
        var stale = queuedFor(moved, type, channel, now);
        var received = new ConcurrentLinkedQueue<String>();
        var receiver = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        receiver.createContext("/deliver", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                received.add(Objects.toString(exchange.getRequestHeaders().getFirst("Idempotency-Key"), ""));
                exchange.sendResponseHeaders(204, -1);
            }
        });
        try {
            assertEquals(1, database.deliveries().insert(allowed));
            assertEquals(1, database.deliveries().insert(stale));
            assertEquals(stale.getTenantId(), database.users().selectById(moved.getId()).getTenantId());
            moved.setTenantId(stale.getTenantId() + 1);
            assertEquals(1, database.users().updateById(moved));

            receiver.start();
            var properties = new NotificationProperties();
            properties.channel(channel).setEnabled(true);
            properties.channel(channel).setUrl("http://127.0.0.1:" + receiver.getAddress().getPort() + "/deliver");
            var client = new AlertNotificationChannelClient(properties, new RestTemplateBuilder());
            var dispatcher = new AlertNotificationDispatcher(database.deliveries(), mock(RealtimeEventPublisher.class),
                    client, new AlertNotificationRecipientAccess(database.users()), database.manager(), () -> now,
                    properties.getMaxAttempts());

            String allowedKey = allowed.getIdempotencyKey();
            if (AlertNotificationDelivery.TYPE_ALERT_DIGEST.equals(type)) {
                dispatcher.dispatchDigest(stale.getId());
                dispatcher.dispatchDigest(allowed.getId());
                allowedKey += ":t" + active.getTenantId() + ":u" + active.getId();
            } else {
                dispatcher.retryFailedDeliveries(stale.getTenantId(), stale.getUserId(), 1);
                dispatcher.retryFailedDeliveries(allowed.getTenantId(), allowed.getUserId(), 1);
            }

            var skipped = database.deliveries().selectById(stale.getId());
            assertEquals("SKIPPED", skipped.getDeliveryStatus());
            assertEquals(AlertNotificationRecipientAccess.RECIPIENT_SCOPE_CHANGED, skipped.getRoutingReason());
            assertEquals(0, skipped.getAttemptCount());
            assertEquals("DELIVERED", database.deliveries().selectById(allowed.getId()).getDeliveryStatus());
            assertEquals(List.of(allowedKey), List.copyOf(received));
        } finally {
            receiver.stop(0);
            database.deliveries().delete(new QueryWrapper<AlertNotificationDelivery>()
                    .in("user_id", List.of(active.getId(), moved.getId())));
            database.users().deleteById(active.getId());
            database.users().deleteById(moved.getId());
        }
    }

    @Test
    void notificationHttpReadsAndWritesAreScopedToTheSignedInRecipient() throws Exception {
        var database = deliveryDatabase();
        long tenant = 71L;
        User owner = storedRecipient(database.users(), tenant);
        User peer = storedRecipient(database.users(), tenant);
        User foreign = storedRecipient(database.users(), tenant + 1);
        var userIds = List.of(owner.getId(), peer.getId(), foreign.getId());
        var now = LocalDateTime.of(2026, 8, 11, 12, 0);
        String channel = AlertNotificationRoutingService.CHANNEL_IN_APP_WEBSOCKET;
        String type = AlertNotificationDelivery.TYPE_ALERT;
        var owned = queuedFor(owner, type, channel, now);
        var peerDelivery = queuedFor(peer, type, channel, now);
        var foreignDelivery = queuedFor(foreign, type, channel, now);
        var previousTenant = queuedFor(owner, type, channel, now);
        // 账户迁移前入队的通知仍记录原租户。
        previousTenant.setTenantId(foreign.getTenantId());
        var sharedRule = AlertNotificationRule.builder().tenantId(tenant).name("scope-" + UUID.randomUUID())
                .channel("WEBHOOK").build();

        var security = new SecurityConfigProperties();
        security.getJwt().setSecret(UUID.randomUUID().toString());
        var tokens = new JwtTokenProvider(security);
        var jwt = new JwtAuthenticationFilter(new JwtAccessAuthentication(
                tokens, mock(JwtRevocationService.class), database.users(), database.roles()));
        var publisher = mock(RealtimeEventPublisher.class);
        when(publisher.pushToUser(eq(tenant), eq(owner.getId().longValue()), any())).thenReturn(true);
        var channels = mock(AlertNotificationChannelClient.class);
        var dispatcher = new AlertNotificationDispatcher(database.deliveries(), publisher, channels,
                new AlertNotificationRecipientAccess(database.users()), database.manager(), () -> now, 3);
        var routing = new AlertNotificationRoutingService(database.deliveries(), database.rules(),
                database.preferences(), database.users(), dispatcher, channels, () -> now);
        var http = MockMvcBuilders.standaloneSetup(new AlertNotificationController(routing))
                .setControllerAdvice(new GlobalExceptionHandler())
                .addFilters(new SecurityContextHolderFilter(new RequestAttributeSecurityContextRepository()), jwt)
                .build();
        String ownerToken = bearer(tokens, owner);
        String peerToken = bearer(tokens, peer);
        String foreignToken = bearer(tokens, foreign);
        String path = "/api/alerts/notifications";
        try {
            for (var row : List.of(owned, peerDelivery, foreignDelivery, previousTenant)) {
                assertEquals(1, database.deliveries().insert(row));
            }
            assertEquals(1, database.rules().insert(sharedRule));
            http.perform(post(path + "/rules").header(HttpHeaders.AUTHORIZATION, ownerToken)
                    .contentType(MediaType.APPLICATION_JSON).content("""
                            {"name":"personal","channel":"WEBHOOK"}
                            """))
                    .andExpect(status().isOk());
            var ownerRule = database.rules().selectOne(new QueryWrapper<AlertNotificationRule>()
                    .eq("tenant_id", tenant).eq("user_id", owner.getId()).eq("name", "personal"));
            assertNotNull(ownerRule);
            http.perform(get(path + "/overview").header(HttpHeaders.AUTHORIZATION, ownerToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.deliveries[*].idempotencyKey", containsInAnyOrder(owned.getIdempotencyKey())))
                    .andExpect(jsonPath("$.data.rules[*].name", containsInAnyOrder("personal", sharedRule.getName())));
            http.perform(get(path + "/overview").header(HttpHeaders.AUTHORIZATION, peerToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.deliveries[*].idempotencyKey", containsInAnyOrder(peerDelivery.getIdempotencyKey())));
            http.perform(get(path + "/overview").header(HttpHeaders.AUTHORIZATION, foreignToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.deliveries[*].idempotencyKey", containsInAnyOrder(foreignDelivery.getIdempotencyKey())));
            http.perform(get(path + "/rules").header(HttpHeaders.AUTHORIZATION, peerToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data[*].name", containsInAnyOrder(sharedRule.getName())));
            http.perform(get(path + "/rules").header(HttpHeaders.AUTHORIZATION, foreignToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data").isEmpty());

            http.perform(post(path + "/retry-failed").header(HttpHeaders.AUTHORIZATION, ownerToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.scanned").value(1))
                    .andExpect(jsonPath("$.data.delivered").value(1));
            verify(publisher).pushToUser(eq(tenant), eq(owner.getId().longValue()), any());
            verifyNoMoreInteractions(publisher);
            for (var row : List.of(peerDelivery, foreignDelivery, previousTenant)) {
                var untouched = database.deliveries().selectById(row.getId());
                assertEquals("FAILED", untouched.getDeliveryStatus());
                assertEquals(0, untouched.getAttemptCount());
            }

            String updateRule = "{\"id\":" + ownerRule.getId() + ",\"name\":\"renamed\",\"channel\":\"WEBHOOK\"}";
            for (String outsider : List.of(peerToken, foreignToken)) {
                http.perform(put(path + "/{id}/read", owned.getId()).header(HttpHeaders.AUTHORIZATION, outsider))
                        .andExpect(status().isNotFound());
                http.perform(post(path + "/rules").header(HttpHeaders.AUTHORIZATION, outsider)
                        .contentType(MediaType.APPLICATION_JSON).content(updateRule))
                        .andExpect(status().isForbidden());
                http.perform(delete(path + "/rules/{id}", ownerRule.getId())
                        .header(HttpHeaders.AUTHORIZATION, outsider)).andExpect(status().isNotFound());
            }
            assertEquals("DELIVERED", database.deliveries().selectById(owned.getId()).getDeliveryStatus());
            assertEquals("personal", database.rules().selectById(ownerRule.getId()).getName());
            http.perform(put(path + "/{id}/read", owned.getId()).header(HttpHeaders.AUTHORIZATION, ownerToken))
                    .andExpect(status().isOk());
            assertEquals("READ", database.deliveries().selectById(owned.getId()).getDeliveryStatus());
            http.perform(post(path + "/rules").header(HttpHeaders.AUTHORIZATION, ownerToken)
                    .contentType(MediaType.APPLICATION_JSON).content(updateRule))
                    .andExpect(status().isOk());
            assertEquals("renamed", database.rules().selectById(ownerRule.getId()).getName());
            http.perform(delete(path + "/rules/{id}", ownerRule.getId()).header(HttpHeaders.AUTHORIZATION, ownerToken))
                    .andExpect(status().isOk());
            assertNull(database.rules().selectById(ownerRule.getId()));
        } finally {
            database.deliveries().delete(new QueryWrapper<AlertNotificationDelivery>().in("user_id", userIds));
            database.rules().delete(new QueryWrapper<AlertNotificationRule>().in("user_id", userIds)
                    .or().eq("name", sharedRule.getName()));
            userIds.forEach(database.users()::deleteById);
        }
    }

    private static String bearer(JwtTokenProvider tokens, User user) {
        return "Bearer " + tokens.createAccessToken(AuthUserProfile.builder().userId(user.getId())
                .tenantId(user.getTenantId()).username(user.getUsername()).roles(List.of("ROLE_USER")).build());
    }

    private static User storedRecipient(UserMapper users) {
        return storedRecipient(users, 1L);
    }

    private static User storedRecipient(UserMapper users, long tenantId) {
        var account = User.builder().tenantId(tenantId).username("dispatch-scope-" + UUID.randomUUID())
                .passwordHash("no-login-test-fixture").status(1).build();
        assertEquals(1, users.insert(account));
        return account;
    }

    private static AlertNotificationDelivery queuedFor(User account, String type, String channel, LocalDateTime now) {
        return AlertNotificationDelivery.builder().tenantId(account.getTenantId()).userId(account.getId())
                .username(account.getUsername()).notificationType(type).channel(channel).deliveryStatus("FAILED")
                .payloadJson("{\"message\":\"synthetic\"}").idempotencyKey("scope-" + UUID.randomUUID())
                .attemptCount(0).createdAt(now).updatedAt(now).build();
    }

    private record DeliveryDatabase(AlertNotificationDeliveryMapper deliveries, DataSourceTransactionManager manager,
            LifecycleJobRunMapper runs, StorageUsageSnapshotMapper snapshots, UserMapper users,
            AlertNotificationRuleMapper rules, UserSymbolPreferenceMapper preferences, RoleMapper roles) {}

    private DeliveryDatabase deliveryDatabase() throws Exception {
        var dataSource = new DriverManagerDataSource(System.getProperty("test.alert.mysql.url"),
                System.getProperty("test.alert.mysql.user", "root"), System.getProperty("test.alert.mysql.password"));
        Flyway.configure().dataSource(dataSource).locations("filesystem:"
                + Path.of("..", "docker", "mysql", "migrations").toAbsolutePath()).load().migrate();
        var config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        config.setCacheEnabled(false);
        config.addMapper(AlertNotificationDeliveryMapper.class);
        config.addMapper(AlertNotificationRuleMapper.class);
        config.addMapper(UserSymbolPreferenceMapper.class);
        config.addMapper(RoleMapper.class);
        config.addMapper(LifecycleJobRunMapper.class);
        config.addMapper(StorageUsageSnapshotMapper.class);
        config.addMapper(UserMapper.class);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(dataSource);
        factory.setConfiguration(config);
        var session = new SqlSessionTemplate(factory.getObject());
        return new DeliveryDatabase(session.getMapper(AlertNotificationDeliveryMapper.class), new DataSourceTransactionManager(dataSource),
                session.getMapper(LifecycleJobRunMapper.class), session.getMapper(StorageUsageSnapshotMapper.class),
                session.getMapper(UserMapper.class), session.getMapper(AlertNotificationRuleMapper.class),
                session.getMapper(UserSymbolPreferenceMapper.class), session.getMapper(RoleMapper.class));
    }

    private AlertNotificationRecipientAccess recipientAccess() {
        var users = mock(UserMapper.class);
        when(users.selectById(42L)).thenReturn(User.builder().id(42L).tenantId(1L).username("claim-test").status(1).build());
        return new AlertNotificationRecipientAccess(users);
    }

    private AlertNotificationDelivery retryableDelivery(LocalDateTime now) {
        return AlertNotificationDelivery.builder().tenantId(1L).userId(42L).username("claim-test")
                .alertId("claim-" + UUID.randomUUID()).symbol("TEST-USDT").severity("HIGH")
                .notificationType(AlertNotificationDelivery.TYPE_ALERT).channel("WEBHOOK")
                .deliveryStatus("FAILED").payloadJson("{\"message\":\"synthetic\"}")
                .idempotencyKey("claim-" + UUID.randomUUID()).attemptCount(0).createdAt(now).updatedAt(now).build();
    }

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
