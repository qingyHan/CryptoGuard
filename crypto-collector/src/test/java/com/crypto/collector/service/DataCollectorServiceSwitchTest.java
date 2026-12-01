package com.crypto.collector.service;

import com.crypto.collector.config.BinanceProperties;
import com.crypto.collector.config.BybitProperties;
import com.crypto.collector.config.OkxApiProperties;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.URISyntaxException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DataCollectorServiceSwitchTest {
    private enum ReadFailure { UNAVAILABLE, MALFORMED_JSON, INCOMPLETE_RELEASE, DUPLICATE_ACTIVE }

    @Test
    void aControlReadFailureAtTheOriginalDeadlineRestoresTheConfiguredProfile() {
        ReflectionTestUtils.setField(service, "loadSheddingEnabled", false);
        long now = System.currentTimeMillis();
        var expired = DqRemediationCommand.fromPayload(DqRemediationFixtures.complete(Map.of("active", true, "expireAt", now - 1L,
                "action", "SUPPRESS_SYMBOLS", "exchange", "BINANCE", "suppressedSymbols", List.of("BTC-USDT"),
                "updatedAt", now - 20_000L)), now - 10_000L);
        ReflectionTestUtils.setField(service, "currentDqRemediation", expired);
        ReflectionTestUtils.setField(service, "activeBinanceSymbols", List.of("ethusdt"));
        when(stringValueOperations.get("control:collector:dq:remediation:current"))
                .thenThrow(new IllegalStateException("synthetic unavailable control"));
        service.reconcileLoadShedding();
        Assertions.assertEquals(List.of("btcusdt", "ethusdt"), service.getActiveBinanceSymbols());
        var current = (DqRemediationCommand) ReflectionTestUtils.getField(service, "currentDqRemediation");
        Assertions.assertNotNull(current);
        Assertions.assertFalse(current.active());
        Assertions.assertEquals(DqRemediationCommand.ReadStatus.UNAVAILABLE, current.readStatus());
    }

    @ParameterizedTest
    @EnumSource(ReadFailure.class)
    void failedOrMalformedControlReadKeepsConfirmedSuppressionUntilItsOriginalDeadline(ReadFailure failure) {
        ReflectionTestUtils.setField(service, "loadSheddingEnabled", false);
        var registry = new SimpleMeterRegistry();
        service.setLoadProfileMetrics(new CollectorLoadProfileMetrics(registry));
        long deadline = System.currentTimeMillis() + 120_000L;
        String valid = DqRemediationFixtures.json(Map.of(
                "active", true, "action", "SUPPRESS_SYMBOLS", "exchange", "BINANCE", "scope", "SYMBOL",
                "suppressedSymbols", List.of("BTC-USDT"), "expireAt", deadline, "updatedAt", System.currentTimeMillis()));
        when(stringValueOperations.get("control:collector:dq:remediation:current")).thenReturn(valid);
        service.reconcileLoadShedding();
        Assertions.assertEquals(List.of("ethusdt"), service.getActiveBinanceSymbols());
        if (failure == ReadFailure.UNAVAILABLE) when(stringValueOperations.get("control:collector:dq:remediation:current"))
                .thenThrow(new IllegalStateException("synthetic unavailable control"));
        else when(stringValueOperations.get("control:collector:dq:remediation:current")).thenReturn(switch (failure) {
            case MALFORMED_JSON -> "{broken";
            case INCOMPLETE_RELEASE -> "{\"active\":false}";
            case DUPLICATE_ACTIVE -> valid.substring(0, valid.length() - 1) + ",\"active\":false}";
            case UNAVAILABLE -> throw new IllegalStateException("Unavailable reads use the exception stub");
        });
        service.reconcileLoadShedding();
        service.reconcileLoadShedding();
        var retained = (DqRemediationCommand) ReflectionTestUtils.getField(service, "currentDqRemediation");
        Assertions.assertNotNull(retained);
        Assertions.assertTrue(retained.active());
        Assertions.assertEquals(deadline, retained.expireAt());
        Assertions.assertEquals(DqRemediationCommand.ReadStatus.UNAVAILABLE, retained.readStatus());
        Assertions.assertEquals(List.of("ethusdt"), service.getActiveBinanceSymbols());
        Assertions.assertEquals(2.0d, registry.counter("collector.remediation.read.failures").count());
        Assertions.assertFalse(retained.afterReadFailure(deadline).active());
        if (failure == ReadFailure.UNAVAILABLE) org.mockito.Mockito.doReturn(null).when(stringValueOperations).get("control:collector:dq:remediation:current");
        else when(stringValueOperations.get("control:collector:dq:remediation:current")).thenReturn(null);
        service.reconcileLoadShedding();
        Assertions.assertEquals(List.of("btcusdt", "ethusdt"), service.getActiveBinanceSymbols());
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

    @Mock
    private DataCollectorService.SubscriptionSwitcher subscriptionSwitcher;

    @org.mockito.Spy
    private CollectorLoadProfileMetrics loadProfileMetrics = new CollectorLoadProfileMetrics(new SimpleMeterRegistry());

    private DataCollectorService service;

    @BeforeEach
    void setUp() {
        lenient().when(binanceEndpointManager.normalizeBinanceSubscriptionSymbol(anyString()))
                .thenAnswer(invocation -> normalizeBinance(invocation.getArgument(0, String.class)));
        lenient().when(binanceEndpointManager.resolveStdSymbol(anyString()))
                .thenAnswer(invocation -> normalizeStd(invocation.getArgument(0, String.class)));
        lenient().when(tradeEventProcessor.isIngressPressureMode()).thenReturn(true);
        lenient().when(tradeEventProcessor.getMessageCount()).thenReturn(new AtomicLong());
        lenient().when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        lenient().when(stringValueOperations.get("control:collector:dq:remediation:current")).thenReturn(null);

        service = newService();
        service.setLoadProfileMetrics(loadProfileMetrics);
        configureActiveProfile(service);
    }

    private void configureActiveProfile(DataCollectorService target) {
        ReflectionTestUtils.setField(target, "loadSheddingEnabled", true);
        ReflectionTestUtils.setField(target, "loadSheddingActivationMs", 1_000L);
        ReflectionTestUtils.setField(target, "loadSheddingRecoveryMs", 120_000L);
        ReflectionTestUtils.setField(target, "loadSheddingCoreSymbols", List.of("BTC-USDT"));
        ReflectionTestUtils.setField(target, "externalRemediationEnabled", true);
        ReflectionTestUtils.setField(target, "configuredOkxSymbols", List.of("BTC-USDT", "ETH-USDT"));
        ReflectionTestUtils.setField(target, "configuredBinanceSymbols", List.of("btcusdt", "ethusdt"));
        ReflectionTestUtils.setField(target, "configuredBybitSymbols", List.of("BTC-USDT", "ETH-USDT"));
        ReflectionTestUtils.setField(target, "activeOkxSymbols", List.of("BTC-USDT", "ETH-USDT"));
        ReflectionTestUtils.setField(target, "activeBinanceSymbols", List.of("btcusdt", "ethusdt"));
        ReflectionTestUtils.setField(target, "activeBybitSymbols", List.of("BTC-USDT", "ETH-USDT"));
        Collection<?> trackedSymbols = collectionField(target, "trackedSymbols");
        trackedSymbols.clear();
        addAll(trackedSymbols, List.of("BTC-USDT", "ETH-USDT"));
        ((AtomicLong) ReflectionTestUtils.getField(target, "pressureModeSinceMs")).set(System.currentTimeMillis() - 5_000L);
        ((AtomicLong) ReflectionTestUtils.getField(target, "recoveryModeSinceMs")).set(0L);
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
    void reconcileLoadSheddingShouldRecordLoadProfileFailureStageMetric() throws Exception {
        doThrow(new URISyntaxException("wss://binance", "boom"))
                .when(subscriptionSwitcher)
                .rebuildBinance(List.of("btcusdt"));

        service.reconcileLoadShedding();

        verify(loadProfileMetrics).record(argThat(result ->
                result != null
                        && result.originalFailureStage()
                        == CollectorLoadProfileApplier.FailureStage.TARGET_SWITCH
                        && result.rollbackFailureStage() == null
                        && result.rollbackSucceeded()));
    }

    @Test
    void reconcileLoadSheddingShouldNotExposeTargetProfileBeforeBaselineCommitSucceeds() {
        AtomicReference<List<String>> activeOkxDuringFailedBaseline = new AtomicReference<>();
        doAnswer(invocation -> {
            List<String> okxSymbols = invocation.getArgument(0);
            if (okxSymbols.equals(List.of("BTC-USDT"))) {
                activeOkxDuringFailedBaseline.set(service.getActiveOkxSymbols());
                throw new IllegalStateException("baseline failed");
            }
            return null;
        }).when(sourceHealthService).refreshExpectedSourceCoverageBaseline(
                org.mockito.ArgumentMatchers.<List<String>>any(),
                org.mockito.ArgumentMatchers.<List<String>>any(),
                org.mockito.ArgumentMatchers.<List<String>>any());

        service.reconcileLoadShedding();

        Assertions.assertEquals(
                List.of("BTC-USDT", "ETH-USDT"),
                activeOkxDuringFailedBaseline.get());
        Assertions.assertEquals(List.of("BTC-USDT", "ETH-USDT"), service.getActiveOkxSymbols());
        Assertions.assertEquals(List.of("btcusdt", "ethusdt"), service.getActiveBinanceSymbols());
        Assertions.assertEquals(List.of("BTC-USDT", "ETH-USDT"), service.getActiveBybitSymbols());
        Assertions.assertFalse(((java.util.concurrent.atomic.AtomicBoolean)
                ReflectionTestUtils.getField(service, "loadSheddingActive")).get());
    }

    @Test
    void reconcileLoadSheddingShouldApplyExternalSuppressionWithoutForcingGlobalLoadShedding() throws Exception {
        ReflectionTestUtils.setField(service, "loadSheddingEnabled", false);
        when(stringValueOperations.get("control:collector:dq:remediation:current")).thenReturn(DqRemediationFixtures.json(Map.of(
                "active", true,
                "action", "SUPPRESS_SYMBOLS",
                "exchange", "BINANCE",
                "suppressedSymbols", List.of("BTC-USDT"),
                "forceLoadShedding", false,
                "reason", "dqIncident=WATCH,exchange=BINANCE",
                "incidentStatus", "WATCH",
                "expireAt", System.currentTimeMillis() + 120_000L,
                "updatedAt", System.currentTimeMillis())));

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
        when(stringValueOperations.get("control:collector:dq:remediation:current")).thenReturn(DqRemediationFixtures.json(Map.of(
                "active", true,
                "action", "REDUCE_LOAD_AND_SUPPRESS_SYMBOLS",
                "exchange", "BYBIT",
                "suppressedSymbols", List.of("BTC-USDT"),
                "forceLoadShedding", true,
                "reason", "dqIncident=ALERT,exchange=BYBIT",
                "incidentStatus", "ALERT",
                "expireAt", System.currentTimeMillis() + 120_000L,
                "updatedAt", System.currentTimeMillis())));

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
        when(stringValueOperations.get("control:collector:dq:remediation:current")).thenReturn(DqRemediationFixtures.json(Map.ofEntries(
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
                Map.entry("updatedAt", System.currentTimeMillis()))));

        service.reconcileLoadShedding();

        verify(subscriptionSwitcher).rebuildOkx(List.of("BTC-USDT"));
        verify(subscriptionSwitcher).rebuildBinance(List.of("btcusdt"));
        verify(subscriptionSwitcher).rebuildBybit(List.of());
        Assertions.assertEquals(List.of(), service.getActiveBybitSymbols());
        Assertions.assertTrue(((java.util.concurrent.atomic.AtomicBoolean)
                ReflectionTestUtils.getField(service, "loadSheddingActive")).get());
    }

    @Test
    void reconcileLoadSheddingShouldConsumeJsonRemediationFromStringRedisTemplate() throws Exception {
        DataCollectorService jsonService = newService();
        configureActiveProfile(jsonService);
        ReflectionTestUtils.setField(jsonService, "loadSheddingEnabled", false);
        when(stringValueOperations.get("control:collector:dq:remediation:current")).thenReturn("""
                {"protocolVersion":2,"measures":[{"kind":"SUPPRESS_SYMBOLS","exchange":"BINANCE",
                 "suppressedSymbols":["BTC-USDT"],"issuedAt":1700000000000,"expireAt":4102444800000}],
                 "active":true,"action":"SUPPRESS_SYMBOLS","scope":"SYMBOL","exchange":"BINANCE","pauseExchange":false,
                 "suppressedSymbols":["BTC-USDT"],"forceLoadShedding":false,
                 "reason":"dqIncident=WATCH,exchange=BINANCE","incidentStatus":"WATCH",
                 "expireAt":4102444800000,"updatedAt":1700000000000,"evaluatedAt":1700000000000}
                """);

        jsonService.reconcileLoadShedding();

        verify(subscriptionSwitcher).rebuildOkx(List.of("BTC-USDT", "ETH-USDT"));
        verify(subscriptionSwitcher).rebuildBinance(List.of("ethusdt"));
        verify(subscriptionSwitcher).rebuildBybit(List.of("BTC-USDT", "ETH-USDT"));
    }

    @Test
    void reconcileLoadSheddingShouldKeepProfileWhenRemediationIsMissing() {
        DataCollectorService jsonService = newService();
        configureActiveProfile(jsonService);
        ReflectionTestUtils.setField(jsonService, "loadSheddingEnabled", false);
        when(stringValueOperations.get("control:collector:dq:remediation:current")).thenReturn(null);

        jsonService.reconcileLoadShedding();

        verifyNoInteractions(subscriptionSwitcher);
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

    private DataCollectorService newService() {
        return new DataCollectorService(
                new OkxApiProperties(),
                new BinanceProperties(),
                new BybitProperties(),
                binanceEndpointManager,
                sourceHealthService,
                symbolMappingClient,
                tradeEventProcessor,
                stringRedisTemplate,
                subscriptionSwitcher);
    }
}
