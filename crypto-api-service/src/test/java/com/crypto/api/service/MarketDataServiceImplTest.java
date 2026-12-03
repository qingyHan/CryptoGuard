package com.crypto.api.service;

import com.crypto.api.dto.MarketDataDTO;
import com.crypto.common.market.QuoteAvailability;
import com.crypto.api.entity.SymbolConfig;
import com.crypto.api.exception.ClickHouseQueryException;
import com.crypto.api.port.outbound.MarketDataQueryPort.QuoteStoreUnavailableException;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.QuoteReferenceRepository;
import com.crypto.api.repository.SymbolConfigMapper;
import com.crypto.api.service.impl.MarketDataServiceImpl;
import com.crypto.api.service.support.KlineAggregationService;
import com.crypto.api.service.support.OkxApiFallbackService;
import com.crypto.common.constants.RedisKeys;
import com.crypto.common.utils.JsonUtil;
import com.crypto.common.entity.KlineData;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MarketDataServiceImplTest {

    @Mock
    private ClickHouseRepository clickHouseRepository;

    @Mock
    private QuoteReferenceRepository quoteReferenceRepository;

    @Mock
    private SymbolConfigMapper symbolConfigMapper;

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ValueOperations<String, String> stringValueOperations;

    @Mock
    private OkxApiFallbackService okxApiFallbackService;

    @Mock
    private KlineAggregationService klineAggregationService;

    private MarketDataServiceImpl marketDataService;
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private java.util.function.LongSupplier testClock = System::currentTimeMillis;

    @BeforeEach
    void setUp() {
        lenient().when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        marketDataService = new MarketDataServiceImpl(
                clickHouseRepository,
                symbolConfigMapper,
                stringRedisTemplate,
                okxApiFallbackService,
                klineAggregationService,
                new ObjectMapper(), registry, quoteReferenceRepository);
        ReflectionTestUtils.setField(marketDataService, "clock", testClock);
    }

    @Test
    void currentQuoteDoesNotDependOnAnAvailableHistoricalChangeReference() {
        when(quoteReferenceRepository.findFiveMinuteOpen("BTC-USDT"))
                .thenThrow(new ClickHouseQueryException("canonical.kline.openBefore", new IllegalStateException()));
        when(stringValueOperations.get(RedisKeys.buildMarketFusedStateKey("BTC-USDT")))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", 63000)));

        MarketDataDTO.PriceData current = marketDataService.getRealtimePrice("BTC-USDT");
        assertEquals(QuoteAvailability.AVAILABLE, current.getAvailability());
        assertEquals(0, new BigDecimal("63000").compareTo(current.getPrice()));
        assertNull(current.getChangePercent());
        Map<String, Object> fused = marketDataService.getFusedTicker("BTC-USDT");
        assertEquals(QuoteAvailability.AVAILABLE, fused.get("availability"));
        assertEquals(0, new BigDecimal("63000").compareTo((BigDecimal) fused.get("fusedPrice")));
        assertNull(fused.get("changePercent"));
        assertEquals(2, registry.get("market.quote.reference.errors").counter().count());
    }

    @Test
    void requiredKlineFailureDoesNotTriggerAReferenceQuery() {
        var failure = new ClickHouseQueryException("canonical.kline.latest", new IllegalStateException());
        when(clickHouseRepository.queryLatestCanonicalKline("BTC-USDT", "1m")).thenThrow(failure);

        assertEquals(failure, assertThrows(ClickHouseQueryException.class,
                () -> marketDataService.getRealtimePrice("BTC-USDT")));
        assertEquals(failure, assertThrows(ClickHouseQueryException.class,
                () -> marketDataService.getFusedTicker("BTC-USDT")));
        verifyNoInteractions(quoteReferenceRepository);
        assertEquals(0, registry.get("market.quote.reference.errors").counter().count());
    }

    @Test
    void snapshotExpiringDuringTheReferenceQueryUsesTheHistoricalQuote() {
        long[] now = {1_000_000L};
        ReflectionTestUtils.setField(marketDataService, "clock", (java.util.function.LongSupplier) () -> now[0]);
        when(stringValueOperations.get(RedisKeys.buildMarketFusedStateKey("BTC-USDT")))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", 63_000, "validUntil", now[0] + 100)));
        when(quoteReferenceRepository.findFiveMinuteOpen("BTC-USDT")).thenAnswer(invocation -> {
            now[0] += 100;
            return new BigDecimal("60000");
        });
        when(clickHouseRepository.queryLatestCanonicalKline("BTC-USDT", "1m"))
                .thenReturn(kline("BTC-USDT", "1m", "60000", "61200"));

        Map<String, Object> response = marketDataService.getFusedTicker("BTC-USDT");
        assertEquals(QuoteAvailability.UNAVAILABLE, response.get("availability"));
        assertEquals(MarketDataDTO.QuoteOrigin.HISTORICAL_KLINE, response.get("quoteOrigin"));
        assertEquals(0, new BigDecimal("2").compareTo((BigDecimal) response.get("changePercent")));
        verify(quoteReferenceRepository).findFiveMinuteOpen("BTC-USDT");
    }

    @Test
    void tradingQuoteReadsOnlyTheQualifiedProjectionAndRejectsItsExpiredValue() {
        long[] now = {Instant.parse("2026-11-13T08:00:00Z").toEpochMilli()};
        testClock = () -> now[0];
        ReflectionTestUtils.setField(marketDataService, "clock", testClock);
        when(stringValueOperations.get(RedisKeys.buildMarketFusedStateKey("BTC-USDT")))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", 63000, "validUntil", now[0] + 100)));

        MarketDataDTO.PriceData quote = marketDataService.getCurrentQuote("BTC-USDT", "fused");
        assertEquals(QuoteAvailability.AVAILABLE, quote.getAvailability());
        assertNull(quote.getChangePercent());
        now[0] += 100;
        assertNull(marketDataService.getCurrentQuote("BTC-USDT", "fused"));
        verifyNoInteractions(clickHouseRepository, okxApiFallbackService);
        verify(stringValueOperations, never()).get(RedisKeys.buildPriceKey("BTC-USDT"));
    }

    @Test
    void tradingQuoteRequiresCompleteVersionAndCoherentDeadlineForEveryOrigin() {
        record QuoteCase(String name, Object generation, Long observedAt, Long deadline, boolean current) { }
        atTime(Instant.ofEpochMilli(29));
        List<QuoteCase> cases = List.of(
                new QuoteCase("complete", 10L, 10L, 30L, true),
                new QuoteCase("missing generation", null, 10L, 30L, false),
                new QuoteCase("zero generation", 0L, 10L, 30L, false),
                new QuoteCase("negative generation", -1L, 10L, 30L, false),
                new QuoteCase("fractional generation", new BigDecimal("10.5"), 10L, 30L, false),
                new QuoteCase("string generation", "10", 10L, 30L, false),
                new QuoteCase("deadline equals observation", 10L, 30L, 30L, false),
                new QuoteCase("deadline before observation", 10L, 31L, 30L, false),
                new QuoteCase("deadline equals generation", 30L, 10L, 30L, false),
                new QuoteCase("deadline before generation", 31L, 10L, 30L, false),
                new QuoteCase("deadline reached", 10L, 10L, 29L, false),
                new QuoteCase("forward event within deadline", 29L, 30L, 40L, true));
        for (String source : List.of("fused", "okx")) {
            boolean fused = "fused".equals(source);
            String key = fused ? RedisKeys.buildMarketFusedStateKey("BTC-USDT")
                    : RedisKeys.buildMarketSourceStateKey(source, "BTC-USDT");
            for (QuoteCase candidate : cases) {
                Map<String, Object> snapshot = new java.util.LinkedHashMap<>();
                snapshot.put(fused ? "fusedPrice" : "price", 63000);
                snapshot.put(fused ? "timestamp" : "eventTime", candidate.observedAt());
                snapshot.put("availability", QuoteAvailability.AVAILABLE);
                snapshot.put("generatedAt", candidate.generation());
                snapshot.put("validUntil", candidate.deadline());
                when(stringValueOperations.get(key)).thenReturn(JsonUtil.toJson(snapshot));

                assertEquals(candidate.current(), marketDataService.getCurrentQuote("BTC-USDT", source) != null,
                        source + ": " + candidate.name());
            }
        }
        verifyNoInteractions(clickHouseRepository, okxApiFallbackService);
    }

    @Test
    void historicalMinuteChangeCannotStandInForTheFiveMinuteReference() {
        when(stringValueOperations.get(anyString())).thenReturn(null);
        when(stringValueOperations.get(RedisKeys.buildPriceKey("BTC-USDT")))
                .thenReturn(JsonUtil.toJson(MarketDataDTO.PriceData.builder()
                        .symbol("BTC-USDT").quoteOrigin(MarketDataDTO.QuoteOrigin.HISTORICAL_KLINE)
                        .price(new BigDecimal("63000")).changePercent(new BigDecimal("10"))
                        .updateTime(Instant.parse("2026-11-13T08:00:00Z")).build()));
        when(clickHouseRepository.queryLatestCanonicalKline("ETH-USDT", "1m"))
                .thenReturn(kline("ETH-USDT", "1m", "100", "110"));

        MarketDataDTO.PriceData cached = marketDataService.getRealtimePrice("BTC-USDT");
        MarketDataDTO.PriceData historical = marketDataService.getRealtimePrice("ETH-USDT");
        assertEquals(0, new BigDecimal("63000").compareTo(cached.getPrice()));
        assertNull(cached.getChangePercent());
        assertEquals(0, new BigDecimal("110").compareTo(historical.getPrice()));
        assertNull(historical.getChangePercent());
    }

    @Test
    void quoteChangeInvalidatesTheCachedRealtimeValueBeforeItsNormalTtl() {
        when(stringValueOperations.get(RedisKeys.buildMarketFusedStateKey("BTC-USDT")))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", 63000)), JsonUtil.toJson(Map.of(
                        "availability", "UNAVAILABLE", "generatedAt", System.currentTimeMillis())));
        when(stringValueOperations.get(RedisKeys.buildPriceKey("BTC-USDT"))).thenReturn(null);
        assertEquals(QuoteAvailability.AVAILABLE, marketDataService.getRealtimePrice("BTC-USDT").getAvailability());

        marketDataService.onRealtimeQuoteChanged("BTC-USDT", QuoteAvailability.UNAVAILABLE);

        assertNull(marketDataService.getRealtimePrice("BTC-USDT"));
        verify(stringValueOperations, times(2)).get(RedisKeys.buildMarketFusedStateKey("BTC-USDT"));
    }

    @Test
    void realtimeProcessCacheCannotExtendTheSnapshotDeadline() {
        long[] now = {Instant.parse("2026-11-12T08:00:00Z").toEpochMilli()};
        testClock = () -> now[0];
        ReflectionTestUtils.setField(marketDataService, "clock", testClock);
        when(stringValueOperations.get(RedisKeys.buildMarketFusedStateKey("BTC-USDT")))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", 63000, "validUntil", now[0] + 100)));
        when(stringValueOperations.get(RedisKeys.buildPriceKey("BTC-USDT"))).thenReturn(null);
        when(clickHouseRepository.queryLatestCanonicalKline("BTC-USDT", "1m"))
                .thenReturn(kline("BTC-USDT", "1m", "60000", "61000"));

        MarketDataDTO.PriceData current = marketDataService.getRealtimePrice("BTC-USDT");
        assertEquals(QuoteAvailability.AVAILABLE, current.getAvailability());
        assertEquals(Instant.ofEpochMilli(now[0] + 100), current.getValidUntil());
        now[0] += 100;
        MarketDataDTO.PriceData fallback = marketDataService.getRealtimePrice("BTC-USDT");

        assertEquals(MarketDataDTO.QuoteOrigin.HISTORICAL_KLINE, fallback.getQuoteOrigin());
        assertEquals(QuoteAvailability.UNAVAILABLE, fallback.getAvailability());
        assertEquals(0, new BigDecimal("61000").compareTo(fallback.getPrice()));
        verify(stringValueOperations, times(2)).get(RedisKeys.buildMarketFusedStateKey("BTC-USDT"));
    }

    @Test
    void withdrawnFusedStateCannotBeResurrectedByTheProcessPriceCache() {
        long generation = System.currentTimeMillis();
        when(stringValueOperations.get(RedisKeys.buildMarketFusedStateKey("BTC-USDT")))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", 63000)), JsonUtil.toJson(Map.of(
                        "availability", "UNAVAILABLE", "generatedAt", generation + 1,
                        "timestamp", Instant.ofEpochMilli(generation + 1).toString())));
        when(stringValueOperations.get(RedisKeys.buildPriceKey("BTC-USDT"))).thenReturn(null);
        when(clickHouseRepository.queryLatestCanonicalKline("BTC-USDT", "1m"))
                .thenReturn(kline("BTC-USDT", "1m", "60000", "61000"));
        assertEquals(QuoteAvailability.AVAILABLE, marketDataService.getRealtimePrice("BTC-USDT").getAvailability());

        Map<String, Object> fallback = marketDataService.getFusedTicker("BTC-USDT");

        assertEquals(QuoteAvailability.UNAVAILABLE, fallback.get("availability"));
        assertEquals(MarketDataDTO.QuoteOrigin.HISTORICAL_KLINE, fallback.get("quoteOrigin"));
        assertEquals(generation + 1, fallback.get("generatedAt"));
        assertEquals(0, new BigDecimal("61000").compareTo((BigDecimal) fallback.get("fusedPrice")));
    }

    @Test
    void cachedFusedQuoteKeepsItsOriginalTimestampAcrossReadPaths() {
        Instant observed = Instant.parse("2026-04-16T12:00:00Z");
        atTime(observed.plusSeconds(1));
        Map<String, Object> rolling = Map.of("okx", Map.of("status", "STALE", "effectiveFactor", 1));
        when(stringValueOperations.get(RedisKeys.buildMarketFusedStateKey("BTC-USDT")))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", 63000, "timestamp", observed.toString(),
                        "sourceEventTimes", Map.of("okx", observed.minusSeconds(60).toEpochMilli()),
                        "sourceRollingTrust", rolling, "sourceTrust", Map.of("okx", 1))));
        when(symbolConfigMapper.selectList(any())).thenReturn(List.of(symbol("BTC-USDT", "BTC", "USDT")));
        when(clickHouseRepository.queryCanonical24hStatisticsBatch(List.of("BTC-USDT")))
                .thenReturn(Map.of("BTC-USDT", stats("64000", "60000", "120", "7440000")));

        assertEquals(observed, marketDataService.getRealtimePrice("BTC-USDT").getUpdateTime());
        assertEquals(MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT, marketDataService.getRealtimePrice("BTC-USDT").getQuoteOrigin());
        assertEquals(observed, marketDataService.getMarketDataList().get(0).getTimestamp());
        assertEquals(observed, marketDataService.getFusedTicker("BTC-USDT").get("timestamp"));
        assertEquals(rolling, marketDataService.getFusedTicker("BTC-USDT").get("sourceRollingTrust"));
        assertEquals(Map.of("okx", BigDecimal.ONE),
                marketDataService.getFusedTicker("BTC-USDT").get("sourceTrust"));
        assertEquals(Map.of("okx", observed.minusSeconds(60).toEpochMilli()),
                marketDataService.getFusedTicker("BTC-USDT").get("sourceEventTimes"));
    }

    @Test
    void missingSnapshotTimestampIsRejectedRatherThanInvented() {
        when(stringValueOperations.get(RedisKeys.buildMarketFusedStateKey("BTC-USDT")))
                .thenReturn(JsonUtil.toJson(Map.of("fusedPrice", 63000)));

        assertNull(marketDataService.getRealtimePrice("BTC-USDT"));
        assertNull(marketDataService.getFusedTicker("BTC-USDT").get("timestamp"));
        verifyNoInteractions(quoteReferenceRepository);
    }

    @Test
    void sourceQuoteUsesExchangeEventTime() {
        Instant observed = Instant.parse("2026-04-16T12:00:00Z");
        atTime(observed.plusSeconds(1));
        when(stringValueOperations.get(RedisKeys.buildMarketSourceStateKey("okx", "BTC-USDT")))
                .thenReturn(availableSnapshot(Map.of("price", 63000, "eventTime", observed.toEpochMilli())));

        assertEquals(observed, marketDataService.getRealtimePrice("BTC-USDT", "okx").getUpdateTime());
    }

    @Test
    void fusedTickerPassesOnTheThresholdsTheFusionUsed() {
        // FR-25
        atTime(Instant.parse("2026-04-16T12:00:01Z"));
        when(stringValueOperations.get(RedisKeys.buildMarketFusedStateKey("BTC-USDT")))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", 63000, "timestamp", "2026-04-16T12:00:00Z",
                        "thresholds", Map.of("exclusionTrust", 0.2, "deviationSigma", 3.0,
                                "deviationPenaltyPerSigma", 0.25, "deviationMaxPenalty", 0.8))));

        assertEquals(Map.of("exclusionTrust", new BigDecimal("0.2"), "deviationSigma", new BigDecimal("3.0"),
                        "deviationPenaltyPerSigma", new BigDecimal("0.25"), "deviationMaxPenalty", new BigDecimal("0.8")),
                marketDataService.getFusedTicker("BTC-USDT").get("thresholds"));
    }

    @Test
    void priceOnlyFallbackCannotEstablishAnAvailableQuote() {
        when(stringValueOperations.get(RedisKeys.buildMarketFusedStateKey("BTC-USDT"))).thenReturn(null);
        lenient().when(stringValueOperations.get(RedisKeys.buildMarketFusedPriceKey("BTC-USDT"))).thenReturn("63000");
        when(stringValueOperations.get(RedisKeys.buildPriceKey("BTC-USDT"))).thenReturn(null);

        assertNull(marketDataService.getRealtimePrice("BTC-USDT"));
        assertNull(marketDataService.getFusedTicker("BTC-USDT").get("timestamp"));
    }

    @Test
    void redisOutageFallsBackToTheLatestKlineWithoutWaitingOnRedisAgain() {
        // N-10：此前 Redis 不可用时一次行情读依次访问 Redis 多次，每次等满超时（实测公开行情 15 s 后 504）
        when(stringValueOperations.get(anyString())).thenThrow(new RedisConnectionFailureException("redis down"));
        when(clickHouseRepository.queryLatestCanonicalKline(anyString(), eq("1m")))
                .thenReturn(kline("BTC-USDT", "1m", "60000", "61000"));

        MarketDataDTO.PriceData btc = marketDataService.getRealtimePrice("BTC-USDT");
        MarketDataDTO.PriceData eth = marketDataService.getRealtimePrice("ETH-USDT");

        assertEquals(MarketDataDTO.QuoteOrigin.HISTORICAL_KLINE, btc.getQuoteOrigin(), "降级来源如实标注");
        assertEquals(0, new BigDecimal("61000").compareTo(btc.getPrice()));
        assertEquals(MarketDataDTO.QuoteOrigin.HISTORICAL_KLINE, eth.getQuoteOrigin());
        assertEquals(MarketDataDTO.QuoteOrigin.HISTORICAL_KLINE,
                marketDataService.getFusedTicker("SOL-USDT").get("quoteOrigin"));
        verify(stringValueOperations, times(1)).get(anyString());
        verify(stringValueOperations, never()).set(anyString(), anyString(), anyLong(), any(TimeUnit.class));
    }

    @Test
    void redisIsTriedAgainOnceTheBackoffHasPassed() {
        long[] now = {1_000_000L};
        ReflectionTestUtils.setField(marketDataService, "clock", (java.util.function.LongSupplier) () -> now[0]);
        when(stringValueOperations.get(anyString()))
                .thenThrow(new RedisConnectionFailureException("redis down"))
                .thenReturn(null);
        when(clickHouseRepository.queryLatestCanonicalKline(anyString(), eq("1m")))
                .thenReturn(kline("BTC-USDT", "1m", "60000", "61000"));

        marketDataService.getRealtimePrice("BTC-USDT");
        now[0] += MarketDataServiceImpl.REDIS_BACKOFF_MS + 1;
        marketDataService.getRealtimePrice("ETH-USDT");

        // 退避过后重新访问 Redis（这次正常回答 null，于是走完 Redis 的各个键）
        verify(stringValueOperations, org.mockito.Mockito.atLeast(2)).get(anyString());
    }

    @Test
    void currentQuoteDistinguishesRedisReadFailureBackoffAndConfirmedAbsence() {
        long[] now = {1_000_000L};
        ReflectionTestUtils.setField(marketDataService, "clock", (java.util.function.LongSupplier) () -> now[0]);
        var readFailure = new RedisConnectionFailureException("redis down");
        when(stringValueOperations.get(anyString())).thenThrow(readFailure).thenReturn(null);

        var unavailable = assertThrows(QuoteStoreUnavailableException.class,
                () -> marketDataService.getCurrentQuote("BTC-USDT", "fused"));
        assertSame(readFailure, unavailable.getCause());
        var backoff = assertThrows(QuoteStoreUnavailableException.class,
                () -> marketDataService.getCurrentQuote("ETH-USDT", "fused"));
        assertNull(backoff.getCause());
        verify(stringValueOperations, times(1)).get(anyString());

        now[0] += MarketDataServiceImpl.REDIS_BACKOFF_MS;
        assertNull(marketDataService.getCurrentQuote("ETH-USDT", "fused"));
        verify(stringValueOperations, times(2)).get(anyString());
        verifyNoInteractions(clickHouseRepository, quoteReferenceRepository);
    }

    @Test
    void klineFallbackKeepsHistoricalCloseTime() {
        when(clickHouseRepository.queryLatestCanonicalKline("BTC-USDT", "1m"))
                .thenReturn(kline("BTC-USDT", "1m", "60000", "61000"));

        assertEquals(Instant.parse("2026-04-16T12:01:00Z"),
                marketDataService.getFusedTicker("BTC-USDT").get("timestamp"));
        assertEquals(MarketDataDTO.QuoteOrigin.HISTORICAL_KLINE,
                marketDataService.getFusedTicker("BTC-USDT").get("quoteOrigin"));
        assertNull(marketDataService.getFusedTicker("BTC-USDT").get("confidence"));
        assertEquals(MarketDataDTO.QuoteOrigin.HISTORICAL_KLINE,
                marketDataService.getRealtimePrice("BTC-USDT").getQuoteOrigin());
    }

    @Test
    void legacyRedisPriceDoesNotAcquireKnownOrigin() {
        when(stringValueOperations.get(RedisKeys.buildMarketFusedStateKey("BTC-USDT"))).thenReturn(null);
        when(stringValueOperations.get(RedisKeys.buildPriceKey("BTC-USDT")))
                .thenReturn("{\"symbol\":\"BTC-USDT\",\"price\":100}");
        assertEquals(MarketDataDTO.QuoteOrigin.UNKNOWN, marketDataService.getRealtimePrice("BTC-USDT").getQuoteOrigin());
        assertEquals(MarketDataDTO.QuoteOrigin.UNKNOWN, marketDataService.getFusedTicker("BTC-USDT").get("quoteOrigin"));
    }

    @Test
    void historicalOriginSurvivesRedisAndLocalCacheCopies() {
        when(stringValueOperations.get(RedisKeys.buildMarketFusedStateKey("BTC-USDT"))).thenReturn(null);
        when(stringValueOperations.get(RedisKeys.buildPriceKey("BTC-USDT")))
                .thenReturn(JsonUtil.toJson(MarketDataDTO.PriceData.builder().symbol("BTC-USDT")
                        .price(BigDecimal.ONE).quoteOrigin(MarketDataDTO.QuoteOrigin.HISTORICAL_KLINE).build()));
        assertEquals(MarketDataDTO.QuoteOrigin.HISTORICAL_KLINE, marketDataService.getRealtimePrice("BTC-USDT").getQuoteOrigin());
        assertEquals(MarketDataDTO.QuoteOrigin.HISTORICAL_KLINE, marketDataService.getRealtimePrice("BTC-USDT").getQuoteOrigin());
    }

    @Test
    void marketStatisticsDoesNotCombineDifferentQuoteCurrencies() {
        when(symbolConfigMapper.selectList(any())).thenReturn(List.of(
                symbol("BTC-USDT", "BTC", "USDT"), symbol("ETH-BTC", "ETH", "BTC")));
        when(clickHouseRepository.queryCanonical24hStatisticsBatch(any())).thenReturn(Map.of(
                "BTC-USDT", stats("65000", "60000", "120", "7440000"),
                "ETH-BTC", stats("0.04", "0.02", "2", "0.06")));
        when(stringValueOperations.get("market:fused:BTC-USDT"))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", 63000)));
        when(stringValueOperations.get("market:fused:ETH-BTC"))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", "0.03")));

        MarketDataDTO.MarketStatistics statistics = marketDataService.getMarketStatistics();
        assertNull(statistics.getTotalVolume24h());
        assertNull(statistics.getVolumeQuoteCurrency());
    }

    @Test
    void missingMarketDoesNotDiluteAverageOrPretendAggregateIsComplete() {
        when(symbolConfigMapper.selectList(any())).thenReturn(List.of(
                symbol("BTC-USDT", "BTC", "USDT"), symbol("ETH-USDT", "ETH", "USDT")));
        when(clickHouseRepository.queryCanonical24hStatisticsBatch(any())).thenReturn(Map.of(
                "BTC-USDT", stats("65000", "60000", "120", "7440000")));
        when(stringValueOperations.get("market:fused:BTC-USDT"))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", 63000)));

        MarketDataDTO.MarketStatistics statistics = marketDataService.getMarketStatistics();
        assertEquals(0, new BigDecimal("5").compareTo(statistics.getAvgChangePercent()));
        assertNull(statistics.getTotalVolume24h());
        assertEquals(1, statistics.getRisingCount());
        assertEquals(0, statistics.getFlatCount());
    }

    @Test
    void malformedActiveSymbolsAreSkippedWithoutMakingVolumeLookComplete() {
        when(symbolConfigMapper.selectList(any())).thenReturn(List.of(
                symbol(null, "BTC", "USDT"), symbol(" ", "ETH", "USDT"), symbol("BTC-USDT", "BTC", "USDT")));
        when(clickHouseRepository.queryCanonical24hStatisticsBatch(List.of("BTC-USDT"))).thenReturn(Map.of(
                "BTC-USDT", stats("65000", "60000", "120", "7440000")));
        when(stringValueOperations.get("market:fused:BTC-USDT"))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", 63000)));

        MarketDataDTO.MarketStatistics statistics = marketDataService.getMarketStatistics();

        assertEquals(3, statistics.getTotalSymbols());
        assertEquals(1, statistics.getRisingCount());
        assertNull(statistics.getTotalVolume24h());
    }

    @Test
    void unusableNumericSnapshotPriceStillAllowsMinuteReference() {
        when(symbolConfigMapper.selectList(any())).thenReturn(List.of(symbol("BTC-USDT", "BTC", "USDT")));
        when(clickHouseRepository.queryCanonical24hStatisticsBatch(List.of("BTC-USDT"))).thenReturn(Map.of(
                "BTC-USDT", stats("65000", "60000", "120", "7440000")));
        when(stringValueOperations.get("market:fused:BTC-USDT"))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", 63000)).replace(
                        "\"fusedPrice\":63000", "\"fusedPrice\":1e309"));
        when(clickHouseRepository.queryLatestCanonicalKline("BTC-USDT", "1m"))
                .thenReturn(kline("BTC-USDT", "1m", "60000", "61000"));

        MarketDataDTO.MarketStatistics statistics = marketDataService.getMarketStatistics();

        assertEquals(1, statistics.getRisingCount());
        assertEquals(0, new BigDecimal("61000").compareTo(statistics.getTopGainer().getLastPrice()));
    }

    @Test
    void unexpectedAggregationFailureDoesNotReturnASuccessfulSummary() {
        when(symbolConfigMapper.selectList(any())).thenReturn(List.of(symbol("BTC-USDT", "BTC", "USDT")));
        when(clickHouseRepository.queryCanonical24hStatisticsBatch(List.of("BTC-USDT"))).thenReturn(Map.of(
                "BTC-USDT", stats("65000", "60000", "120", "7440000")));
        when(stringValueOperations.get("market:fused:BTC-USDT"))
                .thenThrow(new IllegalStateException("synthetic unexpected failure"));

        assertThrows(IllegalStateException.class, () -> marketDataService.getMarketStatistics());
    }

    @Test
    void getMarketDataListShouldReuseShortLivedSnapshotAndAvoidDuplicateHydration() {
        when(symbolConfigMapper.selectList(any())).thenReturn(List.of(
                symbol("BTC-USDT", "BTC", "USDT"),
                symbol("ETH-USDT", "ETH", "USDT")));
        when(clickHouseRepository.queryCanonical24hStatisticsBatch(List.of("BTC-USDT", "ETH-USDT"))).thenReturn(Map.of(
                "BTC-USDT", stats("65000", "60000", "120", "7440000"),
                "ETH-USDT", stats("3300", "3000", "400", "1240000")));

        when(stringValueOperations.get("market:fused:BTC-USDT"))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", new BigDecimal("62000.12"))));
        when(stringValueOperations.get("market:fused:ETH-USDT"))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", new BigDecimal("3100.45"))));

        List<MarketDataDTO> first = marketDataService.getMarketDataList();
        List<MarketDataDTO> second = marketDataService.getMarketDataList();

        assertEquals(2, first.size());
        assertEquals(2, second.size());
        assertNotSame(first, second);
        assertNotSame(first.get(0), second.get(0));
        assertEquals(first.get(0).getSymbol(), second.get(0).getSymbol());
        assertEquals(QuoteAvailability.AVAILABLE, second.get(0).getAvailability());
        assertEquals(MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT, second.get(0).getQuoteOrigin());
        assertNotNull(second.get(0).getValidUntil());
        assertEquals(first.get(0).getValidUntil(), second.get(0).getValidUntil());
        assertEquals(first.get(0).getGeneratedAt(), second.get(0).getGeneratedAt());

        verify(symbolConfigMapper, times(1)).selectList(any());
        verify(clickHouseRepository, times(1)).queryCanonical24hStatisticsBatch(List.of("BTC-USDT", "ETH-USDT"));
        verify(clickHouseRepository, never()).getCanonicalOpenPriceBeforeBatch(any(), anyInt());
        verify(clickHouseRepository, never()).query24hStatistics(anyString());
        verify(clickHouseRepository, never()).queryKlineByTimeOffset(anyString(), anyString(), anyInt());
        verify(okxApiFallbackService, never()).fetchTicker(anyString());
    }

    @Test
    void quoteUpdatesPreserveListBatchingButWithdrawalAndRecoveryInvalidateIt() {
        when(symbolConfigMapper.selectList(any())).thenReturn(List.of(symbol("BTC-USDT", "BTC", "USDT")));
        when(clickHouseRepository.queryCanonical24hStatisticsBatch(List.of("BTC-USDT")))
                .thenReturn(Map.of("BTC-USDT", stats("65000", "60000", "120", "7440000")));
        String available = availableSnapshot(Map.of("fusedPrice", 63000));
        when(stringValueOperations.get(RedisKeys.buildMarketFusedStateKey("BTC-USDT")))
                .thenReturn(available, JsonUtil.toJson(Map.of("availability", "UNAVAILABLE",
                        "generatedAt", testClock.getAsLong())), available);

        assertEquals(QuoteAvailability.AVAILABLE, marketDataService.getMarketDataList().get(0).getAvailability());
        marketDataService.onRealtimeQuoteChanged("BTC-USDT", QuoteAvailability.AVAILABLE);
        assertEquals(QuoteAvailability.AVAILABLE, marketDataService.getMarketDataList().get(0).getAvailability());
        marketDataService.onRealtimeQuoteChanged("ETH-USDT", QuoteAvailability.UNAVAILABLE);
        assertEquals(QuoteAvailability.AVAILABLE, marketDataService.getMarketDataList().get(0).getAvailability());
        verify(clickHouseRepository, times(1)).queryCanonical24hStatisticsBatch(List.of("BTC-USDT"));

        marketDataService.onRealtimeQuoteChanged("BTC-USDT", QuoteAvailability.UNAVAILABLE);
        assertEquals(QuoteAvailability.UNAVAILABLE, marketDataService.getMarketDataList().get(0).getAvailability());
        marketDataService.onRealtimeQuoteChanged("BTC-USDT", QuoteAvailability.AVAILABLE);
        assertEquals(QuoteAvailability.AVAILABLE, marketDataService.getMarketDataList().get(0).getAvailability());
        verify(clickHouseRepository, times(3)).queryCanonical24hStatisticsBatch(List.of("BTC-USDT"));
    }

    @Test
    void marketListProcessCacheDoesNotExtendAQuotesDeadline() {
        long[] now = {Instant.parse("2026-11-12T08:00:00Z").toEpochMilli()};
        testClock = () -> now[0];
        ReflectionTestUtils.setField(marketDataService, "clock", testClock);
        when(symbolConfigMapper.selectList(any())).thenReturn(List.of(symbol("BTC-USDT", "BTC", "USDT")));
        when(clickHouseRepository.queryCanonical24hStatisticsBatch(List.of("BTC-USDT")))
                .thenReturn(Map.of("BTC-USDT", stats("65000", "60000", "120", "7440000")));
        when(stringValueOperations.get(RedisKeys.buildMarketFusedStateKey("BTC-USDT")))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", 63000, "validUntil", now[0] + 100)));

        assertEquals(QuoteAvailability.AVAILABLE, marketDataService.getMarketDataList().get(0).getAvailability());
        now[0] += 100;
        MarketDataDTO unavailable = marketDataService.getMarketDataList().get(0);
        assertEquals("BTC-USDT", unavailable.getSymbol());
        assertEquals(QuoteAvailability.UNAVAILABLE, unavailable.getAvailability());
        assertNull(unavailable.getPrice());
        assertNull(unavailable.getTimestamp());
        assertNull(unavailable.getChange24h());
        assertNull(unavailable.getVolume24h());
        verify(clickHouseRepository, times(2)).queryCanonical24hStatisticsBatch(List.of("BTC-USDT"));
    }

    @Test
    void getMarketDataListShouldFallbackToDefaultSymbolsWhenNoConfigExists() {
        when(symbolConfigMapper.selectList(any())).thenReturn(List.of());
        when(clickHouseRepository.queryCanonical24hStatisticsBatch(List.of("BTC-USDT", "ETH-USDT", "BNB-USDT", "SOL-USDT")))
                .thenReturn(Map.of());
        when(okxApiFallbackService.fetchTicker(anyString())).thenReturn(null);

        List<MarketDataDTO> marketDataList = marketDataService.getMarketDataList();

        assertEquals(List.of("BTC-USDT", "ETH-USDT", "BNB-USDT", "SOL-USDT"),
                marketDataList.stream().map(MarketDataDTO::getSymbol).toList());
        verify(symbolConfigMapper, times(1)).selectList(any());
        verify(clickHouseRepository, times(1))
                .queryCanonical24hStatisticsBatch(List.of("BTC-USDT", "ETH-USDT", "BNB-USDT", "SOL-USDT"));
        verify(okxApiFallbackService, times(4)).fetchTicker(anyString());
    }

    @Test
    void getMarketStatisticsShouldUseBatchQueriesAndDeriveTopMover() {
        when(symbolConfigMapper.selectList(any())).thenReturn(List.of(
                symbol("BTC-USDT", "BTC", "USDT"),
                symbol("ETH-USDT", "ETH", "USDT")));
        when(clickHouseRepository.queryCanonical24hStatisticsBatch(List.of("BTC-USDT", "ETH-USDT"))).thenReturn(Map.of(
                "BTC-USDT", stats("65000", "60000", "120", "7440000"),
                "ETH-USDT", stats("3200", "3100", "400", "1240000")));
        when(stringValueOperations.get("market:fused:BTC-USDT"))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", new BigDecimal("63000"))));
        when(stringValueOperations.get("market:fused:ETH-USDT"))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", new BigDecimal("3000"))));

        MarketDataDTO.MarketStatistics statistics = marketDataService.getMarketStatistics();

        assertEquals(2, statistics.getTotalSymbols());
        assertEquals(1, statistics.getRisingCount());
        assertEquals(1, statistics.getFallingCount());
        assertEquals("BTC-USDT", statistics.getTopGainer().getSymbol());
        assertEquals("ETH-USDT", statistics.getTopLoser().getSymbol());
        assertEquals(0, new BigDecimal("8680000").compareTo(statistics.getTotalVolume24h()));
        assertEquals("USDT", statistics.getVolumeQuoteCurrency());
        verify(clickHouseRepository, times(1)).queryCanonical24hStatisticsBatch(List.of("BTC-USDT", "ETH-USDT"));
        verify(clickHouseRepository, never()).getCanonicalOpenPriceBeforeBatch(any(), anyInt());
        verify(clickHouseRepository, never()).getOpenPriceBefore(anyString(), anyInt());
    }

    @Test
    void getEnabledSymbolsShouldUseBatchQueriesInsteadOfPerSymbolHydration() {
        when(symbolConfigMapper.selectList(any())).thenReturn(List.of(
                symbol("BTC-USDT", "BTC", "USDT"),
                symbol("ETH-USDT", "ETH", "USDT")));
        when(clickHouseRepository.queryCanonical24hStatisticsBatch(List.of("BTC-USDT", "ETH-USDT"))).thenReturn(Map.of(
                "BTC-USDT", stats("65000", "60000", "120", "7440000"),
                "ETH-USDT", stats("3300", "3000", "400", "1240000")));
        when(stringValueOperations.get("market:fused:BTC-USDT"))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", new BigDecimal("62000"))));
        when(stringValueOperations.get("market:fused:ETH-USDT"))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", new BigDecimal("3100"))));

        List<MarketDataDTO.SymbolInfo> symbols = marketDataService.getEnabledSymbols();

        assertEquals(2, symbols.size());
        assertEquals("BTC-USDT", symbols.get(0).getSymbol());
        assertEquals(0, new BigDecimal("62000").compareTo(symbols.get(0).getLastPrice()));
        assertEquals(0, new BigDecimal("120").compareTo(symbols.get(0).getVolume24h()));
        verify(clickHouseRepository, times(1)).queryCanonical24hStatisticsBatch(List.of("BTC-USDT", "ETH-USDT"));
        verify(clickHouseRepository, never()).getCanonicalOpenPriceBeforeBatch(any(), anyInt());
        verify(clickHouseRepository, never()).query24hStatistics(anyString());
        verify(clickHouseRepository, never()).queryLatestCanonicalKline(anyString(), anyString());
    }

    @Test
    void getAllSymbolsShouldAvoidClickHouseFallbackWhenListOnlyNeedsCatalogData() {
        when(symbolConfigMapper.selectList(any())).thenReturn(List.of(
                symbol("DOGE-USDT", "DOGE", "USDT")));
        when(clickHouseRepository.queryCanonical24hStatisticsBatch(List.of("DOGE-USDT"))).thenReturn(Map.of());

        List<MarketDataDTO.SymbolInfo> symbols = marketDataService.getAllSymbols();

        assertEquals(1, symbols.size());
        assertEquals("DOGE-USDT", symbols.get(0).getSymbol());
        assertNull(symbols.get(0).getLastPrice());
        assertNull(symbols.get(0).getVolume24h());
        verify(clickHouseRepository, never()).queryLatestCanonicalKline(anyString(), anyString());
        verify(clickHouseRepository, never()).query24hStatistics(anyString());
        verify(clickHouseRepository, never()).getOpenPriceBefore(anyString(), anyInt());
    }

    @Test
    void get24hMarketDataShouldUseBatchQueriesAndUnifiedAssembly() {
        when(clickHouseRepository.queryCanonical24hStatisticsBatch(List.of("BTC-USDT"))).thenReturn(Map.of(
                "BTC-USDT", stats("65000", "60000", "120", "7440000")));
        when(stringValueOperations.get("market:fused:BTC-USDT"))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", new BigDecimal("63000"))));

        MarketDataDTO marketData = marketDataService.get24hMarketData("BTC-USDT");

        assertEquals("BTC-USDT", marketData.getSymbol());
        assertEquals(0, new BigDecimal("63000").compareTo(marketData.getPrice()));
        assertEquals(0, new BigDecimal("120").compareTo(marketData.getVolume24h()));
        assertEquals(0, new BigDecimal("5").compareTo(marketData.getChange24h()));
        verify(clickHouseRepository, times(1)).queryCanonical24hStatisticsBatch(List.of("BTC-USDT"));
        verify(clickHouseRepository, never()).getCanonicalOpenPriceBeforeBatch(any(), anyInt());
        verify(clickHouseRepository, never()).query24hStatistics(anyString());
        verify(clickHouseRepository, never()).getOpenPriceBefore(anyString(), anyInt());
    }

    @Test
    void get24hMarketDataShouldReturnNullWhenStatsMissing() {
        when(clickHouseRepository.queryCanonical24hStatisticsBatch(List.of("BTC-USDT"))).thenReturn(Map.of());

        MarketDataDTO marketData = marketDataService.get24hMarketData("BTC-USDT");

        assertNull(marketData);
        verify(clickHouseRepository, times(1)).queryCanonical24hStatisticsBatch(List.of("BTC-USDT"));
        verify(clickHouseRepository, never()).query24hStatistics(anyString());
        verify(clickHouseRepository, never()).getOpenPriceBefore(anyString(), anyInt());
    }

    @Test
    void currentQuoteRemainsAvailableWithoutHistoricalStatistics() {
        when(symbolConfigMapper.selectList(any())).thenReturn(List.of(symbol("BTC-USDT", "BTC", "USDT")));
        when(clickHouseRepository.queryCanonical24hStatisticsBatch(List.of("BTC-USDT"))).thenReturn(Map.of());
        when(stringValueOperations.get(RedisKeys.buildMarketFusedStateKey("BTC-USDT")))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", 63000)));

        MarketDataDTO single = marketDataService.get24hMarketData("BTC-USDT");
        assertNotNull(single);
        List<MarketDataDTO> listed = marketDataService.getMarketDataList();
        assertEquals(1, listed.size());
        for (MarketDataDTO quote : List.of(single, listed.get(0))) {
            assertEquals(0, new BigDecimal("63000").compareTo(quote.getPrice()));
            assertEquals(QuoteAvailability.AVAILABLE, quote.getAvailability());
            assertEquals(MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT, quote.getQuoteOrigin());
            assertNotNull(quote.getValidUntil());
            assertNull(quote.getChange24h());
            assertNull(quote.getHigh24h());
            assertNull(quote.getLow24h());
            assertNull(quote.getVolume24h());
            assertNull(quote.getQuoteVolume24h());
        }
        verify(okxApiFallbackService, never()).fetchTicker(anyString());
        verify(clickHouseRepository, never()).queryLatestCanonicalKline(anyString(), anyString());
    }

    @Test
    void getRealtimePriceShouldReuseShortLivedSnapshotCache() {
        when(quoteReferenceRepository.findFiveMinuteOpen("BTC-USDT")).thenReturn(new BigDecimal("60000"));
        when(stringValueOperations.get("market:fused:BTC-USDT"))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", new BigDecimal("63000"))));

        MarketDataDTO.PriceData first = marketDataService.getRealtimePrice("BTC-USDT");
        MarketDataDTO.PriceData second = marketDataService.getRealtimePrice("BTC-USDT");

        assertEquals(0, new BigDecimal("63000").compareTo(first.getPrice()));
        assertEquals(0, new BigDecimal("5").compareTo(first.getChangePercent()));
        assertNotSame(first, second);
        verify(quoteReferenceRepository).findFiveMinuteOpen("BTC-USDT");
        verify(clickHouseRepository, never()).queryLatestCanonicalKline(anyString(), anyString());
        verify(clickHouseRepository, never()).queryKlineByTimeOffset(anyString(), anyString(), anyInt());
    }

    @Test
    void getRealtimePriceShouldUseExplicitJsonRedisCacheWithoutOldFiveMinuteLookup() {
        when(quoteReferenceRepository.findFiveMinuteOpen("BTC-USDT")).thenReturn(new BigDecimal("60000"));
        when(stringValueOperations.get("market:fused:BTC-USDT")).thenReturn(null);
        when(stringValueOperations.get(RedisKeys.buildPriceKey("BTC-USDT"))).thenReturn(JsonUtil.toJson(
                MarketDataDTO.PriceData.builder()
                .symbol("BTC-USDT")
                .price(new BigDecimal("62000"))
                .changePercent(new BigDecimal("1.0"))
                .build()));

        MarketDataDTO.PriceData priceData = marketDataService.getRealtimePrice("BTC-USDT");

        assertEquals(0, new BigDecimal("62000").compareTo(priceData.getPrice()));
        verify(quoteReferenceRepository).findFiveMinuteOpen("BTC-USDT");
        verify(clickHouseRepository, never()).queryLatestCanonicalKline(anyString(), anyString());
        verify(clickHouseRepository, never()).queryKlineByTimeOffset(anyString(), anyString(), anyInt());
    }

    @Test
    void getRealtimePriceShouldNormalizeRawSymbolForCanonicalCacheKeys() {
        when(quoteReferenceRepository.findFiveMinuteOpen("BTC-USDT")).thenReturn(new BigDecimal("60000"));
        when(stringValueOperations.get("market:fused:BTC-USDT"))
                .thenReturn(availableSnapshot(Map.of("fusedPrice", new BigDecimal("63000"))));

        MarketDataDTO.PriceData priceData = marketDataService.getRealtimePrice("btcusdt");

        assertEquals("BTC-USDT", priceData.getSymbol());
        assertEquals(0, new BigDecimal("63000").compareTo(priceData.getPrice()));
        verify(quoteReferenceRepository).findFiveMinuteOpen("BTC-USDT");
        verify(stringValueOperations, times(1)).get("market:fused:BTC-USDT");
        verify(stringValueOperations, never()).get("market:fused:btcusdt");
    }

    @Test
    void getKlineDataShouldNormalizeRawSymbolBeforeQueryAndResponse() {
        when(clickHouseRepository.supportsCanonicalKlineInterval("1m")).thenReturn(true);
        when(clickHouseRepository.queryCanonicalKlineData("BTC-USDT", "1m", null, null, 2)).thenReturn(List.of(
                kline("BTC-USDT", "1m", "60000", "61000")));

        MarketDataDTO.KlineResponse response = marketDataService.getKlineData(MarketDataDTO.KlineQueryRequest.builder()
                .symbol("btcusdt")
                .interval("1m")
                .limit(2)
                .build());

        assertEquals("BTC-USDT", response.getSymbol());
        assertEquals(1, response.getCount());
        verify(clickHouseRepository, times(1)).queryCanonicalKlineData("BTC-USDT", "1m", null, null, 2);
        verify(clickHouseRepository, never()).queryCanonicalKlineData("btcusdt", "1m", null, null, 2);
    }

    @Test
    void refreshPriceCacheShouldNormalizeRawSymbolBeforeWritingRedis() {
        when(clickHouseRepository.queryLatestCanonicalKline("BTC-USDT", "1m"))
                .thenReturn(kline("BTC-USDT", "1m", "60000", "61000"));

        marketDataService.refreshPriceCache("btcusdt");

        verify(clickHouseRepository, times(1)).queryLatestCanonicalKline("BTC-USDT", "1m");
        verify(clickHouseRepository, never()).queryLatestCanonicalKline("btcusdt", "1m");
        verify(stringValueOperations, times(1)).set(
                eq(RedisKeys.buildPriceKey("BTC-USDT")),
                anyString(),
                eq(30L),
                eq(TimeUnit.SECONDS));
    }

    @Test
    void batchRefreshPriceCacheShouldUseBatchLatestKlinesAndNormalizedKeys() {
        when(clickHouseRepository.queryLatestCanonicalKlinesBatch(List.of("BTC-USDT", "ETH-USDT"), "1m")).thenReturn(Map.of(
                "BTC-USDT", kline("BTC-USDT", "1m", "60000", "61000"),
                "ETH-USDT", kline("ETH-USDT", "1m", "3000", "3050")));

        marketDataService.batchRefreshPriceCache(List.of("BTCUSDT", "ETHUSDT"));

        verify(clickHouseRepository, times(1)).queryLatestCanonicalKlinesBatch(List.of("BTC-USDT", "ETH-USDT"), "1m");
        verify(clickHouseRepository, never()).queryLatestCanonicalKline(anyString(), anyString());
        verify(stringValueOperations, times(1)).set(
                eq(RedisKeys.buildPriceKey("BTC-USDT")),
                anyString(),
                eq(30L),
                eq(TimeUnit.SECONDS));
        verify(stringValueOperations, times(1)).set(
                eq(RedisKeys.buildPriceKey("ETH-USDT")),
                anyString(),
                eq(30L),
                eq(TimeUnit.SECONDS));
    }

    private void atTime(Instant now) {
        testClock = now::toEpochMilli;
        ReflectionTestUtils.setField(marketDataService, "clock", testClock);
    }

    private String availableSnapshot(Map<String, Object> fields) {
        long now = testClock.getAsLong();
        Map<String, Object> snapshot = new java.util.LinkedHashMap<>(fields);
        snapshot.putIfAbsent("timestamp", Instant.ofEpochMilli(now).toString());
        snapshot.putIfAbsent("validUntil", now + 60_000);
        snapshot.putIfAbsent("generatedAt", now);
        snapshot.put("availability", QuoteAvailability.AVAILABLE);
        return JsonUtil.toJson(snapshot);
    }

    private SymbolConfig symbol(String symbol, String baseAsset, String quoteAsset) {
        return SymbolConfig.builder()
                .symbol(symbol)
                .baseCurrency(baseAsset)
                .quoteCurrency(quoteAsset)
                .isActive(true)
                .collectEnabled(true)
                .build();
    }

    private Map<String, Object> stats(String high, String low, String volume, String quoteVolume) {
        return Map.of(
                "high_24h", new BigDecimal(high),
                "low_24h", new BigDecimal(low),
                "volume_24h", new BigDecimal(volume),
                "quote_volume_24h", new BigDecimal(quoteVolume),
                "open_24h", new BigDecimal(low),
                "kline_count", 10);
    }

    private KlineData kline(String symbol, String interval, String open, String close) {
        return KlineData.builder()
                .symbol(symbol)
                .interval(interval)
                .open(new BigDecimal(open))
                .high(new BigDecimal(close))
                .low(new BigDecimal(open))
                .close(new BigDecimal(close))
                .volume(BigDecimal.ONE)
                .quoteVolume(new BigDecimal(close))
                .trades(10)
                .openTime(LocalDateTime.of(2026, 4, 16, 12, 0))
                .closeTime(LocalDateTime.of(2026, 4, 16, 12, 1))
                .insertTime(LocalDateTime.of(2026, 4, 16, 12, 1))
                .build();
    }
}
