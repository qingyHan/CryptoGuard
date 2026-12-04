package com.crypto.collector.service;

import com.crypto.collector.config.BinanceProperties;
import com.crypto.collector.config.BybitProperties;
import com.crypto.collector.config.OkxApiProperties;
import com.crypto.common.constants.RedisKeys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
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
import static org.mockito.Mockito.times;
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
    private BinanceProperties binanceProperties;
    private BybitProperties bybitProperties;

    @BeforeEach
    void setUp() {
        OkxApiProperties okxApiProperties = new OkxApiProperties();
        binanceProperties = new BinanceProperties();
        binanceProperties.setEnabled(false);
        bybitProperties = new BybitProperties();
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

    @Test
    void redisFailureShouldPreserveBinanceStaleEvidenceUntilAFreshHeartbeatIsObserved() throws Exception {
        activeBinanceSymbol();
        when(reconnectDelegate.isBinanceClientOpen("BTCUSDT")).thenReturn(true);
        String stale = Long.toString(System.currentTimeMillis() - 180_000L);
        String fresh = Long.toString(System.currentTimeMillis());
        when(valueOperations.get(RedisKeys.buildSourceLastSeenKey("binance", "BTCUSDT")))
                .thenReturn(stale)
                .thenThrow(new RedisConnectionFailureException("test Redis failure"))
                .thenReturn(stale, fresh);

        monitorDaemon.checkAndReconnect();
        monitorDaemon.checkAndReconnect();

        verify(binanceEndpointManager).markSymbolStale("BTCUSDT", "BTC-USDT");
        verify(reconnectDelegate).reconnectBinance("BTCUSDT");
        verify(binanceEndpointManager, never()).resetStaleCycle(anyString());

        monitorDaemon.checkAndReconnect();
        monitorDaemon.checkAndReconnect();

        verify(binanceEndpointManager, times(2)).markSymbolStale("BTCUSDT", "BTC-USDT");
        verify(reconnectDelegate, times(2)).reconnectBinance("BTCUSDT");
        verify(binanceEndpointManager).resetStaleCycle("BTCUSDT");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"invalid", "0", "-1", "9223372036854775807", "9223372036854775808"})
    void unknownBinanceHeartbeatShouldNeitherResetNorReconnect(String heartbeat) throws Exception {
        activeBinanceSymbol();
        when(reconnectDelegate.isBinanceClientOpen("BTCUSDT")).thenReturn(true);
        when(valueOperations.get(RedisKeys.buildSourceLastSeenKey("binance", "BTCUSDT"))).thenReturn(heartbeat);

        monitorDaemon.checkAndReconnect();

        verify(binanceEndpointManager, never()).markSymbolStale("BTCUSDT", "BTC-USDT");
        verify(binanceEndpointManager, never()).resetStaleCycle("BTCUSDT");
        verify(reconnectDelegate, never()).reconnectBinance(anyString());
    }

    @Test
    void missingBinanceSymbolHeartbeatShouldStillUseFreshGlobalHeartbeat() throws Exception {
        activeBinanceSymbol();
        when(reconnectDelegate.isBinanceClientOpen("BTCUSDT")).thenReturn(true);
        String globalKey = RedisKeys.buildSourceLastSeenKey("binance");
        String fresh = Long.toString(System.currentTimeMillis());
        when(valueOperations.get(anyString())).thenAnswer(call -> globalKey.equals(call.getArgument(0)) ? fresh : null);

        monitorDaemon.checkAndReconnect();

        verify(binanceEndpointManager).resetStaleCycle("BTCUSDT");
        verify(reconnectDelegate, never()).reconnectBinance(anyString());
    }

    @Test
    void disconnectedBinanceSocketShouldReconnectWithoutHeartbeatEvidence() throws Exception {
        activeBinanceSymbol();

        monitorDaemon.checkAndReconnect();

        verify(reconnectDelegate).reconnectBinance("BTCUSDT");
        verify(valueOperations, never()).get(anyString());
    }

    @Test
    void openBybitSocketShouldReconnectOnlyAfterAllTrackedSymbolsAreConfirmedStale() throws Exception {
        bybitProperties.setEnabled(true);
        when(reconnectDelegate.getActiveOkxSymbols()).thenReturn(List.of());
        when(reconnectDelegate.getActiveBybitSymbols()).thenReturn(List.of("BTCUSDT", "ETHUSDT"));
        when(reconnectDelegate.isBybitOpen()).thenReturn(true);
        String stale = Long.toString(System.currentTimeMillis() - 180_000L);
        when(valueOperations.get(RedisKeys.buildSourceLastSeenKey("bybit", "BTCUSDT"))).thenReturn(stale);
        when(valueOperations.get(RedisKeys.buildSourceLastSeenKey("bybit", "ETHUSDT")))
                .thenThrow(new RedisConnectionFailureException("test Redis failure"))
                .thenReturn(stale);

        monitorDaemon.checkAndReconnect();
        verify(reconnectDelegate, never()).reconnectBybit();

        monitorDaemon.checkAndReconnect();
        verify(reconnectDelegate).reconnectBybit();
    }

    private void activeBinanceSymbol() {
        binanceProperties.setEnabled(true);
        when(reconnectDelegate.getActiveOkxSymbols()).thenReturn(List.of());
        when(reconnectDelegate.getActiveBinanceSymbols()).thenReturn(List.of("BTCUSDT"));
        when(binanceEndpointManager.normalizeBinanceSubscriptionSymbol("BTCUSDT")).thenReturn("BTCUSDT");
        when(binanceEndpointManager.resolveStdSymbol("BTCUSDT")).thenReturn("BTC-USDT");
    }
}
