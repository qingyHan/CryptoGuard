package com.crypto.collector.service;

import com.crypto.collector.config.BinanceProperties;
import com.crypto.collector.config.BybitProperties;
import com.crypto.collector.config.OkxApiProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicLong;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CollectorMonitorDaemonTest {

    @Mock
    private SourceHealthService sourceHealthService;

    @Mock
    private SymbolMappingClient symbolMappingClient;

    @Mock
    private BinanceEndpointManager binanceEndpointManager;

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Mock
    private CollectorMonitorDaemon.ReconnectDelegate reconnectDelegate;

    private CollectorMonitorDaemon monitorDaemon;

    @BeforeEach
    void setUp() {
        OkxApiProperties okxApiProperties = new OkxApiProperties();
        BinanceProperties binanceProperties = new BinanceProperties();
        binanceProperties.setEnabled(false);
        BybitProperties bybitProperties = new BybitProperties();
        bybitProperties.setEnabled(false);

        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        lenient().when(reconnectDelegate.getActiveOkxSymbols()).thenReturn(List.of("BTC-USDT"));
        lenient().when(reconnectDelegate.getActiveBinanceSymbols()).thenReturn(List.of());
        lenient().when(reconnectDelegate.getActiveBybitSymbols()).thenReturn(List.of());
        lenient().when(reconnectDelegate.resolveOkxReconnectGroup("BTC-USDT")).thenReturn(List.of("BTC-USDT"));
        lenient().when(reconnectDelegate.resolveBinanceReconnectGroup(anyString())).thenReturn(List.of());
        lenient().when(reconnectDelegate.isOkxClientOpen("BTC-USDT")).thenReturn(true);
        lenient().when(reconnectDelegate.isOkxClientClosed("BTC-USDT")).thenReturn(false);
        lenient().when(symbolMappingClient.mapStdSymbol("okx", "BTC-USDT")).thenReturn("BTC-USDT");

        monitorDaemon = new CollectorMonitorDaemon(
                okxApiProperties,
                binanceProperties,
                bybitProperties,
                sourceHealthService,
                symbolMappingClient,
                binanceEndpointManager,
                redisTemplate,
                reconnectDelegate,
                new AtomicLong(0),
                120_000L);
    }

    @Test
    void checkAndReconnectShouldNotReconnectWhenOnlyFreshGlobalHeartbeatExists() throws Exception {
        long freshTs = System.currentTimeMillis();
        when(valueOperations.get(anyString())).thenAnswer(invocation -> {
            String key = invocation.getArgument(0, String.class);
            return Map.of(
                    "monitor:source:last_seen:okx", String.valueOf(freshTs)
            ).get(key);
        });

        monitorDaemon.checkAndReconnect();

        verify(sourceHealthService).refreshExpectedSourceCoverageBaseline(List.of("BTC-USDT"), List.of(), List.of());
        verify(reconnectDelegate, never()).reconnectOkx(anyString());
    }

    @Test
    void checkAndReconnectShouldReconnectWhenSymbolHeartbeatIsTrulyStale() throws Exception {
        long staleTs = System.currentTimeMillis() - 180_000L;
        when(valueOperations.get(anyString())).thenAnswer(invocation -> {
            String key = invocation.getArgument(0, String.class);
            return Map.of(
                    "monitor:source:last_seen:okx:BTC-USDT", String.valueOf(staleTs),
                    "monitor:source:last_seen:okx", String.valueOf(System.currentTimeMillis())
            ).get(key);
        });

        monitorDaemon.checkAndReconnect();

        verify(reconnectDelegate).reconnectOkx("BTC-USDT");
    }

    @Test
    void checkAndReconnectShouldAttemptOnlyOneReconnectPerOkxGroupWithinSingleCycle() throws Exception {
        long staleTs = System.currentTimeMillis() - 180_000L;
        when(reconnectDelegate.getActiveOkxSymbols()).thenReturn(List.of("BTC-USDT", "ETH-USDT"));
        when(reconnectDelegate.resolveOkxReconnectGroup("BTC-USDT")).thenReturn(List.of("BTC-USDT", "ETH-USDT"));
        when(reconnectDelegate.resolveOkxReconnectGroup("ETH-USDT")).thenReturn(List.of("BTC-USDT", "ETH-USDT"));
        when(valueOperations.get(anyString())).thenAnswer(invocation -> {
            String key = invocation.getArgument(0, String.class);
            return Map.of(
                    "monitor:source:last_seen:okx:BTC-USDT", String.valueOf(staleTs),
                    "monitor:source:last_seen:okx:ETH-USDT", String.valueOf(staleTs),
                    "monitor:source:last_seen:okx", String.valueOf(System.currentTimeMillis())
            ).get(key);
        });

        monitorDaemon.checkAndReconnect();

        verify(reconnectDelegate).reconnectOkx("BTC-USDT");
        verify(reconnectDelegate, never()).reconnectOkx("ETH-USDT");
    }

    @Test
    void checkAndReconnectShouldHonorReducedActiveSymbolsAfterLoadSheddingReconcile() throws Exception {
        AtomicReference<List<String>> activeOkxSymbols = new AtomicReference<>(List.of("BTC-USDT", "ETH-USDT"));
        when(reconnectDelegate.getActiveOkxSymbols()).thenAnswer(invocation -> activeOkxSymbols.get());
        when(reconnectDelegate.resolveOkxReconnectGroup("BTC-USDT")).thenReturn(List.of("BTC-USDT"));
        when(reconnectDelegate.isOkxClientOpen("BTC-USDT")).thenReturn(true);
        org.mockito.Mockito.doAnswer(invocation -> {
            activeOkxSymbols.set(List.of("BTC-USDT"));
            return null;
        }).when(reconnectDelegate).reconcileLoadShedding();

        long staleTs = System.currentTimeMillis() - 180_000L;
        long freshTs = System.currentTimeMillis();
        when(valueOperations.get(anyString())).thenAnswer(invocation -> {
            String key = invocation.getArgument(0, String.class);
            return Map.of(
                    "monitor:source:last_seen:okx:BTC-USDT", String.valueOf(staleTs),
                    "monitor:source:last_seen:okx:ETH-USDT", String.valueOf(staleTs),
                    "monitor:source:last_seen:okx", String.valueOf(freshTs)
            ).get(key);
        });

        monitorDaemon.checkAndReconnect();

        var inOrder = inOrder(reconnectDelegate, sourceHealthService);
        inOrder.verify(reconnectDelegate).reconcileLoadShedding();
        inOrder.verify(sourceHealthService).refreshExpectedSourceCoverageBaseline(List.of("BTC-USDT"), List.of(), List.of());
        verify(reconnectDelegate).resolveOkxReconnectGroup("BTC-USDT");
        verify(reconnectDelegate, never()).resolveOkxReconnectGroup("ETH-USDT");
        verify(reconnectDelegate).reconnectOkx("BTC-USDT");
        verify(reconnectDelegate, never()).reconnectOkx("ETH-USDT");
    }
}
