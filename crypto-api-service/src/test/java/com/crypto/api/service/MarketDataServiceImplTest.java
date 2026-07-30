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
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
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
    private RedisTemplate<String, Object> redisTemplate;

    @Mock
    private ValueOperations<String, Object> valueOperations;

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
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        lenient().when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        marketDataService = new MarketDataServiceImpl(
                clickHouseRepository,
                symbolConfigMapper,
                redisTemplate,
                stringRedisTemplate,
                okxApiFallbackService,
                klineAggregationService,
                new ObjectMapper());
    }

    @Test
    void getMarketDataListShouldReuseShortLivedSnapshotAndAvoidDuplicateHydration() {
        when(symbolConfigMapper.selectList(any())).thenReturn(List.of(
                symbol("BTC-USDT", "BTC", "USDT"),
                symbol("ETH-USDT", "ETH", "USDT")));
        when(clickHouseRepository.queryCanonical24hStatisticsBatch(List.of("BTC-USDT", "ETH-USDT"))).thenReturn(Map.of(
                "BTC-USDT", stats("65000", "60000", "120", "7440000"),
                "ETH-USDT", stats("3300", "3000", "400", "1240000")));
        when(clickHouseRepository.getCanonicalOpenPriceBeforeBatch(List.of("BTC-USDT", "ETH-USDT"), 5)).thenReturn(Map.of(
                "BTC-USDT", new BigDecimal("60000"),
                "ETH-USDT", new BigDecimal("3000")));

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
        verify(clickHouseRepository, times(1)).getCanonicalOpenPriceBeforeBatch(List.of("BTC-USDT", "ETH-USDT"), 5);
        verify(clickHouseRepository, never()).query24hStatistics(anyString());
        verify(clickHouseRepository, never()).queryKlineByTimeOffset(anyString(), anyString(), anyInt());
        verify(okxApiFallbackService, never()).fetchTicker(anyString());
    }

    @Test
    void getMarketDataListShouldFallbackToDefaultSymbolsWhenNoConfigExists() {
        when(symbolConfigMapper.selectList(any())).thenReturn(List.of());
        when(clickHouseRepository.queryCanonical24hStatisticsBatch(List.of("BTC-USDT", "ETH-USDT", "BNB-USDT", "SOL-USDT")))
                .thenReturn(Map.of());
        when(clickHouseRepository.getCanonicalOpenPriceBeforeBatch(List.of("BTC-USDT", "ETH-USDT", "BNB-USDT", "SOL-USDT"), 5))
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
                "ETH-USDT", stats("3200", "3000", "400", "1240000")));
        when(clickHouseRepository.getCanonicalOpenPriceBeforeBatch(List.of("BTC-USDT", "ETH-USDT"), 5)).thenReturn(Map.of(
                "BTC-USDT", new BigDecimal("60000"),
                "ETH-USDT", new BigDecimal("3100")));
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
        verify(clickHouseRepository, times(1)).queryCanonical24hStatisticsBatch(List.of("BTC-USDT", "ETH-USDT"));
        verify(clickHouseRepository, times(1)).getCanonicalOpenPriceBeforeBatch(List.of("BTC-USDT", "ETH-USDT"), 5);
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
        when(clickHouseRepository.getCanonicalOpenPriceBeforeBatch(List.of("BTC-USDT", "ETH-USDT"), 5)).thenReturn(Map.of(
                "BTC-USDT", new BigDecimal("60000"),
                "ETH-USDT", new BigDecimal("3000")));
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
        verify(clickHouseRepository, times(1)).getCanonicalOpenPriceBeforeBatch(List.of("BTC-USDT", "ETH-USDT"), 5);
        verify(clickHouseRepository, never()).query24hStatistics(anyString());
        verify(clickHouseRepository, never()).queryLatestCanonicalKline(anyString(), anyString());
    }

    @Test
    void getAllSymbolsShouldAvoidClickHouseFallbackWhenListOnlyNeedsCatalogData() {
        when(symbolConfigMapper.selectList(any())).thenReturn(List.of(
                symbol("DOGE-USDT", "DOGE", "USDT")));
        when(clickHouseRepository.queryCanonical24hStatisticsBatch(List.of("DOGE-USDT"))).thenReturn(Map.of());
        when(clickHouseRepository.getCanonicalOpenPriceBeforeBatch(List.of("DOGE-USDT"), 5)).thenReturn(Map.of());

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
        when(clickHouseRepository.getCanonicalOpenPriceBeforeBatch(List.of("BTC-USDT"), 5)).thenReturn(Map.of(
                "BTC-USDT", new BigDecimal("60000")));
        when(stringValueOperations.get("market:fused:BTC-USDT"))
                .thenReturn(JsonUtil.toJson(Map.of("fusedPrice", new BigDecimal("63000"))));

        MarketDataDTO marketData = marketDataService.get24hMarketData("BTC-USDT");

        assertEquals("BTC-USDT", marketData.getSymbol());
        assertEquals(0, new BigDecimal("63000").compareTo(marketData.getPrice()));
        assertEquals(0, new BigDecimal("120").compareTo(marketData.getVolume24h()));
        verify(clickHouseRepository, times(1)).queryCanonical24hStatisticsBatch(List.of("BTC-USDT"));
        verify(clickHouseRepository, times(1)).getCanonicalOpenPriceBeforeBatch(List.of("BTC-USDT"), 5);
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
    void getRealtimePriceShouldUseLegacyRedisCacheWithoutOldFiveMinuteLookup() {
        when(clickHouseRepository.getCanonicalOpenPriceBeforeBatch(List.of("BTC-USDT"), 5)).thenReturn(Map.of(
                "BTC-USDT", new BigDecimal("60000")));
        when(stringValueOperations.get("market:fused:BTC-USDT")).thenReturn(null);
        when(stringValueOperations.get("market:price:fused:BTC-USDT")).thenReturn(null);
        when(valueOperations.get(RedisKeys.buildPriceKey("BTC-USDT"))).thenReturn(MarketDataDTO.PriceData.builder()
                .symbol("BTC-USDT")
                .price(new BigDecimal("62000"))
                .changePercent(new BigDecimal("1.0"))
                .build());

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
        verify(valueOperations, times(1)).set(
                eq(RedisKeys.buildPriceKey("BTC-USDT")),
                any(MarketDataDTO.PriceData.class),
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
        verify(valueOperations, times(1)).set(
                eq(RedisKeys.buildPriceKey("BTC-USDT")),
                any(MarketDataDTO.PriceData.class),
                eq(30L),
                eq(TimeUnit.SECONDS));
        verify(valueOperations, times(1)).set(
                eq(RedisKeys.buildPriceKey("ETH-USDT")),
                any(MarketDataDTO.PriceData.class),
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
