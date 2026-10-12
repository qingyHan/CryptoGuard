package com.crypto.collector.service;

import com.crypto.collector.config.BinanceProperties;
import com.crypto.collector.config.BybitProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;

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
        verify(valueOperations).set(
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

        Map<?, ?> sourceActiveSymbols = (Map<?, ?>) globalPayload.get("sourceActiveSymbols");
        assertEquals(1, sourceActiveSymbols.get("okx"));
        assertEquals(1, sourceActiveSymbols.get("binance"));
        assertEquals(0, sourceActiveSymbols.get("bybit"));
        verify(valueOperations).set("monitor:source:coverage:global", "0.6667", 5, TimeUnit.MINUTES);
        verify(valueOperations).set("monitor:source:degraded_symbols", "0", 5, TimeUnit.MINUTES);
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
