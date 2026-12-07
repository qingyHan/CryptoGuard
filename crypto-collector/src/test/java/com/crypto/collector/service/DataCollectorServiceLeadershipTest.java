package com.crypto.collector.service;

import com.crypto.collector.config.BinanceProperties;
import com.crypto.collector.config.BybitProperties;
import com.crypto.collector.config.OkxApiProperties;
import com.crypto.collector.client.OkxWebSocketClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.java_websocket.enums.ReadyState;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;

@ExtendWith(MockitoExtension.class)
class DataCollectorServiceLeadershipTest {

    @Test
    @SuppressWarnings("unchecked")
    void connectionStatusShouldCountOnlyDistinctOpenClients() {
        OkxWebSocketClient openClient = mock(OkxWebSocketClient.class);
        OkxWebSocketClient closedClient = mock(OkxWebSocketClient.class);
        when(openClient.isOpen()).thenReturn(true);
        when(closedClient.isOpen()).thenReturn(false);
        when(openClient.getReadyState()).thenReturn(ReadyState.OPEN);
        when(closedClient.getReadyState()).thenReturn(ReadyState.CLOSED);

        Map<String, OkxWebSocketClient> clients =
                (Map<String, OkxWebSocketClient>) ReflectionTestUtils.getField(service, "clientMap");
        Assertions.assertNotNull(clients);
        clients.put("BTC-USDT", openClient);
        clients.put("ETH-USDT", openClient);
        clients.put("SOL-USDT", closedClient);

        Map<String, Object> status = service.getConnectionStatus();

        Assertions.assertEquals(1, status.get("totalConnections"));
        Assertions.assertEquals(1, status.get("okxConnectionGroups"));
        Assertions.assertEquals(3, status.get("okxSymbolCount"));
        Assertions.assertEquals(
                Map.of(
                        "outcome", "never_applied",
                        "runtimeConsistent", true,
                        "desiredApplied", false,
                        "originalFailureStage", "",
                        "rollbackFailureStage", "",
                        "observedAt", 0L),
                status.get("loadProfileApply"));
    }

    @Mock
    private BinanceEndpointManager binanceEndpointManager;

    @Mock
    private SourceHealthService sourceHealthService;

    @Mock
    private SymbolMappingClient symbolMappingClient;

    @Mock
    private TradeEventProcessor tradeEventProcessor;

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ValueOperations<String, String> stringValueOperations;

    private DataCollectorService service;

    @BeforeEach
    void setUp() {
        OkxApiProperties okxApiProperties = new OkxApiProperties();
        okxApiProperties.setSymbols(List.of());

        BinanceProperties binanceProperties = new BinanceProperties();
        binanceProperties.setEnabled(false);
        binanceProperties.setSymbols(List.of());

        BybitProperties bybitProperties = new BybitProperties();
        bybitProperties.setEnabled(false);
        bybitProperties.setSymbols(List.of());

        lenient().when(tradeEventProcessor.getMessageCount()).thenReturn(new AtomicLong());
        lenient().when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);

        service = new DataCollectorService(
                okxApiProperties,
                binanceProperties,
                bybitProperties,
                binanceEndpointManager,
                sourceHealthService,
                symbolMappingClient,
                tradeEventProcessor,
                stringRedisTemplate,
                CollectorLoadProfileMetrics.noop());
        ReflectionTestUtils.setField(service, "leadershipEnabled", true);
    }

    @AfterEach
    void tearDown() {
        if (service != null) {
            service.shutdown();
        }
    }

    @Test
    void reconcileLeadershipOnceShouldAcquireLeadershipAndStartCollectorRuntime() throws Exception {
        when(stringValueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        service.reconcileLeadershipOnce();
        awaitRuntimeWorker();

        AtomicBoolean runtimeActive = (AtomicBoolean) ReflectionTestUtils.getField(service, "collectorRuntimeActive");
        AtomicBoolean leadershipActive = (AtomicBoolean) ReflectionTestUtils.getField(service, "leadershipActive");
        AtomicReference<?> leadershipStatus =
                (AtomicReference<?>) ReflectionTestUtils.getField(service, "leadershipStatus");

        Assertions.assertTrue(runtimeActive.get());
        Assertions.assertTrue(leadershipActive.get());
        Assertions.assertEquals("LEADER", leadershipStatus.get());

        Map<String, Object> status = service.getConnectionStatus();
        Assertions.assertEquals("LEADER", status.get("collectorRole"));
        Assertions.assertEquals(Boolean.TRUE, status.get("collectorRuntimeActive"));
    }

    @Test
    void reconcileLeadershipOnceShouldEnterStandbyAndStopRuntimeWhenRenewLosesOwnership() throws Exception {
        when(stringValueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(stringRedisTemplate.execute(
                org.mockito.ArgumentMatchers.<org.springframework.data.redis.core.script.RedisScript<Long>>any(),
                org.mockito.ArgumentMatchers.<List<String>>any(),
                any(),
                any(),
                any())).thenReturn(0L);
        when(stringValueOperations.get("control:collector:leadership:lock"))
                .thenReturn("peer-node|peer-run|1000|2000");

        service.reconcileLeadershipOnce();
        awaitRuntimeWorker();
        service.reconcileLeadershipOnce();
        awaitRuntimeWorker();

        AtomicBoolean runtimeActive = (AtomicBoolean) ReflectionTestUtils.getField(service, "collectorRuntimeActive");
        AtomicReference<?> leadershipStatus =
                (AtomicReference<?>) ReflectionTestUtils.getField(service, "leadershipStatus");

        Assertions.assertFalse(runtimeActive.get());
        Assertions.assertEquals("STANDBY", leadershipStatus.get());

        Map<String, Object> status = service.getConnectionStatus();
        Assertions.assertEquals("STANDBY", status.get("collectorRole"));
        Assertions.assertEquals("peer-node", status.get("observedLeaderInstanceId"));
    }

    @Test
    void slowStartupMustNotBlockRenewalAndHeartbeatsMustNotRepeatStartup() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            Assertions.assertTrue(release.await(5, TimeUnit.SECONDS));
            return null;
        }).when(symbolMappingClient).refreshMappings();
        when(stringValueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(stringRedisTemplate.execute(
                org.mockito.ArgumentMatchers.<org.springframework.data.redis.core.script.RedisScript<Long>>any(),
                org.mockito.ArgumentMatchers.<List<String>>any(), any(), any(), any())).thenReturn(1L);
        try {
            Assertions.assertTimeoutPreemptively(Duration.ofSeconds(1), service::reconcileLeadershipOnce);
            Assertions.assertTrue(entered.await(2, TimeUnit.SECONDS));
            for (int i = 0; i < 20; i++) {
                Assertions.assertTimeoutPreemptively(Duration.ofSeconds(1), service::reconcileLeadershipOnce);
            }
            verify(stringRedisTemplate, times(20)).execute(
                    org.mockito.ArgumentMatchers.<org.springframework.data.redis.core.script.RedisScript<Long>>any(),
                    org.mockito.ArgumentMatchers.<List<String>>any(), any(), any(), any());
            Assertions.assertEquals("LEADER", service.getConnectionStatus().get("leadershipStatus"));
            Assertions.assertEquals(false, service.getConnectionStatus().get("collectorRuntimeActive"));
        } finally {
            release.countDown();
        }
        awaitRuntimeWorker();
        verify(symbolMappingClient, times(1)).refreshMappings();
        Assertions.assertEquals(true, service.getConnectionStatus().get("collectorRuntimeActive"));
    }

    @Test
    void lostAndReacquiredLeaseMustDiscardBlockedStartupBeforeStartingNewGeneration() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            Assertions.assertTrue(release.await(5, TimeUnit.SECONDS));
            return null;
        }).when(symbolMappingClient).refreshMappings();
        when(stringValueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        try {
            Assertions.assertTimeoutPreemptively(Duration.ofSeconds(1), service::reconcileLeadershipOnce);
            Assertions.assertTrue(entered.await(2, TimeUnit.SECONDS));
            // 未配置 Lua 返回值即续租失败；旧启动还在映射读取中。
            Assertions.assertTimeoutPreemptively(Duration.ofSeconds(1), service::reconcileLeadershipOnce);
            Assertions.assertEquals(false, service.getConnectionStatus().get("isLeader"));
            Assertions.assertTimeoutPreemptively(Duration.ofSeconds(1), service::reconcileLeadershipOnce);
            Assertions.assertEquals(false, service.getConnectionStatus().get("collectorRuntimeActive"));
        } finally {
            release.countDown();
        }
        awaitRuntimeWorker();
        verify(symbolMappingClient, times(2)).refreshMappings();
        Assertions.assertEquals(true, service.getConnectionStatus().get("isLeader"));
    }

    @Test
    void lostLeaseMustNeverActivateBlockedStartup() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            Assertions.assertTrue(release.await(5, TimeUnit.SECONDS));
            return null;
        }).when(symbolMappingClient).refreshMappings();
        when(stringValueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        try {
            Assertions.assertTimeoutPreemptively(Duration.ofSeconds(1), service::reconcileLeadershipOnce);
            Assertions.assertTrue(entered.await(2, TimeUnit.SECONDS));
            Assertions.assertTimeoutPreemptively(Duration.ofSeconds(1), service::reconcileLeadershipOnce);
        } finally {
            release.countDown();
        }
        awaitRuntimeWorker();
        Assertions.assertEquals(false, service.getConnectionStatus().get("collectorRuntimeActive"));
        Assertions.assertNull(ReflectionTestUtils.getField(service, "monitorDaemon"));
    }

    private void awaitRuntimeWorker() throws InterruptedException {
        Thread worker = (Thread) ReflectionTestUtils.getField(service, "runtimeLifecycleThread");
        Assertions.assertNotNull(worker);
        worker.join(3_000L);
        Assertions.assertFalse(worker.isAlive(), "运行时协调任务未完成");
    }

    @Test
    void malformedStartupControlPreventsCollectionAndTheNextHeartbeatRetriesAfterRecovery() throws Exception {
        ReflectionTestUtils.setField(service, "externalRemediationEnabled", true);
        when(stringValueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(stringRedisTemplate.execute(
                org.mockito.ArgumentMatchers.<org.springframework.data.redis.core.script.RedisScript<Long>>any(),
                org.mockito.ArgumentMatchers.<List<String>>any(), any(), any(), any())).thenReturn(1L);
        when(stringValueOperations.get("control:collector:dq:remediation:current")).thenReturn("{}");
        service.reconcileLeadershipOnce();
        awaitRuntimeWorker();
        Assertions.assertEquals(false, service.getConnectionStatus().get("collectorRuntimeActive"));
        Assertions.assertTrue(service.getActiveOkxSymbols().isEmpty());
        org.mockito.Mockito.verify(symbolMappingClient, org.mockito.Mockito.never()).refreshMappings();
        when(stringValueOperations.get("control:collector:dq:remediation:current")).thenReturn(null);
        service.reconcileLeadershipOnce();
        awaitRuntimeWorker();
        Assertions.assertEquals(true, service.getConnectionStatus().get("collectorRuntimeActive"));
        verify(symbolMappingClient).refreshMappings();
        Assertions.assertEquals(true, ((Map<?, ?>) service.getConnectionStatus().get("loadProfileApply")).get("desiredApplied"));
    }

    @Test
    void aStatusReadAcrossRestartCannotConfirmAnOldSuccessfulApplicationAsTheNewRuntime() throws Exception {
        when(stringValueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(stringRedisTemplate.execute(
                org.mockito.ArgumentMatchers.<org.springframework.data.redis.core.script.RedisScript<Long>>any(),
                org.mockito.ArgumentMatchers.<List<String>>any(), any(), any(), any())).thenReturn(0L);
        service.reconcileLeadershipOnce();
        awaitRuntimeWorker();
        CountDownLatch observationTaken = new CountDownLatch(1);
        CountDownLatch returnStatus = new CountDownLatch(1);
        AtomicBoolean blockOnce = new AtomicBoolean(true);
        when(tradeEventProcessor.getMessageCount()).thenAnswer(call -> {
            if (blockOnce.compareAndSet(true, false)) {
                observationTaken.countDown();
                Assertions.assertTrue(returnStatus.await(5, TimeUnit.SECONDS));
            }
            return new AtomicLong();
        });
        try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var oldRequest = executor.submit(service::getConnectionStatus);
            try {
                Assertions.assertTrue(observationTaken.await(5, TimeUnit.SECONDS));
                service.reconcileLeadershipOnce();
                awaitRuntimeWorker();
                when(symbolMappingClient.getSourceSymbols("okx")).thenReturn(List.of("BTC-USDT"));
                var factory = mock(DataCollectorService.OkxClientFactory.class);
                when(factory.create(any(java.net.URI.class), org.mockito.ArgumentMatchers.anyList(), any()))
                        .thenThrow(new IllegalStateException("synthetic unavailable connection"));
                ReflectionTestUtils.setField(service, "okxClientFactory", factory);
                var properties = (OkxApiProperties) ReflectionTestUtils.getField(service, "okxApiProperties");
                Assertions.assertNotNull(properties);
                properties.setWsUrl("wss://okx.test/ws");
                service.reconcileLeadershipOnce();
                awaitRuntimeWorker();
                var current = service.getConnectionStatus();
                Assertions.assertEquals(true, current.get("collectorRuntimeActive"));
                Assertions.assertEquals(false, ((Map<?, ?>) current.get("loadProfileApply")).get("desiredApplied"));
                returnStatus.countDown();
                var previous = oldRequest.get(3, TimeUnit.SECONDS);
                Assertions.assertEquals(true, ((Map<?, ?>) previous.get("loadProfileApply")).get("desiredApplied"));
                Assertions.assertEquals(true, previous.get("collectorRuntimeActive"));
                Assertions.assertEquals(false, previous.get("loadProfileObservationCurrent"));
            } finally {
                returnStatus.countDown();
            }
        }
    }

    @Test
    void failedStartupMustRemainFencedAndRecoverOnNextHeartbeat() throws Exception {
        org.mockito.Mockito.doThrow(new IllegalStateException("mapping unavailable"))
                .doNothing().when(symbolMappingClient).refreshMappings();
        when(stringValueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(stringRedisTemplate.execute(
                org.mockito.ArgumentMatchers.<org.springframework.data.redis.core.script.RedisScript<Long>>any(),
                org.mockito.ArgumentMatchers.<List<String>>any(), any(), any(), any())).thenReturn(1L);
        service.reconcileLeadershipOnce();
        awaitRuntimeWorker();
        Assertions.assertEquals(false, service.getConnectionStatus().get("isLeader"));
        service.reconcileLeadershipOnce();
        awaitRuntimeWorker();
        verify(symbolMappingClient, times(2)).refreshMappings();
        Assertions.assertEquals(true, service.getConnectionStatus().get("isLeader"));
    }

    @Test
    void shutdownMustInterruptBlockedStartupWithoutActivatingRuntime() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return null;
        }).when(symbolMappingClient).refreshMappings();
        when(stringValueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        try {
            service.reconcileLeadershipOnce();
            Assertions.assertTrue(entered.await(2, TimeUnit.SECONDS));
            Assertions.assertTimeoutPreemptively(Duration.ofSeconds(2), service::shutdown);
        } finally {
            release.countDown();
        }
        awaitRuntimeWorker();
        Assertions.assertEquals(false, service.getConnectionStatus().get("isLeader"));
        Assertions.assertNull(ReflectionTestUtils.getField(service, "monitorDaemon"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void tradeGateUsesCurrentOwnershipWithoutWaitingForOtherConnections() {
        CollectorLeadershipCoordinator coordinator = mock(CollectorLeadershipCoordinator.class);
        when(coordinator.getLeadershipRunId()).thenReturn("run");
        when(coordinator.isLeadershipActive()).thenReturn(true);
        when(coordinator.getLeadershipStatus()).thenReturn("LEADER");
        when(coordinator.getLeadershipReason()).thenReturn("test");
        service.setLeadershipCoordinator(coordinator);
        service.init();
        org.mockito.ArgumentCaptor<java.util.function.Supplier<Boolean>> gate = org.mockito.ArgumentCaptor.forClass(java.util.function.Supplier.class);
        verify(tradeEventProcessor).setLeadershipGate(gate.capture(), any(), any());
        AtomicBoolean active = (AtomicBoolean) ReflectionTestUtils.getField(service, "leadershipActive");
        AtomicLong generation = (AtomicLong) ReflectionTestUtils.getField(service, "leadershipGeneration");
        active.set(true);
        generation.set(7L);
        ReflectionTestUtils.setField(service, "runtimeGeneration", 7L);
        Assertions.assertEquals(false, service.getConnectionStatus().get("collectorRuntimeActive"));
        Assertions.assertTrue(gate.getValue().get(), "当前代次已连接的数据源无需等待其他源握手");
        java.util.function.Consumer<com.crypto.common.entity.TradeEvent> connectionCallback =
                ReflectionTestUtils.invokeMethod(service, "tradeConsumerForCurrentRuntime");
        generation.set(8L);
        Assertions.assertFalse(gate.getValue().get(), "旧运行代次不能借用新所有权");
        com.crypto.common.entity.TradeEvent event = new com.crypto.common.entity.TradeEvent();
        connectionCallback.accept(event);
        verify(tradeEventProcessor).process(event, 7L);
        active.set(false);
        Assertions.assertFalse(gate.getValue().get());
    }

    @Test
    void statusAndRuntimeGateMustExpireWithoutWaitingForStatusCallback() throws Exception {
        AtomicLong clock = new AtomicLong();
        service.setLeadershipCoordinator(new CollectorLeadershipCoordinator(stringRedisTemplate, clock::get));
        when(stringValueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        service.reconcileLeadershipOnce();
        awaitRuntimeWorker();
        Assertions.assertEquals(true, service.getConnectionStatus().get("isLeader"));
        clock.set(TimeUnit.SECONDS.toNanos(30));
        Map<String, Object> status = service.getConnectionStatus();
        Assertions.assertEquals(false, status.get("isLeader"));
        Assertions.assertEquals(false, status.get("collectorRuntimeActive"));
        Assertions.assertEquals("STANDBY", status.get("collectorRole"));
        Assertions.assertEquals("lease-expired", status.get("leadershipReason"));
    }

    @Test
    void leadershipLeaseShouldParseStoredToken() {
        CollectorLeadershipLease.LeadershipLockPayload payload =
                CollectorLeadershipLease.parseToken("collector-a|run-7|1000|2000");

        Assertions.assertNotNull(payload);
        Assertions.assertEquals("collector-a", payload.instanceId());
        Assertions.assertEquals("run-7", payload.runId());
        Assertions.assertEquals(1000L, payload.acquiredAtMs());
        Assertions.assertEquals(2000L, payload.updatedAtMs());
    }
}
