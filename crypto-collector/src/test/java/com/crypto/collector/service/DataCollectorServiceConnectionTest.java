package com.crypto.collector.service;

import com.crypto.collector.client.BinanceWebSocketClient;
import com.crypto.collector.client.BybitWebSocketClient;
import com.crypto.collector.client.OkxWebSocketClient;
import com.crypto.collector.config.BinanceProperties;
import com.crypto.collector.config.BybitProperties;
import com.crypto.collector.config.OkxApiProperties;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.java_websocket.enums.ReadyState;
import org.mockito.Mock;
import org.mockito.ArgumentCaptor;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.concurrent.atomic.AtomicLong;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DataCollectorServiceConnectionTest {

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void queuedRemoteCloseCannotRestoreSubscriptionsReplacedByContainment(boolean pause) throws Exception {
        BybitProperties properties = (BybitProperties) ReflectionTestUtils.getField(service, "bybitProperties");
        Assertions.assertNotNull(properties);
        properties.setEnabled(true);
        var oldClient = org.mockito.Mockito.mock(BybitWebSocketClient.class);
        var replacement = org.mockito.Mockito.mock(BybitWebSocketClient.class);
        when(oldClient.isOpen()).thenReturn(true);
        org.mockito.Mockito.lenient().when(replacement.isOpen()).thenReturn(true);
        when(bybitClientFactory.create(any(URI.class), anyList(), any())).thenReturn(oldClient, replacement);
        var dispatcher = org.mockito.Mockito.mock(BybitReconnectDispatcher.class);
        when(dispatcher.submit(any(Runnable.class))).thenReturn(true);
        ReflectionTestUtils.setField(service, "bybitReconnectDispatcher", dispatcher);
        configureCurrentLeadership(7L);
        ((java.util.concurrent.atomic.AtomicBoolean) ReflectionTestUtils.getField(service, "collectorRuntimeActive")).set(true);
        ReflectionTestUtils.setField(service, "activeBybitSymbols", List.of("BTC-USDT", "ETH-USDT"));
        ReflectionTestUtils.invokeMethod(service, "connectToBybit", List.of("BTC-USDT", "ETH-USDT"));
        ArgumentCaptor<Runnable> closeHandler = ArgumentCaptor.forClass(Runnable.class);
        verify(oldClient).setOnCloseHandler(closeHandler.capture());
        closeHandler.getValue().run();
        ArgumentCaptor<Runnable> queued = ArgumentCaptor.forClass(Runnable.class);
        verify(dispatcher).submit(queued.capture());
        List<String> limited = pause ? List.of() : List.of("ETH-USDT");
        ReflectionTestUtils.invokeMethod(service, "rebuildBybitSubscriptions", limited);
        ReflectionTestUtils.setField(service, "activeBybitSymbols", limited);
        queued.getValue().run();
        verify(bybitClientFactory, org.mockito.Mockito.times(pause ? 1 : 2)).create(any(URI.class), anyList(), any());
        Assertions.assertEquals(limited, service.getActiveBybitSymbols());
        if (pause) Assertions.assertNull(ReflectionTestUtils.getField(service, "bybitClient"));
        else Assertions.assertSame(replacement, ReflectionTestUtils.getField(service, "bybitClient"));
    }

    @Test
    void startupAppliesConfirmedSuppressionBeforeCreatingAnyWebsocket() {
        var properties = (OkxApiProperties) ReflectionTestUtils.getField(service, "okxApiProperties");
        Assertions.assertNotNull(properties);
        properties.setSymbols(List.of("BTC-USDT"));
        var binance = (BinanceProperties) ReflectionTestUtils.getField(service, "binanceProperties");
        Assertions.assertNotNull(binance);
        binance.setEnabled(false);
        binance.setSymbols(List.of());
        var bybit = (BybitProperties) ReflectionTestUtils.getField(service, "bybitProperties");
        Assertions.assertNotNull(bybit);
        bybit.setSymbols(List.of());
        var values = org.mockito.Mockito.<org.springframework.data.redis.core.ValueOperations<String, String>>mock();
        when(redisTemplate.opsForValue()).thenReturn(values);
        long now = System.currentTimeMillis();
        when(values.get("control:collector:dq:remediation:current")).thenReturn(DqRemediationFixtures.json(Map.of(
                "exchange", "OKX", "suppressedSymbols", List.of("BTC-USDT"), "updatedAt", now, "expireAt", now + 120_000L)));
        ReflectionTestUtils.setField(service, "externalRemediationEnabled", true);
        configureCurrentLeadership(7L);
        try {
            ReflectionTestUtils.invokeMethod(service, "startCollectorRuntime", "synthetic startup", 7L);
            Assertions.assertTrue(service.getActiveOkxSymbols().isEmpty());
            Assertions.assertTrue(((java.util.concurrent.atomic.AtomicBoolean) ReflectionTestUtils.getField(service, "collectorRuntimeActive")).get());
            verifyNoInteractions(okxClientFactory, binanceClientFactory, bybitClientFactory);
            verify(values).get("control:collector:dq:remediation:current");
        } finally {
            service.shutdown();
        }
    }

    private void configureCurrentLeadership(long generation) {
        var coordinator = org.mockito.Mockito.mock(CollectorLeadershipCoordinator.class);
        org.mockito.Mockito.lenient().when(coordinator.isLeadershipActive()).thenReturn(true);
        ReflectionTestUtils.setField(service, "leadershipCoordinator", coordinator);
        ((java.util.concurrent.atomic.AtomicBoolean) ReflectionTestUtils.getField(service, "leadershipActive")).set(true);
        ((AtomicLong) ReflectionTestUtils.getField(service, "leadershipGeneration")).set(generation);
        ReflectionTestUtils.setField(service, "runtimeGeneration", generation);
    }

    @Test
    void interruptedBinanceHandshakeMustCloseUnregisteredClient() throws Exception {
        ReflectionTestUtils.setField(service, "activeBinanceSymbols", List.of("btcusdt"));
        BinanceWebSocketClient client = org.mockito.Mockito.mock(BinanceWebSocketClient.class);
        when(binanceClientFactory.create(any(URI.class), anyList(), any())).thenReturn(client);
        org.mockito.Mockito.doThrow(new InterruptedException("shutdown")).when(client).connectBlocking();
        try {
            Assertions.assertThrows(IllegalStateException.class, () -> service.reconnectBinance("BTCUSDT"));
            verify(client).close();
            Assertions.assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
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
    private StringRedisTemplate redisTemplate;

    @Mock
    private DataCollectorService.SubscriptionSwitcher subscriptionSwitcher;

    @Mock
    private DataCollectorService.OkxClientFactory okxClientFactory;

    @Mock
    private DataCollectorService.BinanceClientFactory binanceClientFactory;

    @Mock
    private DataCollectorService.BybitClientFactory bybitClientFactory;

    private DataCollectorService service;

    @BeforeEach
    void setUp() {
        OkxApiProperties okxApiProperties = new OkxApiProperties();
        okxApiProperties.setWsUrl("wss://okx.test/ws/v5/public");
        okxApiProperties.setSubscriptionBatchSize(2);

        BinanceProperties binanceProperties = new BinanceProperties();
        binanceProperties.setEnabled(true);
        binanceProperties.setConnectionBatchSize(2);

        BybitProperties bybitProperties = new BybitProperties();
        bybitProperties.setEnabled(false);

        lenient().when(tradeEventProcessor.getMessageCount()).thenReturn(new AtomicLong());
        lenient().when(binanceEndpointManager.normalizeBinanceSubscriptionSymbol(anyString()))
                .thenAnswer(invocation -> {
                    String symbol = invocation.getArgument(0, String.class);
                    return symbol == null ? "" : symbol.trim().toLowerCase().replace("-", "");
                });
        lenient().when(binanceEndpointManager.resolveStdSymbol(anyString()))
                .thenAnswer(invocation -> {
                    String symbol = invocation.getArgument(0, String.class);
                    if (symbol == null) {
                        return null;
                    }
                    String normalized = symbol.trim().toUpperCase().replace("-", "");
                    if (normalized.endsWith("USDT") && normalized.length() > 4) {
                        return normalized.substring(0, normalized.length() - 4) + "-USDT";
                    }
                    return normalized;
                });
        lenient().when(binanceEndpointManager.isReconnectBackoffActive(anyString())).thenReturn(false);
        lenient().when(binanceEndpointManager.buildEndpointCandidatesForSymbol(anyString())).thenReturn(List.of("wss://binance.test/ws"));
        lenient().when(binanceEndpointManager.isEndpointAllowedForSymbol(anyString(), anyString())).thenReturn(true);
        lenient().when(binanceEndpointManager.buildWsUrl(anyString(), anyList()))
                .thenAnswer(invocation -> {
                    List<?> symbols = invocation.getArgument(1);
                    return "wss://binance.test/ws/"
                            + symbols.stream().map(String::valueOf).collect(Collectors.joining(","));
                });

        service = new DataCollectorService(
                okxApiProperties,
                binanceProperties,
                bybitProperties,
                binanceEndpointManager,
                sourceHealthService,
                symbolMappingClient,
                tradeEventProcessor,
                redisTemplate,
                subscriptionSwitcher,
                okxClientFactory,
                binanceClientFactory,
                bybitClientFactory);
    }

    @Test
    void connectToOkxGroupShouldReuseExistingSharedClientWhenGroupIsAlreadyHealthy() {
        OkxWebSocketClient existingClient = org.mockito.Mockito.mock(OkxWebSocketClient.class);
        when(existingClient.isOpen()).thenReturn(true);
        Map<?, ?> clientMap = mapField(service, "clientMap");
        putMap(clientMap, "BTC-USDT", existingClient);
        putMap(clientMap, "ETH-USDT", existingClient);

        ReflectionTestUtils.invokeMethod(service, "connectToOkxGroup", List.of("BTC-USDT", "ETH-USDT"));

        verifyNoInteractions(okxClientFactory);
        Assertions.assertSame(existingClient, clientMap.get("BTC-USDT"));
        Assertions.assertSame(existingClient, clientMap.get("ETH-USDT"));
    }

    @Test
    void connectToOkxGroupShouldCloseStaleGroupAndRemapAllSymbolsToNewSharedClient() throws Exception {
        OkxWebSocketClient staleClient = org.mockito.Mockito.mock(OkxWebSocketClient.class);
        when(staleClient.isOpen()).thenReturn(false);
        OkxWebSocketClient newClient = org.mockito.Mockito.mock(OkxWebSocketClient.class);
        when(newClient.isOpen()).thenReturn(true);
        when(okxClientFactory.create(any(URI.class), anyList(), any())).thenReturn(newClient);

        Map<?, ?> clientMap = mapField(service, "clientMap");
        putMap(clientMap, "BTC-USDT", staleClient);
        putMap(clientMap, "ETH-USDT", staleClient);

        ReflectionTestUtils.invokeMethod(service, "connectToOkxGroup", List.of("BTC-USDT", "ETH-USDT"));

        verify(staleClient).close();
        verify(newClient).connectBlocking();
        Assertions.assertSame(newClient, clientMap.get("BTC-USDT"));
        Assertions.assertSame(newClient, clientMap.get("ETH-USDT"));
    }

    @Test
    void reconnectOkxShouldForceRebuildEvenWhenSharedClientIsStillOpen() throws Exception {
        OkxWebSocketClient oldClient = org.mockito.Mockito.mock(OkxWebSocketClient.class);
        OkxWebSocketClient newClient = org.mockito.Mockito.mock(OkxWebSocketClient.class);
        when(oldClient.isOpen()).thenReturn(true);
        when(newClient.isOpen()).thenReturn(true);
        when(okxClientFactory.create(any(URI.class), anyList(), any())).thenReturn(newClient);

        Map<?, ?> clientMap = mapField(service, "clientMap");
        putMap(clientMap, "BTC-USDT", oldClient);
        putMap(clientMap, "ETH-USDT", oldClient);
        ReflectionTestUtils.setField(service, "activeOkxSymbols", List.of("BTC-USDT", "ETH-USDT"));

        service.reconnectOkx("BTC-USDT");

        verify(newClient).connectBlocking();
        verify(oldClient).close();
        Assertions.assertSame(newClient, clientMap.get("BTC-USDT"));
        Assertions.assertSame(newClient, clientMap.get("ETH-USDT"));
    }

    @Test
    void connectToBinanceGroupShouldOnlyReconnectConnectableSymbolsWhenBackoffIsActive() throws Exception {
        BinanceWebSocketClient staleClient = org.mockito.Mockito.mock(BinanceWebSocketClient.class);
        BinanceWebSocketClient newClient = org.mockito.Mockito.mock(BinanceWebSocketClient.class);
        when(newClient.isOpen()).thenReturn(true);
        when(binanceEndpointManager.isReconnectBackoffActive("ethusdt")).thenReturn(true);
        when(binanceClientFactory.create(any(URI.class), anyList(), any())).thenReturn(newClient);

        Map<?, ?> clientMap = mapField(service, "binanceClientMap");
        putMap(clientMap, "btcusdt", staleClient);
        putMap(clientMap, "ethusdt", staleClient);

        ReflectionTestUtils.invokeMethod(service, "connectToBinanceGroup", List.of("BTC-USDT", "ETH-USDT"));

        verify(staleClient).close();
        verify(binanceClientFactory).create(any(URI.class), org.mockito.ArgumentMatchers.eq(List.of("btcusdt")), any());
        verify(newClient).connectBlocking();
        Assertions.assertSame(newClient, clientMap.get("btcusdt"));
        Assertions.assertNull(clientMap.get("ethusdt"));
        verify(binanceEndpointManager, never()).markEndpointSuccess("ethusdt", "wss://binance.test/ws");
    }

    @Test
    void reconnectBinanceShouldForceRebuildEvenWhenSharedClientIsStillOpen() throws Exception {
        BinanceWebSocketClient oldClient = org.mockito.Mockito.mock(BinanceWebSocketClient.class);
        BinanceWebSocketClient newClient = org.mockito.Mockito.mock(BinanceWebSocketClient.class);
        when(oldClient.isOpen()).thenReturn(true);
        when(newClient.isOpen()).thenReturn(true);
        when(binanceClientFactory.create(any(URI.class), anyList(), any())).thenReturn(newClient);

        Map<?, ?> clientMap = mapField(service, "binanceClientMap");
        putMap(clientMap, "btcusdt", oldClient);
        putMap(clientMap, "ethusdt", oldClient);
        ReflectionTestUtils.setField(service, "activeBinanceSymbols", List.of("btcusdt", "ethusdt"));

        service.reconnectBinance("BTC-USDT");

        verify(newClient).connectBlocking();
        verify(oldClient).close();
        Assertions.assertSame(newClient, clientMap.get("btcusdt"));
        Assertions.assertSame(newClient, clientMap.get("ethusdt"));
    }

    @Test
    void reconnectBinanceShouldKeepExistingOpenSharedClientWhenAllReconnectAttemptsFail() throws Exception {
        BinanceWebSocketClient oldClient = org.mockito.Mockito.mock(BinanceWebSocketClient.class);
        BinanceWebSocketClient failingClientOne = org.mockito.Mockito.mock(BinanceWebSocketClient.class);
        BinanceWebSocketClient failingClientTwo = org.mockito.Mockito.mock(BinanceWebSocketClient.class);
        when(oldClient.isOpen()).thenReturn(true);
        when(binanceEndpointManager.buildEndpointCandidatesForSymbol("btcusdt"))
                .thenReturn(List.of("wss://blocked.binance.test/ws", "wss://backup.binance.test/ws"));
        when(binanceEndpointManager.buildWsUrl("wss://blocked.binance.test/ws", List.of("btcusdt", "ethusdt")))
                .thenReturn("wss://blocked.binance.test/ws/btcusdt,ethusdt");
        when(binanceEndpointManager.buildWsUrl("wss://backup.binance.test/ws", List.of("btcusdt", "ethusdt")))
                .thenReturn("wss://backup.binance.test/ws/btcusdt,ethusdt");

        List<BinanceWebSocketClient> createdClients = new ArrayList<>(List.of(failingClientOne, failingClientTwo));
        when(binanceClientFactory.create(any(URI.class), anyList(), any()))
                .thenAnswer(invocation -> createdClients.remove(0));
        org.mockito.Mockito.doThrow(new IllegalStateException("primary handshake failed"))
                .when(failingClientOne).connectBlocking();
        org.mockito.Mockito.doThrow(new IllegalStateException("backup handshake failed"))
                .when(failingClientTwo).connectBlocking();

        Map<?, ?> clientMap = mapField(service, "binanceClientMap");
        putMap(clientMap, "btcusdt", oldClient);
        putMap(clientMap, "ethusdt", oldClient);
        ReflectionTestUtils.setField(service, "activeBinanceSymbols", List.of("btcusdt", "ethusdt"));

        Assertions.assertThrows(IllegalStateException.class, () -> service.reconnectBinance("BTC-USDT"));

        Assertions.assertSame(oldClient, clientMap.get("btcusdt"));
        Assertions.assertSame(oldClient, clientMap.get("ethusdt"));
        verify(oldClient, never()).close();
    }

    @Test
    void connectToBinanceGroupShouldFailOverToNextEndpointCandidateAfterHandshakeFailure() throws Exception {
        BinanceWebSocketClient failingClient = org.mockito.Mockito.mock(BinanceWebSocketClient.class);
        BinanceWebSocketClient recoveredClient = org.mockito.Mockito.mock(BinanceWebSocketClient.class);
        when(recoveredClient.isOpen()).thenReturn(true);
        when(binanceEndpointManager.buildEndpointCandidatesForSymbol("btcusdt"))
                .thenReturn(List.of("wss://blocked.binance.test/ws", "wss://healthy.binance.test/ws"));
        when(binanceEndpointManager.buildWsUrl("wss://blocked.binance.test/ws", List.of("btcusdt", "ethusdt")))
                .thenReturn("wss://blocked.binance.test/ws/btcusdt,ethusdt");
        when(binanceEndpointManager.buildWsUrl("wss://healthy.binance.test/ws", List.of("btcusdt", "ethusdt")))
                .thenReturn("wss://healthy.binance.test/ws/btcusdt,ethusdt");
        when(binanceClientFactory.create(any(URI.class), anyList(), any())).thenAnswer(invocation -> {
            URI uri = invocation.getArgument(0, URI.class);
            if (uri.toString().contains("blocked")) {
                return failingClient;
            }
            return recoveredClient;
        });
        org.mockito.Mockito.doThrow(new IllegalStateException("handshake failed"))
                .when(failingClient).connectBlocking();

        ReflectionTestUtils.invokeMethod(service, "connectToBinanceGroup", List.of("BTC-USDT", "ETH-USDT"));

        Map<?, ?> clientMap = mapField(service, "binanceClientMap");
        verify(binanceEndpointManager).markEndpointFailure(
                org.mockito.ArgumentMatchers.eq("btcusdt"),
                org.mockito.ArgumentMatchers.eq("wss://blocked.binance.test/ws"),
                argThat(error -> error instanceof IllegalStateException
                        && "handshake failed".equals(error.getMessage())));
        verify(binanceEndpointManager).markEndpointFailure(
                org.mockito.ArgumentMatchers.eq("ethusdt"),
                org.mockito.ArgumentMatchers.eq("wss://blocked.binance.test/ws"),
                argThat(error -> error instanceof IllegalStateException
                        && "handshake failed".equals(error.getMessage())));
        verify(binanceEndpointManager).markEndpointSuccess("btcusdt", "wss://healthy.binance.test/ws");
        verify(binanceEndpointManager).markEndpointSuccess("ethusdt", "wss://healthy.binance.test/ws");
        verify(recoveredClient).connectBlocking();
        Assertions.assertSame(recoveredClient, clientMap.get("btcusdt"));
        Assertions.assertSame(recoveredClient, clientMap.get("ethusdt"));
    }

    @Test
    void connectToBinanceGroupShouldScheduleBackoffWhenAllEndpointCandidatesFail() throws Exception {
        BinanceWebSocketClient failingClientOne = org.mockito.Mockito.mock(BinanceWebSocketClient.class);
        BinanceWebSocketClient failingClientTwo = org.mockito.Mockito.mock(BinanceWebSocketClient.class);
        when(binanceEndpointManager.buildEndpointCandidatesForSymbol("btcusdt"))
                .thenReturn(List.of("wss://blocked.binance.test/ws", "wss://backup.binance.test/ws"));
        when(binanceEndpointManager.buildWsUrl("wss://blocked.binance.test/ws", List.of("btcusdt", "ethusdt")))
                .thenReturn("wss://blocked.binance.test/ws/btcusdt,ethusdt");
        when(binanceEndpointManager.buildWsUrl("wss://backup.binance.test/ws", List.of("btcusdt", "ethusdt")))
                .thenReturn("wss://backup.binance.test/ws/btcusdt,ethusdt");

        List<BinanceWebSocketClient> createdClients = new ArrayList<>(List.of(failingClientOne, failingClientTwo));
        when(binanceClientFactory.create(any(URI.class), anyList(), any()))
                .thenAnswer(invocation -> createdClients.remove(0));
        org.mockito.Mockito.doThrow(new IllegalStateException("primary handshake failed"))
                .when(failingClientOne).connectBlocking();
        org.mockito.Mockito.doThrow(new IllegalStateException("backup handshake failed"))
                .when(failingClientTwo).connectBlocking();

        Assertions.assertThrows(IllegalStateException.class,
                () -> ReflectionTestUtils.invokeMethod(service, "connectToBinanceGroup", List.of("BTC-USDT", "ETH-USDT")));

        Map<?, ?> clientMap = mapField(service, "binanceClientMap");
        verify(binanceEndpointManager).scheduleReconnectBackoff("btcusdt");
        verify(binanceEndpointManager).scheduleReconnectBackoff("ethusdt");
        verify(failingClientOne).close();
        verify(failingClientTwo).close();
        Assertions.assertTrue(clientMap.isEmpty());
    }

    @Test
    void reconnectOkxShouldKeepExistingOpenSharedClientWhenReconnectIsInterrupted() throws Exception {
        OkxWebSocketClient oldClient = org.mockito.Mockito.mock(OkxWebSocketClient.class);
        OkxWebSocketClient interruptedClient = org.mockito.Mockito.mock(OkxWebSocketClient.class);
        when(oldClient.isOpen()).thenReturn(true);
        when(okxClientFactory.create(any(URI.class), anyList(), any())).thenReturn(interruptedClient);
        org.mockito.Mockito.doThrow(new InterruptedException("socket timeout"))
                .when(interruptedClient).connectBlocking();

        Map<?, ?> clientMap = mapField(service, "clientMap");
        putMap(clientMap, "BTC-USDT", oldClient);
        putMap(clientMap, "ETH-USDT", oldClient);
        ReflectionTestUtils.setField(service, "activeOkxSymbols", List.of("BTC-USDT", "ETH-USDT"));

        Assertions.assertThrows(IllegalStateException.class, () -> service.reconnectOkx("BTC-USDT"));

        Assertions.assertSame(oldClient, clientMap.get("BTC-USDT"));
        Assertions.assertSame(oldClient, clientMap.get("ETH-USDT"));
        verify(oldClient, never()).close();
    }

    @Test
    void reconnectBybitShouldForceRebuildEvenWhenClientIsStillOpen() throws Exception {
        BybitWebSocketClient oldClient = org.mockito.Mockito.mock(BybitWebSocketClient.class);
        BybitWebSocketClient newClient = org.mockito.Mockito.mock(BybitWebSocketClient.class);
        when(newClient.isOpen()).thenReturn(true);
        when(bybitClientFactory.create(any(URI.class), anyList(), any())).thenReturn(newClient);

        ReflectionTestUtils.setField(service, "bybitClient", oldClient);
        ReflectionTestUtils.setField(service, "activeBybitSymbols", List.of("BTC-USDT", "ETH-USDT"));

        service.reconnectBybit();

        verify(newClient).connectBlocking();
        verify(oldClient).close();
        Assertions.assertSame(newClient, ReflectionTestUtils.getField(service, "bybitClient"));
    }

    @Test
    void reconnectBybitShouldKeepExistingOpenClientWhenReplacementClosesPostHandshake() throws Exception {
        BybitWebSocketClient oldClient = org.mockito.Mockito.mock(BybitWebSocketClient.class);
        BybitWebSocketClient replacementClient = org.mockito.Mockito.mock(BybitWebSocketClient.class);
        when(replacementClient.isOpen()).thenReturn(false);
        when(replacementClient.getReadyState()).thenReturn(ReadyState.CLOSING);
        when(bybitClientFactory.create(any(URI.class), anyList(), any())).thenReturn(replacementClient);

        ReflectionTestUtils.setField(service, "bybitClient", oldClient);
        ReflectionTestUtils.setField(service, "activeBybitSymbols", List.of("BTC-USDT", "ETH-USDT"));

        Assertions.assertThrows(IllegalStateException.class,
                () -> service.reconnectBybit());

        Assertions.assertSame(oldClient, ReflectionTestUtils.getField(service, "bybitClient"));
        verify(oldClient, never()).close();
        verify(replacementClient).close();
    }

    @Test
    void bybitRemoteCloseDuringStartupShouldNotReconnectBeforeRuntimeIsReady() throws Exception {
        BybitWebSocketClient client = org.mockito.Mockito.mock(BybitWebSocketClient.class);
        when(client.isOpen()).thenReturn(true);
        when(bybitClientFactory.create(any(URI.class), anyList(), any())).thenReturn(client);
        ArgumentCaptor<Runnable> closeHandler = ArgumentCaptor.forClass(Runnable.class);

        ReflectionTestUtils.invokeMethod(service, "connectToBybit", List.of("BTC-USDT"));
        verify(client).setOnCloseHandler(closeHandler.capture());

        closeHandler.getValue().run();

        verify(bybitClientFactory).create(any(URI.class), anyList(), any());
        verify(client).connectBlocking();
    }

    @Test
    void rebuildBybitSubscriptionsShouldKeepExistingOpenClientWhenReplacementFails() throws Exception {
        BybitProperties properties = (BybitProperties) ReflectionTestUtils.getField(service, "bybitProperties");
        properties.setEnabled(true);

        BybitWebSocketClient oldClient = org.mockito.Mockito.mock(BybitWebSocketClient.class);
        BybitWebSocketClient replacementClient = org.mockito.Mockito.mock(BybitWebSocketClient.class);
        when(bybitClientFactory.create(any(URI.class), anyList(), any())).thenReturn(replacementClient);
        org.mockito.Mockito.doThrow(new IllegalStateException("handshake failed"))
                .when(replacementClient).connectBlocking();

        ReflectionTestUtils.setField(service, "bybitClient", oldClient);

        Assertions.assertThrows(IllegalStateException.class,
                () -> ReflectionTestUtils.invokeMethod(service, "rebuildBybitSubscriptions", List.of("BTC-USDT", "ETH-USDT")));

        Assertions.assertSame(oldClient, ReflectionTestUtils.getField(service, "bybitClient"));
        verify(oldClient, never()).close();
        verify(replacementClient).close();
    }

    @Test
    void rebuildOkxSubscriptionsShouldCreateOneSharedClientPerConnectionGroup() throws Exception {
        OkxWebSocketClient firstGroupClient = org.mockito.Mockito.mock(OkxWebSocketClient.class);
        OkxWebSocketClient secondGroupClient = org.mockito.Mockito.mock(OkxWebSocketClient.class);
        when(firstGroupClient.isOpen()).thenReturn(true);
        when(secondGroupClient.isOpen()).thenReturn(true);
        when(okxClientFactory.create(any(URI.class), org.mockito.ArgumentMatchers.eq(List.of("BTC-USDT", "ETH-USDT")), any()))
                .thenReturn(firstGroupClient);
        when(okxClientFactory.create(any(URI.class), org.mockito.ArgumentMatchers.eq(List.of("SOL-USDT")), any()))
                .thenReturn(secondGroupClient);

        ReflectionTestUtils.invokeMethod(service, "rebuildOkxSubscriptions", List.of("BTC-USDT", "ETH-USDT", "SOL-USDT"));

        Map<?, ?> clientMap = mapField(service, "clientMap");
        verify(firstGroupClient).connectBlocking();
        verify(secondGroupClient).connectBlocking();
        Assertions.assertSame(firstGroupClient, clientMap.get("BTC-USDT"));
        Assertions.assertSame(firstGroupClient, clientMap.get("ETH-USDT"));
        Assertions.assertSame(secondGroupClient, clientMap.get("SOL-USDT"));
    }

    private static Map<?, ?> mapField(Object target, String fieldName) {
        Object value = ReflectionTestUtils.getField(target, fieldName);
        if (value instanceof Map<?, ?> map) {
            return map;
        }
        Assertions.fail("Field " + fieldName + " is not a map");
        return Map.of();
    }

    private static void putMap(Map<?, ?> map, Object key, Object value) {
        try {
            Map.class.getMethod("put", Object.class, Object.class).invoke(map, key, value);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
