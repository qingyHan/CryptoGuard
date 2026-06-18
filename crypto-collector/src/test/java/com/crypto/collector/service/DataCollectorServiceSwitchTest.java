package com.crypto.collector.service;

import com.crypto.collector.config.BinanceProperties;
import com.crypto.collector.config.BybitProperties;
import com.crypto.collector.config.OkxApiProperties;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.URISyntaxException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DataCollectorServiceSwitchTest {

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
    private ValueOperations<String, Object> valueOperations;

    @Mock
    private DataCollectorService.SubscriptionSwitcher subscriptionSwitcher;

    private DataCollectorService service;

    @BeforeEach
    void setUp() {
        OkxApiProperties okxApiProperties = new OkxApiProperties();
        BinanceProperties binanceProperties = new BinanceProperties();
        BybitProperties bybitProperties = new BybitProperties();

        lenient().when(binanceEndpointManager.normalizeBinanceSubscriptionSymbol(anyString()))
                .thenAnswer(invocation -> normalizeBinance(invocation.getArgument(0, String.class)));
        lenient().when(binanceEndpointManager.resolveStdSymbol(anyString()))
                .thenAnswer(invocation -> normalizeStd(invocation.getArgument(0, String.class)));
        lenient().when(tradeEventProcessor.isIngressPressureMode()).thenReturn(true);
        lenient().when(tradeEventProcessor.getMessageCount()).thenReturn(new AtomicLong());
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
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
                subscriptionSwitcher);

        ReflectionTestUtils.setField(service, "loadSheddingEnabled", true);
        ReflectionTestUtils.setField(service, "loadSheddingActivationMs", 1_000L);
        ReflectionTestUtils.setField(service, "loadSheddingRecoveryMs", 120_000L);
        ReflectionTestUtils.setField(service, "loadSheddingCoreSymbols", List.of("BTC-USDT"));
        ReflectionTestUtils.setField(service, "externalRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "configuredOkxSymbols", List.of("BTC-USDT", "ETH-USDT"));
        ReflectionTestUtils.setField(service, "configuredBinanceSymbols", List.of("btcusdt", "ethusdt"));
        ReflectionTestUtils.setField(service, "configuredBybitSymbols", List.of("BTC-USDT", "ETH-USDT"));
        ReflectionTestUtils.setField(service, "activeOkxSymbols", List.of("BTC-USDT", "ETH-USDT"));
        ReflectionTestUtils.setField(service, "activeBinanceSymbols", List.of("btcusdt", "ethusdt"));
        ReflectionTestUtils.setField(service, "activeBybitSymbols", List.of("BTC-USDT", "ETH-USDT"));
        Collection<?> trackedSymbols = collectionField(service, "trackedSymbols");
        trackedSymbols.clear();
        addAll(trackedSymbols, List.of("BTC-USDT", "ETH-USDT"));
        ((AtomicLong) ReflectionTestUtils.getField(service, "pressureModeSinceMs")).set(System.currentTimeMillis() - 5_000L);
        ((AtomicLong) ReflectionTestUtils.getField(service, "recoveryModeSinceMs")).set(0L);
    }

    @Test
    void reconcileLoadSheddingShouldCommitReducedProfileWhenSwitchSucceeds() throws Exception {
        service.reconcileLoadShedding();

        verify(subscriptionSwitcher).rebuildOkx(List.of("BTC-USDT"));
        verify(subscriptionSwitcher).rebuildBinance(List.of("btcusdt"));
        verify(subscriptionSwitcher).rebuildBybit(List.of("BTC-USDT"));
        verify(sourceHealthService).refreshExpectedSourceCoverageBaseline(
                List.of("BTC-USDT"),
                List.of("btcusdt"),
                List.of("BTC-USDT"));

        Assertions.assertEquals(List.of("BTC-USDT"), service.getActiveOkxSymbols());
        Assertions.assertEquals(List.of("btcusdt"), service.getActiveBinanceSymbols());
        Assertions.assertEquals(List.of("BTC-USDT"), service.getActiveBybitSymbols());
        Assertions.assertEquals(
                Set.of("BTC-USDT"),
                ReflectionTestUtils.getField(service, "trackedSymbols"));
        Assertions.assertTrue(((java.util.concurrent.atomic.AtomicBoolean)
                ReflectionTestUtils.getField(service, "loadSheddingActive")).get());
    }

    @Test
    void reconcileLoadSheddingShouldRollbackToPreviousProfileWhenSwitchFails() throws Exception {
        doThrow(new URISyntaxException("wss://binance", "boom"))
                .when(subscriptionSwitcher)
                .rebuildBinance(List.of("btcusdt"));

        service.reconcileLoadShedding();

        verify(subscriptionSwitcher).rebuildOkx(List.of("BTC-USDT"));
        verify(subscriptionSwitcher).rebuildBinance(List.of("btcusdt"));
        verify(subscriptionSwitcher).rebuildOkx(List.of("BTC-USDT", "ETH-USDT"));
        verify(subscriptionSwitcher).rebuildBinance(List.of("btcusdt", "ethusdt"));
        verify(subscriptionSwitcher).rebuildBybit(List.of("BTC-USDT", "ETH-USDT"));
        verify(sourceHealthService).refreshExpectedSourceCoverageBaseline(
                List.of("BTC-USDT", "ETH-USDT"),
                List.of("btcusdt", "ethusdt"),
                List.of("BTC-USDT", "ETH-USDT"));
        verifyNoMoreInteractions(sourceHealthService);

        Assertions.assertEquals(List.of("BTC-USDT", "ETH-USDT"), service.getActiveOkxSymbols());
        Assertions.assertEquals(List.of("btcusdt", "ethusdt"), service.getActiveBinanceSymbols());
        Assertions.assertEquals(List.of("BTC-USDT", "ETH-USDT"), service.getActiveBybitSymbols());
        Assertions.assertEquals(
                Set.of("BTC-USDT", "ETH-USDT"),
                ReflectionTestUtils.getField(service, "trackedSymbols"));
        Assertions.assertFalse(((java.util.concurrent.atomic.AtomicBoolean)
                ReflectionTestUtils.getField(service, "loadSheddingActive")).get());
    }

    @Test
    void reconcileLoadSheddingShouldApplyExternalSuppressionWithoutForcingGlobalLoadShedding() throws Exception {
        ReflectionTestUtils.setField(service, "loadSheddingEnabled", false);
        when(valueOperations.get("control:collector:dq:remediation:current")).thenReturn(Map.of(
                "active", true,
                "action", "SUPPRESS_SYMBOLS",
                "exchange", "BINANCE",
                "suppressedSymbols", List.of("BTC-USDT"),
                "forceLoadShedding", false,
                "reason", "dqIncident=WATCH,exchange=BINANCE",
                "incidentStatus", "WATCH",
                "expireAt", System.currentTimeMillis() + 120_000L,
                "updatedAt", System.currentTimeMillis()));

        service.reconcileLoadShedding();

        verify(subscriptionSwitcher).rebuildOkx(List.of("BTC-USDT", "ETH-USDT"));
        verify(subscriptionSwitcher).rebuildBinance(List.of("ethusdt"));
        verify(subscriptionSwitcher).rebuildBybit(List.of("BTC-USDT", "ETH-USDT"));
        Assertions.assertFalse(((java.util.concurrent.atomic.AtomicBoolean)
                ReflectionTestUtils.getField(service, "loadSheddingActive")).get());
        Assertions.assertFalse(((java.util.concurrent.atomic.AtomicBoolean)
                ReflectionTestUtils.getField(service, "ingressLoadSheddingActive")).get());
    }

    @Test
    void reconcileLoadSheddingShouldForceReducedProfileWhenExternalRemediationRequiresIt() throws Exception {
        ReflectionTestUtils.setField(service, "loadSheddingEnabled", false);
        when(valueOperations.get("control:collector:dq:remediation:current")).thenReturn(Map.of(
                "active", true,
                "action", "REDUCE_LOAD_AND_SUPPRESS_SYMBOLS",
                "exchange", "BYBIT",
                "suppressedSymbols", List.of("BTC-USDT"),
                "forceLoadShedding", true,
                "reason", "dqIncident=ALERT,exchange=BYBIT",
                "incidentStatus", "ALERT",
                "expireAt", System.currentTimeMillis() + 120_000L,
                "updatedAt", System.currentTimeMillis()));

        service.reconcileLoadShedding();

        verify(subscriptionSwitcher).rebuildOkx(List.of("BTC-USDT"));
        verify(subscriptionSwitcher).rebuildBinance(List.of("btcusdt"));
        verify(subscriptionSwitcher).rebuildBybit(List.of("ETH-USDT"));
        Assertions.assertTrue(((java.util.concurrent.atomic.AtomicBoolean)
                ReflectionTestUtils.getField(service, "loadSheddingActive")).get());
        Assertions.assertFalse(((java.util.concurrent.atomic.AtomicBoolean)
                ReflectionTestUtils.getField(service, "ingressLoadSheddingActive")).get());
    }

    @Test
    void reconcileLoadSheddingShouldPauseExchangeWhenRemediationRequiresFullExchangeStop() throws Exception {
        ReflectionTestUtils.setField(service, "loadSheddingEnabled", false);
        when(valueOperations.get("control:collector:dq:remediation:current")).thenReturn(Map.ofEntries(
                Map.entry("active", true),
                Map.entry("action", "PAUSE_EXCHANGE_AND_REDUCE_LOAD"),
                Map.entry("scope", "EXCHANGE"),
                Map.entry("exchange", "BYBIT"),
                Map.entry("suppressedSymbols", List.of("BTC-USDT", "ETH-USDT")),
                Map.entry("forceLoadShedding", true),
                Map.entry("pauseExchange", true),
                Map.entry("reason", "dqIncident=ALERT,exchange=BYBIT"),
                Map.entry("incidentStatus", "ALERT"),
                Map.entry("expireAt", System.currentTimeMillis() + 120_000L),
                Map.entry("updatedAt", System.currentTimeMillis())));

        service.reconcileLoadShedding();

        verify(subscriptionSwitcher).rebuildOkx(List.of("BTC-USDT"));
        verify(subscriptionSwitcher).rebuildBinance(List.of("btcusdt"));
        verify(subscriptionSwitcher).rebuildBybit(List.of());
        Assertions.assertEquals(List.of(), service.getActiveBybitSymbols());
        Assertions.assertTrue(((java.util.concurrent.atomic.AtomicBoolean)
                ReflectionTestUtils.getField(service, "loadSheddingActive")).get());
    }

    @Test
    void resolveOkxReconnectGroupShouldStayWithinActiveSymbolsWhenLoadSheddingReducedProfile() {
        ReflectionTestUtils.setField(service, "configuredOkxSymbols", List.of("BTC-USDT", "ETH-USDT"));
        ReflectionTestUtils.setField(service, "activeOkxSymbols", List.of("BTC-USDT"));

        Object group = ReflectionTestUtils.invokeMethod(service, "resolveOkxGroupSymbols", "BTC-USDT");

        Assertions.assertEquals(List.of("BTC-USDT"), group);
    }

    @Test
    void resolveBinanceReconnectGroupShouldStayWithinActiveSymbolsWhenLoadSheddingReducedProfile() {
        ReflectionTestUtils.setField(service, "configuredBinanceSymbols", List.of("btcusdt", "ethusdt"));
        ReflectionTestUtils.setField(service, "activeBinanceSymbols", List.of("btcusdt"));

        Object group = ReflectionTestUtils.invokeMethod(service, "resolveBinanceGroupSymbols", "BTC-USDT");

        Assertions.assertEquals(List.of("btcusdt"), group);
    }

    private static String normalizeBinance(String symbol) {
        if (symbol == null) {
            return "";
        }
        return symbol.replace("-", "").trim().toLowerCase();
    }

    private static String normalizeStd(String symbol) {
        if (symbol == null) {
            return null;
        }
        String normalized = symbol.trim().toUpperCase().replace("-", "");
        if (normalized.endsWith("USDT") && normalized.length() > 4) {
            return normalized.substring(0, normalized.length() - 4) + "-USDT";
        }
        return normalized;
    }

    private static Collection<?> collectionField(Object target, String fieldName) {
        Object value = ReflectionTestUtils.getField(target, fieldName);
        if (value instanceof Collection<?> collection) {
            return collection;
        }
        Assertions.fail("Field " + fieldName + " is not a collection");
        return List.of();
    }

    private static void addAll(Collection<?> collection, Collection<?> values) {
        try {
            Collection.class.getMethod("addAll", Collection.class).invoke(collection, values);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
