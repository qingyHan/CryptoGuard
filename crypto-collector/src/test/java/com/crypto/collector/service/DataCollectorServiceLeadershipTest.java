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
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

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
    private RedisTemplate<String, Object> redisTemplate;

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ValueOperations<String, Object> valueOperations;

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
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        lenient().when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        lenient().when(valueOperations.get("control:collector:dq:remediation:current")).thenReturn(Map.of());

        service = new DataCollectorService(
                okxApiProperties,
                binanceProperties,
                bybitProperties,
                binanceEndpointManager,
                sourceHealthService,
                symbolMappingClient,
                tradeEventProcessor,
                redisTemplate,
                stringRedisTemplate,
                null);
        ReflectionTestUtils.setField(service, "leadershipEnabled", true);
    }

    @AfterEach
    void tearDown() {
        if (service != null) {
            service.shutdown();
        }
    }

    @Test
    void reconcileLeadershipOnceShouldAcquireLeadershipAndStartCollectorRuntime() {
        when(stringValueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        service.reconcileLeadershipOnce();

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
    void reconcileLeadershipOnceShouldEnterStandbyAndStopRuntimeWhenRenewLosesOwnership() {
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
        service.reconcileLeadershipOnce();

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
