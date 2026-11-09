package com.crypto.api.service;

import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.entity.SymbolConfig;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.SymbolConfigMapper;
import com.crypto.api.service.impl.MarketDataServiceImpl;
import com.crypto.api.service.support.KlineAggregationService;
import com.crypto.api.service.support.OkxApiFallbackService;
import com.crypto.common.constants.RedisKeys;
import com.crypto.common.utils.JsonUtil;
import com.crypto.common.entity.KlineData;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MarketDataServiceImplTest {

    @Mock
    private ClickHouseRepository clickHouseRepository;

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

    @BeforeEach
    void setUp() {
        lenient().when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        marketDataService = new MarketDataServiceImpl(
                clickHouseRepository,
                symbolConfigMapper,
                stringRedisTemplate,
                okxApiFallbackService,
                klineAggregationService,
                new ObjectMapper());
    }

    @Test
    void cachedFusedQuoteKeepsItsOriginalTimestampAcrossReadPaths() {
        Instant observed = Instant.parse("2026-04-16T12:00:00Z");
        Map<String, Object> rolling = Map.of("okx", Map.of("status", "STALE", "effectiveFactor", 1));
        when(stringValueOperations.get(RedisKeys.buildMarketFusedStateKey("BTC-USDT")))
                .thenReturn(JsonUtil.toJson(Map.of("fusedPrice", 63000, "timestamp", observed.toString(),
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
    void missingSnapshotTimestampIsUnknownRatherThanReadTime() {
        when(stringValueOperations.get(RedisKeys.buildMarketFusedStateKey("BTC-USDT")))
                .thenReturn(JsonUtil.toJson(Map.of("fusedPrice", 63000)));

        assertNull(marketDataService.getRealtimePrice("BTC-USDT").getUpdateTime());
        assertNull(marketDataService.getFusedTicker("BTC-USDT").get("timestamp"));
    }

    @Test
    void sourceQuoteUsesExchangeEventTime() {
        Instant observed = Instant.parse("2026-04-16T12:00:00Z");
        when(stringValueOperations.get(RedisKeys.buildMarketSourceStateKey("okx", "BTC-USDT")))
                .thenReturn(JsonUtil.toJson(Map.of("price", 63000, "eventTime", observed.toEpochMilli())));

        assertEquals(observed, marketDataService.getRealtimePrice("BTC-USDT", "okx").getUpdateTime());
    }

    @Test
    void fusedTickerPassesOnTheThresholdsTheFusionUsed() {
        // FR-25
        when(stringValueOperations.get(RedisKeys.buildMarketFusedStateKey("BTC-USDT")))
                .thenReturn(JsonUtil.toJson(Map.of("fusedPrice", 63000, "timestamp", "2026-04-16T12:00:00Z",
                        "thresholds", Map.of("exclusionTrust", 0.2, "deviationSigma", 3.0,
                                "deviationPenaltyPerSigma", 0.25, "deviationMaxPenalty", 0.8))));

        assertEquals(Map.of("exclusionTrust", new BigDecimal("0.2"), "deviationSigma", new BigDecimal("3.0"),
                        "deviationPenaltyPerSigma", new BigDecimal("0.25"), "deviationMaxPenalty", new BigDecimal("0.8")),
                marketDataService.getFusedTicker("BTC-USDT").get("thresholds"));
    }

    @Test
    void priceOnlyFallbackDoesNotInventATimestamp() {
        when(stringValueOperations.get(RedisKeys.buildMarketFusedStateKey("BTC-USDT"))).thenReturn(null);
        when(stringValueOperations.get(RedisKeys.buildMarketFusedPriceKey("BTC-USDT"))).thenReturn("63000");

        assertNull(marketDataService.getRealtimePrice("BTC-USDT").getUpdateTime());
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
        when(stringValueOperations.get(RedisKeys.buildMarketFusedPriceKey("BTC-USDT"))).thenReturn(null);
        when(stringValueOperations.get(RedisKeys.buildPriceKey("BTC-USDT")))
                .thenReturn("{\"symbol\":\"BTC-USDT\",\"price\":100}");
        assertEquals(MarketDataDTO.QuoteOrigin.UNKNOWN, marketDataService.getRealtimePrice("BTC-USDT").getQuoteOrigin());
        assertEquals(MarketDataDTO.QuoteOrigin.UNKNOWN, marketDataService.getFusedTicker("BTC-USDT").get("quoteOrigin"));
    }

    @Test
    void historicalOriginSurvivesRedisAndLocalCacheCopies() {
        when(stringValueOperations.get(RedisKeys.buildMarketFusedStateKey("BTC-USDT"))).thenReturn(null);
        when(stringValueOperations.get(RedisKeys.buildMarketFusedPriceKey("BTC-USDT"))).thenReturn(null);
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
                .thenReturn(JsonUtil.toJson(Map.of("fusedPrice", 63000)));
        when(stringValueOperations.get("market:fused:ETH-BTC"))
                .thenReturn(JsonUtil.toJson(Map.of("fusedPrice", "0.03")));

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
                .thenReturn(JsonUtil.toJson(Map.of("fusedPrice", 63000)));

        MarketDataDTO.MarketStatistics statistics = marketDataService.getMarketStatistics();
        assertEquals(0, new BigDecimal("5").compareTo(statistics.getAvgChangePercent()));
        assertNull(statistics.getTotalVolume24h());
        assertEquals(1, statistics.getRisingCount());
        assertEquals(0, statistics.getFlatCount());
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
                .thenReturn(JsonUtil.toJson(Map.of("fusedPrice", new BigDecimal("62000.12"))));
        when(stringValueOperations.get("market:fused:ETH-USDT"))
                .thenReturn(JsonUtil.toJson(Map.of("fusedPrice", new BigDecimal("3100.45"))));

        List<MarketDataDTO> first = marketDataService.getMarketDataList();
        List<MarketDataDTO> second = marketDataService.getMarketDataList();

        assertEquals(2, first.size());
        assertEquals(2, second.size());
        assertNotSame(first, second);
        assertNotSame(first.get(0), second.get(0));
        assertEquals(first.get(0).getSymbol(), second.get(0).getSymbol());

        verify(symbolConfigMapper, times(1)).selectList(any());
        verify(clickHouseRepository, times(1)).queryCanonical24hStatisticsBatch(List.of("BTC-USDT", "ETH-USDT"));
        verify(clickHouseRepository, never()).getCanonicalOpenPriceBeforeBatch(any(), anyInt());
        verify(clickHouseRepository, never()).query24hStatistics(anyString());
        verify(clickHouseRepository, never()).queryKlineByTimeOffset(anyString(), anyString(), anyInt());
        verify(okxApiFallbackService, never()).fetchTicker(anyString());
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
                .thenReturn(JsonUtil.toJson(Map.of("fusedPrice", new BigDecimal("63000"))));
        when(stringValueOperations.get("market:fused:ETH-USDT"))
                .thenReturn(JsonUtil.toJson(Map.of("fusedPrice", new BigDecimal("3000"))));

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
                .thenReturn(JsonUtil.toJson(Map.of("fusedPrice", new BigDecimal("62000"))));
        when(stringValueOperations.get("market:fused:ETH-USDT"))
                .thenReturn(JsonUtil.toJson(Map.of("fusedPrice", new BigDecimal("3100"))));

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
                .thenReturn(JsonUtil.toJson(Map.of("fusedPrice", new BigDecimal("63000"))));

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
    void getRealtimePriceShouldReuseShortLivedSnapshotCache() {
        when(clickHouseRepository.getCanonicalOpenPriceBeforeBatch(List.of("BTC-USDT"), 5)).thenReturn(Map.of(
                "BTC-USDT", new BigDecimal("60000")));
        when(stringValueOperations.get("market:fused:BTC-USDT"))
                .thenReturn(JsonUtil.toJson(Map.of("fusedPrice", new BigDecimal("63000"))));

        MarketDataDTO.PriceData first = marketDataService.getRealtimePrice("BTC-USDT");
        MarketDataDTO.PriceData second = marketDataService.getRealtimePrice("BTC-USDT");

        assertEquals(0, new BigDecimal("63000").compareTo(first.getPrice()));
        assertNotSame(first, second);
        verify(clickHouseRepository, times(1)).getCanonicalOpenPriceBeforeBatch(List.of("BTC-USDT"), 5);
        verify(clickHouseRepository, never()).queryLatestCanonicalKline(anyString(), anyString());
        verify(clickHouseRepository, never()).queryKlineByTimeOffset(anyString(), anyString(), anyInt());
    }

    @Test
    void getRealtimePriceShouldUseExplicitJsonRedisCacheWithoutOldFiveMinuteLookup() {
        when(clickHouseRepository.getCanonicalOpenPriceBeforeBatch(List.of("BTC-USDT"), 5)).thenReturn(Map.of(
                "BTC-USDT", new BigDecimal("60000")));
        when(stringValueOperations.get("market:fused:BTC-USDT")).thenReturn(null);
        when(stringValueOperations.get("market:price:fused:BTC-USDT")).thenReturn(null);
        when(stringValueOperations.get(RedisKeys.buildPriceKey("BTC-USDT"))).thenReturn(JsonUtil.toJson(
                MarketDataDTO.PriceData.builder()
                .symbol("BTC-USDT")
                .price(new BigDecimal("62000"))
                .changePercent(new BigDecimal("1.0"))
                .build()));

        MarketDataDTO.PriceData priceData = marketDataService.getRealtimePrice("BTC-USDT");

        assertEquals(0, new BigDecimal("62000").compareTo(priceData.getPrice()));
        verify(clickHouseRepository, times(1)).getCanonicalOpenPriceBeforeBatch(List.of("BTC-USDT"), 5);
        verify(clickHouseRepository, never()).queryLatestCanonicalKline(anyString(), anyString());
        verify(clickHouseRepository, never()).queryKlineByTimeOffset(anyString(), anyString(), anyInt());
    }

    @Test
    void getRealtimePriceShouldNormalizeRawSymbolForCanonicalCacheKeys() {
        when(clickHouseRepository.getCanonicalOpenPriceBeforeBatch(List.of("BTC-USDT"), 5)).thenReturn(Map.of(
                "BTC-USDT", new BigDecimal("60000")));
        when(stringValueOperations.get("market:fused:BTC-USDT"))
                .thenReturn(JsonUtil.toJson(Map.of("fusedPrice", new BigDecimal("63000"))));

        MarketDataDTO.PriceData priceData = marketDataService.getRealtimePrice("btcusdt");

        assertEquals("BTC-USDT", priceData.getSymbol());
        assertEquals(0, new BigDecimal("63000").compareTo(priceData.getPrice()));
        verify(clickHouseRepository, times(1)).getCanonicalOpenPriceBeforeBatch(List.of("BTC-USDT"), 5);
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
