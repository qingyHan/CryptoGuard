package com.crypto.collector.service;

import com.crypto.collector.config.BinanceProperties;
import com.crypto.collector.config.BybitProperties;
import com.crypto.common.constants.RedisKeys;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;

@ExtendWith(MockitoExtension.class)
class SourceHealthServiceTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Mock
    private SymbolMappingClient symbolMappingClient;

    @Mock
    private BinanceEndpointManager binanceEndpointManager;

    @Test
    void updateGlobalSourceHealthShouldPersistJsonStringEvidence() throws Exception {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(symbolMappingClient.mapStdSymbol(anyString(), anyString()))
                .thenAnswer(invocation -> invocation.getArgument(1, String.class));

        SourceHealthService service = new SourceHealthService(
                stringRedisTemplate,
                symbolMappingClient,
                enabledBinanceProperties(),
                enabledBybitProperties(),
                binanceEndpointManager);
        ReflectionTestUtils.setField(service, "minHealthyCoverage", new BigDecimal("0.666"));
        ReflectionTestUtils.setField(service, "sourceHealthStaleMs", 180_000L);
        service.setTrackedSymbols(Set.of("BTC-USDT"));
        service.refreshExpectedSourceCoverageBaseline(
                List.of("BTC-USDT"),
                List.of("BTC-USDT"),
                List.of("BTC-USDT"));

        service.updateSourceCoverageMetrics("BTC-USDT", List.of(
                new SourceHealthService.SourceQuote(
                        "okx", new BigDecimal("50000"), BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE),
                new SourceHealthService.SourceQuote(
                        "binance", new BigDecimal("50001"), BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE)));

        ArgumentCaptor<String> globalPayloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(valueOperations, times(2)).set(
                eq("monitor:source:health:global"),
                globalPayloadCaptor.capture(),
                eq(5L),
                eq(TimeUnit.MINUTES));
        Map<String, Object> globalPayload = OBJECT_MAPPER.readValue(
                globalPayloadCaptor.getValue(),
                new TypeReference<>() {});

        assertEquals(1, globalPayload.get("trackedSymbols"));
        assertEquals(1, globalPayload.get("activeSymbols"));
        assertEquals(3, globalPayload.get("expectedSources"));
        assertEquals(1, globalPayload.get("healthySymbols"));
        assertEquals(0, globalPayload.get("degradedSymbols"));
        assertEquals(0.6667d, ((Number) globalPayload.get("globalCoverage")).doubleValue(), 1e-9);
        assertEquals("dynamicExpectedSources", globalPayload.get("coverageMode"));
        assertEquals(List.of("binance", "bybit", "okx"), globalPayload.get("expectedSourceList"));

        Map<?, ?> sourceActiveSymbols = (Map<?, ?>) globalPayload.get("sourceActiveSymbols");
        assertEquals(1, sourceActiveSymbols.get("okx"));
        assertEquals(1, sourceActiveSymbols.get("binance"));
        assertEquals(0, sourceActiveSymbols.get("bybit"));
        verify(valueOperations).set("monitor:source:coverage:global", "0.6667", 5, TimeUnit.MINUTES);
        verify(valueOperations, times(2)).set("monitor:source:degraded_symbols", "0", 5, TimeUnit.MINUTES);
    }

    @Test
    void expectedSourcesShouldUseActiveSourceInsteadOfFixedOkxFallback() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        long heartbeat = System.currentTimeMillis();
        when(valueOperations.get(anyString())).thenAnswer(invocation -> {
            String key = invocation.getArgument(0, String.class);
            return "monitor:source:last_seen:bybit".equals(key) ? String.valueOf(heartbeat) : null;
        });

        SourceHealthService service = new SourceHealthService(
                stringRedisTemplate,
                symbolMappingClient,
                disabledBinanceProperties(),
                enabledBybitProperties(),
                binanceEndpointManager);
        ReflectionTestUtils.setField(service, "sourceHealthStaleMs", 180_000L);

        assertEquals(Set.of("bybit"), service.expectedSourceSetForSymbol("SOL-USDT"));
    }

    @ParameterizedTest
    @CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void publishesExpectedSubscriptionIdentityBeforeAnySymbolHasQuotes(boolean binanceEnabled, boolean bybitEnabled) throws Exception {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(symbolMappingClient.mapStdSymbol(anyString(), anyString())).thenAnswer(invocation -> invocation.getArgument(1, String.class));
        BinanceProperties binance = new BinanceProperties();
        binance.setEnabled(binanceEnabled);
        BybitProperties bybit = new BybitProperties();
        bybit.setEnabled(bybitEnabled);
        SourceHealthService service = new SourceHealthService(stringRedisTemplate, symbolMappingClient, binance, bybit, binanceEndpointManager);
        ReflectionTestUtils.setField(service, "minHealthyCoverage", new BigDecimal("0.666"));
        ReflectionTestUtils.setField(service, "sourceHealthStaleMs", 180_000L);

        service.refreshExpectedSourceCoverageBaseline(List.of("BTC-USDT"), List.of("BTC-USDT"), List.of("BTC-USDT"));

        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(valueOperations).set(eq("monitor:source:health:global"), payload.capture(), eq(5L), eq(TimeUnit.MINUTES));
        Map<String, Object> facts = OBJECT_MAPPER.readValue(payload.getValue(), new TypeReference<>() {});
        assertEquals(0, facts.get("activeSymbols"));
        List<?> enabled = (List<?>) facts.get("expectedSourceList");
        assertEquals(true, enabled.contains("okx"));
        assertEquals(binanceEnabled, enabled.contains("binance"));
        assertEquals(bybitEnabled, enabled.contains("bybit"));
        assertEquals(1 + (binanceEnabled ? 1 : 0) + (bybitEnabled ? 1 : 0), enabled.size());
    }

    @Test
    void emptySubscriptionPlanIsPublishedWithoutWaitingForAnotherTrade() throws Exception {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        SourceHealthService service = new SourceHealthService(stringRedisTemplate, symbolMappingClient,
                enabledBinanceProperties(), enabledBybitProperties(), binanceEndpointManager);
        ReflectionTestUtils.setField(service, "minHealthyCoverage", new BigDecimal("0.666"));
        ReflectionTestUtils.setField(service, "sourceHealthStaleMs", 180_000L);
        service.updateGlobalSourceHealth(System.currentTimeMillis());
        service.refreshExpectedSourceCoverageBaseline(List.of(), List.of(), List.of());
        service.refreshExpectedSourceCoverageBaseline(List.of(), List.of(), List.of());
        service.updateSourceCoverageMetrics("BTC-USDT", List.of(new SourceHealthService.SourceQuote(
                "okx", BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE)));
        assertEquals(Set.of(), service.expectedSourceSetForSymbol("BTC-USDT"));
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(valueOperations, times(3)).set(eq("monitor:source:health:global"), payload.capture(), eq(5L), eq(TimeUnit.MINUTES));
        Map<String, Object> unknown = OBJECT_MAPPER.readValue(payload.getAllValues().getFirst(), new TypeReference<>() {});
        Map<String, Object> emptyPlan = OBJECT_MAPPER.readValue(payload.getAllValues().getLast(), new TypeReference<>() {});
        assertNull(unknown.get("expectedSourceList"));
        assertEquals(List.of(), emptyPlan.get("expectedSourceList"));
    }

    @Test
    void changedPlanExcludesOldCoverageWhileAnActualEmptyQuoteObservationStillMeasuresZero() throws Exception {
        SourceHealthService service = serviceWithEnabledSources();
        service.refreshExpectedSourceCoverageBaseline(List.of("BTC-USDT"), List.of(), List.of());
        service.updateSourceCoverageMetrics("BTC-USDT", List.of(new SourceHealthService.SourceQuote(
                "okx", BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE)));
        assertEquals(0.0d, service.currentMissingRate());
        service.refreshExpectedSourceCoverageBaseline(List.of("BTC-USDT"), List.of("BTC-USDT"), List.of("BTC-USDT"));
        assertNull(service.currentMissingRate());
        service.updateSourceCoverageMetrics("BTC-USDT", List.of());
        assertEquals(1.0d, service.currentMissingRate());

        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(valueOperations, times(4)).set(eq(RedisKeys.SOURCE_HEALTH_GLOBAL), payload.capture(), eq(5L), eq(TimeUnit.MINUTES));
        Map<String, Object> previous = OBJECT_MAPPER.readValue(payload.getAllValues().get(1), new TypeReference<>() {});
        Map<String, Object> waiting = OBJECT_MAPPER.readValue(payload.getAllValues().get(2), new TypeReference<>() {});
        Map<String, Object> observedZero = OBJECT_MAPPER.readValue(payload.getAllValues().get(3), new TypeReference<>() {});
        assertEquals(1.0d, ((Number) previous.get("globalCoverage")).doubleValue());
        assertEquals(List.of("binance", "bybit", "okx"), waiting.get("expectedSourceList"));
        assertEquals(0, waiting.get("activeSymbols"));
        assertNull(waiting.get("globalCoverage"));
        assertEquals(1, observedZero.get("activeSymbols"));
        assertEquals(1, observedZero.get("degradedSymbols"));
        assertEquals(0.0d, ((Number) observedZero.get("globalCoverage")).doubleValue());
        verify(stringRedisTemplate, times(2)).delete(RedisKeys.SOURCE_COVERAGE_GLOBAL);
    }

    @Test
    void observationStartedUnderAnOldPlanCannotReenterTheCurrentAggregate() throws Exception {
        SourceHealthService service = serviceWithEnabledSources();
        service.refreshExpectedSourceCoverageBaseline(List.of("BTC-USDT"), List.of(), List.of());
        doAnswer(invocation -> {
            service.refreshExpectedSourceCoverageBaseline(List.of("BTC-USDT"), List.of("BTC-USDT"), List.of("BTC-USDT"));
            return null;
        }).when(valueOperations).set(eq(RedisKeys.buildSourceHealthSymbolKey("BTC-USDT")), anyString(), eq(5L), eq(TimeUnit.MINUTES));

        service.updateSourceCoverageMetrics("BTC-USDT", List.of(new SourceHealthService.SourceQuote(
                "okx", BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE)));

        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(valueOperations, times(3)).set(eq(RedisKeys.SOURCE_HEALTH_GLOBAL), payload.capture(), eq(5L), eq(TimeUnit.MINUTES));
        Map<String, Object> current = OBJECT_MAPPER.readValue(payload.getValue(), new TypeReference<>() {});
        assertEquals(List.of("binance", "bybit", "okx"), current.get("expectedSourceList"));
        assertEquals(0, current.get("activeSymbols"));
        assertNull(current.get("globalCoverage"));
        assertNull(service.currentMissingRate());
    }

    private SourceHealthService serviceWithEnabledSources() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(symbolMappingClient.mapStdSymbol(anyString(), anyString())).thenAnswer(invocation -> invocation.getArgument(1, String.class));
        SourceHealthService service = new SourceHealthService(stringRedisTemplate, symbolMappingClient,
                enabledBinanceProperties(), enabledBybitProperties(), binanceEndpointManager);
        ReflectionTestUtils.setField(service, "minHealthyCoverage", new BigDecimal("0.666"));
        ReflectionTestUtils.setField(service, "sourceHealthStaleMs", 180_000L);
        return service;
    }

    private BinanceProperties enabledBinanceProperties() {
        BinanceProperties properties = new BinanceProperties();
        properties.setEnabled(true);
        return properties;
    }

    private BinanceProperties disabledBinanceProperties() {
        BinanceProperties properties = new BinanceProperties();
        properties.setEnabled(false);
        return properties;
    }

    private BybitProperties enabledBybitProperties() {
        BybitProperties properties = new BybitProperties();
        properties.setEnabled(true);
        return properties;
    }

}
