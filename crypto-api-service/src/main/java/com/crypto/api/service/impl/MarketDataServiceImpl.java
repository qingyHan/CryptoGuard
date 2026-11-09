package com.crypto.api.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.entity.SymbolConfig;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.SymbolConfigMapper;
import com.crypto.api.service.MarketDataService;
import com.crypto.api.service.support.KlineAggregationService;
import com.crypto.api.service.support.OkxApiFallbackService;
import com.crypto.common.constants.RedisKeys;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.JsonUtil;
import com.crypto.common.utils.SymbolUtils;

import io.micrometer.common.lang.Nullable;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

/**
 * 市场数据服务实现
 * <p>
 * 负责聚合 ClickHouse (历史数据)、Redis (实时缓存) 和 OKX API (降级兜底) 的数据。
 * </p>
 * 
 * <h3>数据获取策略：</h3>
 * <ol>
 * <li><strong>实时价格</strong>: Redis &rarr; ClickHouse &rarr; OKX API</li>
 * <li><strong>K 线数据</strong>: ClickHouse &rarr; OKX API</li>
 * </ol>
 */
@Slf4j
@Service
@SuppressWarnings("null")
public class MarketDataServiceImpl implements MarketDataService {

    private static final List<String> DEFAULT_MARKET_SYMBOLS = List.of(
            "BTC-USDT",
            "ETH-USDT",
            "BNB-USDT",
            "SOL-USDT");
    private static final long MARKET_DATA_LIST_CACHE_TTL_MS = 2_000L;
    private static final long REALTIME_PRICE_CACHE_TTL_MS = 1_000L;

    private final ClickHouseRepository clickHouseRepository;
    private final SymbolConfigMapper symbolConfigMapper;
    private final StringRedisTemplate stringRedisTemplate;
    private final OkxApiFallbackService okxApiFallbackService;
    private final KlineAggregationService klineAggregationService;
    private final ObjectMapper objectMapper;
    private final AtomicReference<CachedMarketDataList> marketDataListCache = new AtomicReference<>();
    // 使用带容量限制的缓存，防止极端情况下的内存膨胀
    private static final int MAX_REALTIME_PRICE_CACHE_SIZE = 200;
    private final Map<String, CachedRealtimePrice> realtimePriceCache = new ConcurrentHashMap<>();

    /**
     * N-10：Redis 不可用时，本实例在这段时间内不再访问它，行情读直接走 ClickHouse 最新 K 线（quoteOrigin
     * 为 HISTORICAL_KLINE）。此前一次读要依次访问 Redis 多次、每次等满命令超时，公开行情 15 s 后才 504。
     */
    public static final long REDIS_BACKOFF_MS = 15_000L;
    private LongSupplier clock = System::currentTimeMillis;
    private volatile long redisUnavailableUntil;

    private boolean redisUnavailable() {
        return clock.getAsLong() < redisUnavailableUntil;
    }

    private void markRedisUnavailable(DataAccessException e) {
        redisUnavailableUntil = clock.getAsLong() + REDIS_BACKOFF_MS;
        log.warn("Redis 不可用，{} ms 内行情读改走 ClickHouse 最新 K 线: type={}", REDIS_BACKOFF_MS, e.getClass().getSimpleName());
    }

    /** 读一个行情键；Redis 不可用（或仍在退避期）时为 null，调用方按缓存缺失继续降级。 */
    @Nullable
    private String redisGet(String key) {
        if (redisUnavailable()) {
            return null;
        }
        try {
            return stringRedisTemplate.opsForValue().get(key);
        } catch (DataAccessException e) {
            markRedisUnavailable(e);
            return null;
        }
    }

    public MarketDataServiceImpl(ClickHouseRepository clickHouseRepository,
            SymbolConfigMapper symbolConfigMapper,
            StringRedisTemplate stringRedisTemplate,
            OkxApiFallbackService okxApiFallbackService,
            KlineAggregationService klineAggregationService,
            ObjectMapper objectMapper) {
        this.clickHouseRepository = clickHouseRepository;
        this.symbolConfigMapper = symbolConfigMapper;
        this.stringRedisTemplate = stringRedisTemplate;
        this.okxApiFallbackService = okxApiFallbackService;
        this.klineAggregationService = klineAggregationService;
        this.objectMapper = objectMapper;
    }

    /**
     * 获取实时价格数据
     * 包含5分钟涨跌幅计算
     */
    @Override
    @Nullable
    public MarketDataDTO.PriceData getRealtimePrice(String symbol) {
        return getRealtimePrice(symbol, "fused");
    }

    @Override
    @Nullable
    public MarketDataDTO.PriceData getRealtimePrice(String symbol, String source) {
        String normalizedSymbol = normalizeMarketSymbol(symbol);
        if (normalizedSymbol == null || normalizedSymbol.isBlank()) {
            return null;
        }
        String normalizedSource = normalizeSource(source);
        String cacheKey = buildRealtimePriceCacheKey(normalizedSymbol, normalizedSource);
        long now = System.currentTimeMillis();
        CachedRealtimePrice cached = realtimePriceCache.get(cacheKey);
        if (cached != null && cached.isFresh(now)) {
            return copyPriceData(cached.priceData());
        }

        MarketDataDTO.PriceData loaded = loadRealtimePrice(normalizedSymbol, normalizedSource);
        if (loaded != null) {
            // 超过容量上限时清理过期条目
            if (realtimePriceCache.size() >= MAX_REALTIME_PRICE_CACHE_SIZE) {
                long evictNow = System.currentTimeMillis();
                realtimePriceCache.entrySet().removeIf(e -> !e.getValue().isFresh(evictNow));
            }
            realtimePriceCache.put(cacheKey, new CachedRealtimePrice(
                    copyPriceData(loaded),
                    now + REALTIME_PRICE_CACHE_TTL_MS));
            return copyPriceData(loaded);
        }
        realtimePriceCache.remove(cacheKey);
        return null;
    }

    @Nullable
    private MarketDataDTO.PriceData loadRealtimePrice(String symbol, String normalizedSource) {
        BigDecimal preferredBasePrice = loadPreferredBasePrice(symbol);

        MarketDataDTO.PriceData fromSource = loadPriceFromSourceCache(symbol, normalizedSource, preferredBasePrice);
        if (fromSource != null) {
            return fromSource;
        }

        String cached = redisGet(RedisKeys.buildPriceKey(symbol));
        if (cached != null) {
            MarketDataDTO.PriceData cachedPrice = JsonUtil.fromJson(cached, MarketDataDTO.PriceData.class);
            if (cachedPrice != null && cachedPrice.getPrice() != null) {
                return MarketDataDTO.PriceData.builder()
                        .symbol(cachedPrice.getSymbol() != null ? cachedPrice.getSymbol() : symbol)
                        .quoteOrigin(cachedPrice.getQuoteOrigin())
                        .price(cachedPrice.getPrice())
                        .changePercent(resolveChangePercent(
                                cachedPrice.getPrice(),
                                preferredBasePrice,
                                cachedPrice.getChangePercent()))
                        .updateTime(cachedPrice.getUpdateTime())
                        .build();
            }
        }

        return loadPriceFromClickHouse(symbol, preferredBasePrice);
    }

    @Nullable
    private MarketDataDTO.PriceData loadPriceFromClickHouse(String symbol, BigDecimal preferredBasePrice) {
        String cacheKey = RedisKeys.buildPriceKey(symbol);
        KlineData latestKline = clickHouseRepository.queryLatestCanonicalKline(symbol, "1m");
        if (latestKline == null) {
            log.warn("未找到K线数据：交易对={}", symbol);
            return null;
        }

        MarketDataDTO.PriceData priceData = createPriceDataFromLatestKline(symbol, latestKline, preferredBasePrice);
        // 缓存30秒，提高后续查询性能
        cacheJson(cacheKey, priceData, 30, TimeUnit.SECONDS);

        return priceData;
    }

    @Nullable
    private MarketDataDTO.PriceData loadPriceFromSourceCache(
            String symbol,
            String source,
            BigDecimal preferredBasePrice) {
        if ("fused".equals(source)) {
            Map<String, Object> map = toMap(redisGet(
                    RedisKeys.buildMarketFusedStateKey(symbol)));
            if (!map.isEmpty()) {
                BigDecimal price = toBigDecimal(map.get("fusedPrice"));
                if (price != null && price.compareTo(BigDecimal.ZERO) > 0) {
                    return MarketDataDTO.PriceData.builder()
                        .quoteOrigin(MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT)
                        .symbol(symbol)
                        .price(price)
                        .changePercent(resolveChangePercent(price, preferredBasePrice, null))
                        .updateTime(toSnapshotInstant(map.get("timestamp")))
                        .build();
                }
            }
            String fusedPriceObj = redisGet(RedisKeys.buildMarketFusedPriceKey(symbol));
            BigDecimal fusedPrice = toBigDecimal(fusedPriceObj);
            if (fusedPrice != null && fusedPrice.compareTo(BigDecimal.ZERO) > 0) {
                return MarketDataDTO.PriceData.builder()
                        .symbol(symbol)
                        .price(fusedPrice)
                        .changePercent(resolveChangePercent(fusedPrice, preferredBasePrice, null))
                        .updateTime(null)
                        .build();
            }
            return null;
        }

        Map<String, Object> map = toMap(redisGet(RedisKeys.buildMarketSourceStateKey(source, symbol)));
        if (!map.isEmpty()) {
            BigDecimal price = toBigDecimal(map.get("price"));
            if (price != null && price.compareTo(BigDecimal.ZERO) > 0) {
                return MarketDataDTO.PriceData.builder()
                        .quoteOrigin(MarketDataDTO.QuoteOrigin.SOURCE_SNAPSHOT)
                        .symbol(symbol)
                        .price(price)
                        .changePercent(resolveChangePercent(price, preferredBasePrice, null))
                        .updateTime(toSnapshotInstant(map.get("eventTime")))
                        .build();
            }
        }
        String sourcePriceObj = redisGet(
                RedisKeys.buildMarketSourcePriceKey(source, symbol));
        BigDecimal sourcePrice = toBigDecimal(sourcePriceObj);
        if (sourcePrice != null && sourcePrice.compareTo(BigDecimal.ZERO) > 0) {
            return MarketDataDTO.PriceData.builder()
                    .symbol(symbol)
                    .price(sourcePrice)
                    .changePercent(resolveChangePercent(sourcePrice, preferredBasePrice, null))
                    .updateTime(null)
                    .build();
        }
        return null;
    }

    /**
     * 查询 K 线数据
     * <p>
     * 支持多种时间周期。优先读取 canonical `dws_kline_*`；
     * 若目标周期暂无 canonical 表，则回退到 1m 聚合路径。
     * </p>
     * 
     * @param request 查询参数
     * @return K 线列表
     */
    @Override
    public MarketDataDTO.KlineResponse getKlineData(MarketDataDTO.KlineQueryRequest request) {
        if (request.getSymbol() == null || request.getInterval() == null) {
            throw new IllegalArgumentException("Symbol and interval are required");
        }

        String normalizedSymbol = normalizeMarketSymbol(request.getSymbol());
        String interval = request.getInterval();
        // 设置默认限制，最多返回1000条
        Integer limit = request.getLimit();
        if (limit == null || limit <= 0) {
            limit = 100;
        }
        if (limit > 1000) {
            limit = 1000;
        }

        List<KlineData> klineDataList;

        // 判断是否需要聚合
        if (clickHouseRepository.supportsCanonicalKlineInterval(interval)) {
            klineDataList = clickHouseRepository.queryCanonicalKlineData(
                    normalizedSymbol,
                    interval,
                    request.getStartTime(),
                    request.getEndTime(),
                    limit);
        } else {
            // 其他周期需要从1分钟数据聚合
            klineDataList = klineAggregationService.aggregate(
                    normalizedSymbol,
                    interval,
                    request.getStartTime(),
                    request.getEndTime(),
                    limit);
        }

        // 转换为DTO
        List<MarketDataDTO.KlineData> klineList = klineDataList.stream()
                .map(this::convertToKlineDTO)
                .collect(Collectors.toList());

        return MarketDataDTO.KlineResponse.builder()
                .symbol(normalizedSymbol)
                .interval(interval)
                .data(klineList)
                .count(klineList.size())
                .build();
    }

    @Override
    public List<MarketDataDTO.SymbolInfo> getAllSymbols() {
        return buildSymbolInfoList(loadAllSymbolConfigs(), false);
    }

    @Override
    public List<MarketDataDTO.SymbolInfo> getEnabledSymbols() {
        return buildSymbolInfoList(loadEnabledSymbolConfigs(), false);
    }

    private List<SymbolConfig> loadAllSymbolConfigs() {
        return symbolConfigMapper.selectList(null);
    }

    private List<SymbolConfig> loadEnabledSymbolConfigs() {
        QueryWrapper<SymbolConfig> wrapper = new QueryWrapper<>();
        wrapper.eq("is_active", 1).eq("collect_enabled", 1);
        return symbolConfigMapper.selectList(wrapper);
    }

    @Override
    public MarketDataDTO.MarketStatistics getMarketStatistics() {
        List<SymbolConfig> enabledSymbols = loadEnabledSymbolConfigs();
        List<String> symbols = enabledSymbols.stream()
                .map(SymbolConfig::getSymbol)
                .filter(Objects::nonNull)
                .filter(symbol -> !symbol.isBlank())
                .distinct()
                .collect(Collectors.toList());
        Map<String, Map<String, Object>> statsBySymbol = clickHouseRepository.queryCanonical24hStatisticsBatch(symbols);
        int totalSymbols = enabledSymbols.size();
        int risingCount = 0;
        int fallingCount = 0;
        int flatCount = 0;

        BigDecimal totalVolume = BigDecimal.ZERO;
        BigDecimal totalChangePercent = BigDecimal.ZERO;
        int changeSamples = 0;
        int volumeSamples = 0;
        Set<String> volumeCurrencies = new HashSet<>();

        MarketDataDTO.SymbolInfo topGainer = null;
        MarketDataDTO.SymbolInfo topLoser = null;
        BigDecimal maxGain = BigDecimal.valueOf(-1000);
        BigDecimal maxLoss = BigDecimal.valueOf(1000);

        // 统计各个交易对的数据
        for (SymbolConfig config : enabledSymbols) {
            try {
                Map<String, Object> stats = statsBySymbol.getOrDefault(config.getSymbol(), Map.of());
                if (stats == null || stats.isEmpty()) {
                    continue;
                }

                MarketDataDTO.PriceData priceData = getRealtimePriceForAggregation(
                        config.getSymbol(),
                        getBigDecimalFromMap(stats, "open_24h"));
                if (priceData == null) {
                    continue;
                }

                BigDecimal changePercent = resolveChangePercent(
                        priceData.getPrice(),
                        getBigDecimalFromMap(stats, "open_24h"),
                        null);

                if (changePercent != null) {
                    changeSamples++;
                    totalChangePercent = totalChangePercent.add(changePercent);

                    if (changePercent.compareTo(BigDecimal.ZERO) > 0) {
                        risingCount++;
                        if (changePercent.compareTo(maxGain) > 0) {
                            maxGain = changePercent;
                            topGainer = convertToSymbolInfoWithPrice(
                                    config,
                                    copyPriceDataWithChange(priceData, changePercent),
                                    stats);
                        }
                    } else if (changePercent.compareTo(BigDecimal.ZERO) < 0) {
                        fallingCount++;
                        if (changePercent.compareTo(maxLoss) < 0) {
                            maxLoss = changePercent;
                            topLoser = convertToSymbolInfoWithPrice(
                                    config,
                                    copyPriceDataWithChange(priceData, changePercent),
                                    stats);
                        }
                    } else {
                        flatCount++;
                    }
                }

                // 只汇总同一计价币种的成交额，不能将 BTC、ETH 等基础币数量直接相加。
                BigDecimal quoteVolume = getBigDecimalFromMap(stats, "quote_volume_24h");
                if (quoteVolume != null && config.getQuoteCurrency() != null && !config.getQuoteCurrency().isBlank()) {
                    totalVolume = totalVolume.add(quoteVolume);
                    volumeCurrencies.add(config.getQuoteCurrency().toUpperCase(Locale.ROOT));
                    volumeSamples++;
                }

            } catch (Exception e) {
                log.warn("获取统计数据失败：交易对={}，错误={}", config.getSymbol(), e.getMessage());
            }
        }

        // 计算平均涨跌幅
        BigDecimal avgChangePercent = changeSamples > 0
                ? totalChangePercent.divide(BigDecimal.valueOf(changeSamples), 4, RoundingMode.HALF_UP)
                : null;

        return MarketDataDTO.MarketStatistics.builder()
                .totalSymbols(totalSymbols)
                .risingCount(risingCount)
                .fallingCount(fallingCount)
                .flatCount(flatCount)
                .totalVolume24h(volumeSamples == totalSymbols && volumeCurrencies.size() == 1 ? totalVolume : null)
                .volumeQuoteCurrency(volumeCurrencies.size() == 1 ? volumeCurrencies.iterator().next() : null)
                .avgChangePercent(avgChangePercent)
                .topGainer(topGainer)
                .topLoser(topLoser)
                .statisticsTime(DateTimeUtil.nowUtcInstant())
                .build();
    }

    @Override
    public MarketDataDTO get24hMarketData(String symbol) {
        String normalizedSymbol = normalizeMarketSymbol(symbol);
        Map<String, Map<String, Object>> statsBySymbol = clickHouseRepository.queryCanonical24hStatisticsBatch(List.of(normalizedSymbol));
        Map<String, Object> stats = statsBySymbol.getOrDefault(normalizedSymbol, Map.of());
        if (stats.isEmpty()) {
            log.warn("未找到K线数据：交易对={}", normalizedSymbol);
            return null;
        }

        return buildMarketData(normalizedSymbol, stats, true);
    }

    @Override
    public void refreshPriceCache(String symbol) {
        String normalizedSymbol = normalizeMarketSymbol(symbol);
        KlineData latestKline = clickHouseRepository.queryLatestCanonicalKline(normalizedSymbol, "1m");
        refreshPriceCacheInternal(normalizedSymbol, latestKline);
        invalidateMarketDataListCache();
    }

    @Override
    public void batchRefreshPriceCache(List<String> symbols) {
        List<String> normalizedSymbols = symbols == null
                ? List.of()
                : symbols.stream()
                        .map(this::normalizeMarketSymbol)
                        .filter(Objects::nonNull)
                        .filter(symbol -> !symbol.isBlank())
                        .distinct()
                        .toList();
        Map<String, KlineData> latestKlines = clickHouseRepository.queryLatestCanonicalKlinesBatch(normalizedSymbols, "1m");

        for (String symbol : normalizedSymbols) {
            try {
                KlineData latestKline = latestKlines.get(symbol);
                if (latestKline == null) {
                    latestKline = clickHouseRepository.queryLatestCanonicalKline(symbol, "1m");
                }
                refreshPriceCacheInternal(symbol, latestKline);
            } catch (Exception e) {
                log.warn("刷新价格缓存失败：交易对={}，错误={}", symbol, e.getMessage());
            }
        }
        invalidateMarketDataListCache();
    }

    /**
     * 转换KlineData为DTO
     */
    private MarketDataDTO.KlineData convertToKlineDTO(KlineData klineData) {
        return MarketDataDTO.KlineData.builder()
                .openTime(toUtcInstant(klineData.getOpenTime()))
                .open(klineData.getOpen() != null ? klineData.getOpen().toPlainString() : "0.00")
                .high(klineData.getHigh() != null ? klineData.getHigh().toPlainString() : "0.00")
                .low(klineData.getLow() != null ? klineData.getLow().toPlainString() : "0.00")
                .close(klineData.getClose() != null ? klineData.getClose().toPlainString() : "0.00")
                .volume(klineData.getVolume() != null ? klineData.getVolume().toPlainString() : "0.00")
                .quoteVolume(klineData.getQuoteVolume() != null ? klineData.getQuoteVolume().toPlainString() : "0.00")
                .trades(klineData.getTrades())
                .build();
    }

    private List<MarketDataDTO.SymbolInfo> buildSymbolInfoList(
            List<SymbolConfig> configs,
            boolean allowClickHouseFallback) {
        if (configs == null || configs.isEmpty()) {
            return List.of();
        }

        List<String> symbols = configs.stream()
                .map(SymbolConfig::getSymbol)
                .filter(Objects::nonNull)
                .filter(symbol -> !symbol.isBlank())
                .distinct()
                .collect(Collectors.toList());
        Map<String, Map<String, Object>> statsBySymbol = clickHouseRepository.queryCanonical24hStatisticsBatch(symbols);
        return configs.stream()
                .map(config -> buildSymbolInfo(
                        config,
                        statsBySymbol.getOrDefault(config.getSymbol(), Map.of()),
                        allowClickHouseFallback))
                .collect(Collectors.toList());
    }

    private MarketDataDTO.SymbolInfo buildSymbolInfo(
            SymbolConfig config,
            Map<String, Object> stats,
            boolean allowClickHouseFallback) {
        BigDecimal basePrice = getBigDecimalFromMap(stats, "open_24h");

        MarketDataDTO.PriceData priceData = getRealtimePriceForAggregation(
                config.getSymbol(),
                basePrice,
                allowClickHouseFallback);
        BigDecimal changePercent = null;
        if (priceData != null) {
            changePercent = resolveChangePercent(priceData.getPrice(), basePrice, null);
        }

        return MarketDataDTO.SymbolInfo.builder()
                .symbol(config.getSymbol())
                .baseAsset(config.getBaseCurrency())
                .quoteAsset(config.getQuoteCurrency())
                .status("TRADING")
                .enabled(config.getIsActive())
                .lastPrice(priceData != null ? priceData.getPrice() : null)
                .change24h(changePercent)
                .volume24h(getBigDecimalFromMap(stats, "volume_24h"))
                .high24h(getBigDecimalFromMap(stats, "high_24h"))
                .low24h(getBigDecimalFromMap(stats, "low_24h"))
                .build();
    }

    /**
     * 转换SymbolConfig为SymbolInfo(带价格和统计数据)
     */
    private MarketDataDTO.SymbolInfo convertToSymbolInfoWithPrice(SymbolConfig config,
            MarketDataDTO.PriceData priceData,
            Map<String, Object> stats) {
        return MarketDataDTO.SymbolInfo.builder()
                .symbol(config.getSymbol())
                .baseAsset(config.getBaseCurrency())
                .quoteAsset(config.getQuoteCurrency())
                .status("TRADING")
                .enabled(config.getIsActive())
                .lastPrice(priceData.getPrice())
                .change24h(priceData.getChangePercent())
                .volume24h(getBigDecimalFromMap(stats, "volume_24h"))
                .high24h(getBigDecimalFromMap(stats, "high_24h"))
                .low24h(getBigDecimalFromMap(stats, "low_24h"))
                .build();
    }

    @Override
    public List<MarketDataDTO> getMarketDataList() {
        long now = System.currentTimeMillis();
        CachedMarketDataList cached = marketDataListCache.get();
        if (cached != null && cached.isFresh(now)) {
            return copyMarketDataList(cached.items());
        }

        List<String> symbols = loadMarketDataSymbols();
        Map<String, Map<String, Object>> statsBySymbol = clickHouseRepository.queryCanonical24hStatisticsBatch(symbols);
        // 使用顺序 stream 代替 parallelStream，
        // symbol 数量少（≤7），parallelStream 会阻塞 ForkJoinPool.commonPool 的 I/O 线程
        List<MarketDataDTO> marketDataList = symbols.stream()
                .map(symbol -> loadMarketDataSafely(
                        symbol,
                        statsBySymbol.getOrDefault(symbol, Map.of())))
                .collect(Collectors.toList());
        List<MarketDataDTO> snapshot = List.copyOf(copyMarketDataList(marketDataList));
        marketDataListCache.set(new CachedMarketDataList(snapshot, now + MARKET_DATA_LIST_CACHE_TTL_MS));
        return copyMarketDataList(snapshot);
    }

    @Override
    public Map<String, Object> getMarketOverview() {
        Map<String, Object> overview = new LinkedHashMap<>();
        MarketDataDTO.MarketStatistics stats = getMarketStatistics();

        // 基础统计
        overview.put("totalSymbols", stats.getTotalSymbols());
        overview.put("risingCount", stats.getRisingCount());
        overview.put("fallingCount", stats.getFallingCount());
        overview.put("flatCount", stats.getFlatCount());
        overview.put("totalVolume24h", stats.getTotalVolume24h());
        overview.put("volumeQuoteCurrency", stats.getVolumeQuoteCurrency());
        overview.put("avgChangePercent", stats.getAvgChangePercent());

        // 最大涨幅和跌幅
        Map<String, Object> topMovers = new LinkedHashMap<>();
        if (stats.getTopGainer() != null) {
            topMovers.put("topGainer", stats.getTopGainer());
        }
        if (stats.getTopLoser() != null) {
            topMovers.put("topLoser", stats.getTopLoser());
        }
        overview.put("topMovers", topMovers);
        overview.put("statisticsTime", stats.getStatisticsTime());

        return overview;
    }

    @Override
    public Map<String, Object> getFusedTicker(String symbol) {
        String normalizedSymbol = normalizeMarketSymbol(symbol);
        Map<String, Object> map = toMap(redisGet(
                RedisKeys.buildMarketFusedStateKey(normalizedSymbol)));
        BigDecimal fusedPrice = toBigDecimal(map.get("fusedPrice"));
        if (fusedPrice != null && fusedPrice.signum() > 0) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("stdSymbol", normalizedSymbol);
            payload.put("quoteOrigin", MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT);
            payload.put("fusedPrice", fusedPrice);
            payload.put("changePercent", resolveChangePercent(fusedPrice, loadPreferredBasePrice(normalizedSymbol), null));
            payload.put("sourcePrices", normalizeDecimalMap(map.get("sourcePrices")));
            payload.put("sourceWeights", normalizeDecimalMap(map.get("sourceWeights")));
            payload.put("sourceDq", normalizeDecimalMap(map.get("sourceDq")));
            payload.put("sourceTrust", normalizeDecimalMap(map.get("sourceTrust")));
            payload.put("sourceRollingTrust", map.getOrDefault("sourceRollingTrust", Map.of()));
            payload.put("sourceEventTimes", map.getOrDefault("sourceEventTimes", Map.of()));
            payload.put("confidence", toBigDecimal(map.get("confidence")));
            payload.put("timestamp", toSnapshotInstant(map.get("timestamp")));
            // FR-25：采集端融合时使用的阈值；旧快照没有时不给
            Map<String, Object> thresholds = normalizeDecimalMap(map.get("thresholds"));
            if (!thresholds.isEmpty()) {
                payload.put("thresholds", thresholds);
            }
            return payload;
        }
        MarketDataDTO.PriceData priceData = getRealtimePrice(normalizedSymbol, "fused");
        if (priceData == null) {
            return Map.of();
        }
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("stdSymbol", normalizedSymbol);
        fallback.put("quoteOrigin", priceData.getQuoteOrigin());
        fallback.put("fusedPrice", priceData.getPrice());
        fallback.put("changePercent", priceData.getChangePercent());
        fallback.put("sourcePrices", Map.of());
        fallback.put("sourceWeights", Map.of());
        fallback.put("sourceDq", Map.of());
        fallback.put("sourceTrust", Map.of());
        fallback.put("sourceRollingTrust", Map.of());
        fallback.put("sourceEventTimes", Map.of());
        fallback.put("confidence", null);
        fallback.put("timestamp", priceData.getUpdateTime());
        return fallback;
    }

    /** 保留报价自身的时刻；裸价格或损坏时间不能用读取时刻冒充新鲜数据。 */
    private Instant toSnapshotInstant(Object value) {
        if (value == null) return null;
        if (value instanceof Instant instant) return instant;
        if (value instanceof Number number) {
            return number.longValue() > 0 ? Instant.ofEpochMilli(number.longValue()) : null;
        }
        try {
            LocalDateTime parsed = DateTimeUtil.parseUtcDateTimeFlexible(String.valueOf(value));
            return parsed == null ? null : DateTimeUtil.utcDateTimeToInstant(parsed);
        } catch (java.time.DateTimeException exception) {
            log.debug("行情快照时间无法解析，按未知时间返回");
            return null;
        }
    }

    private String normalizeSource(String source) {
        if (source == null || source.isBlank()) {
            return "fused";
        }
        String normalized = source.trim().toLowerCase();
        return switch (normalized) {
            case "okx", "binance", "bybit", "fused" -> normalized;
            default -> "fused";
        };
    }

    private BigDecimal toBigDecimal(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof List<?> list) {
            if (list.size() >= 2) {
                return toBigDecimal(list.get(1));
            }
            return null;
        }
        // Note: fastjson2 JSONArray extends List, so it is already handled by the List<?> branch above.
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number number) {
            return new BigDecimal(number.toString());
        }
        if (value instanceof String str) {
            String trimmed = str.trim();
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                try {
                    JsonNode arr = objectMapper.readTree(trimmed);
                    if (arr != null && arr.isArray() && arr.size() >= 2) {
                        JsonNode el = arr.get(1);
                        return el.isNumber() ? el.decimalValue() : new BigDecimal(el.asText());
                    }
                } catch (com.fasterxml.jackson.core.JsonProcessingException | NumberFormatException e) {
                    log.debug("JSON数组解析失败: {}", trimmed);
                }
            }
            try {
                return new BigDecimal(trimmed);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        try {
            return new BigDecimal(String.valueOf(value));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Map<String, Object> toMap(Object value) {
        if (value instanceof Map<?, ?> raw) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : raw.entrySet()) {
                if (entry.getKey() == null) {
                    continue;
                }
                result.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            return result;
        }
        if (value instanceof String str && !str.isBlank()) {
            try {
                Map<String, Object> parsed = objectMapper.readValue(str,
                        new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {});
                return parsed == null ? Map.of() : parsed;
            } catch (com.fasterxml.jackson.core.JsonProcessingException ignore) {
                return Map.of();
            }
        }
        return Map.of();
    }

    private Map<String, Object> normalizeDecimalMap(Object value) {
        Map<String, Object> raw = toMap(value);
        if (raw.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> normalized = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : raw.entrySet()) {
            if ("@class".equals(entry.getKey())) {
                continue;
            }
            Object item = entry.getValue();
            if (item instanceof Map<?, ?> nested) {
                BigDecimal nestedPrice = toBigDecimal(nested.get("value"));
                normalized.put(entry.getKey(), nestedPrice != null ? nestedPrice : nested);
                continue;
            }
            BigDecimal decimal = toBigDecimal(item);
            normalized.put(entry.getKey(), decimal != null ? decimal : item);
        }
        return normalized;
    }

    private List<String> loadMarketDataSymbols() {
        List<String> symbols = loadEnabledSymbolConfigs().stream()
                .map(SymbolConfig::getSymbol)
                .filter(Objects::nonNull)
                .filter(symbol -> !symbol.isBlank())
                .distinct()
                .collect(Collectors.toList());
        if (symbols.isEmpty()) {
            return DEFAULT_MARKET_SYMBOLS;
        }
        return symbols;
    }

    private MarketDataDTO loadMarketDataSafely(
            String symbol,
            Map<String, Object> stats) {
        try {
            MarketDataDTO marketData = buildMarketData(symbol, stats, true);
            if (marketData != null) {
                return marketData;
            }

            marketData = okxApiFallbackService.fetchTicker(symbol);
            if (marketData != null) {
                return marketData;
            }
        } catch (Exception e) {
            log.error("获取市场数据失败：交易对={}，错误={}", symbol, e.getMessage());
        }
        return createEmptyMarketData(symbol);
    }

    private MarketDataDTO buildMarketData(
            String symbol,
            Map<String, Object> stats,
            boolean allowClickHouseFallback) {
        if (stats == null || stats.isEmpty()) {
            return null;
        }

        BigDecimal basePrice = getBigDecimalFromMap(stats, "open_24h");

        MarketDataDTO.PriceData priceData = getRealtimePriceForAggregation(symbol, basePrice, allowClickHouseFallback);
        if (priceData == null) {
            return null;
        }

        return MarketDataDTO.builder()
                .symbol(symbol)
                .price(priceData.getPrice())
                .change24h(resolveChangePercent(priceData.getPrice(), basePrice, null))
                .high24h(getBigDecimalFromMap(stats, "high_24h"))
                .low24h(getBigDecimalFromMap(stats, "low_24h"))
                .volume24h(getBigDecimalFromMap(stats, "volume_24h"))
                .quoteVolume24h(getBigDecimalFromMap(stats, "quote_volume_24h"))
                .timestamp(priceData.getUpdateTime())
                .build();
    }

    private BigDecimal loadPreferredBasePrice(String symbol) {
        String normalizedSymbol = normalizeMarketSymbol(symbol);
        return clickHouseRepository.getCanonicalOpenPriceBeforeBatch(List.of(normalizedSymbol), 5).get(normalizedSymbol);
    }

    private MarketDataDTO.PriceData getRealtimePriceForAggregation(String symbol, BigDecimal preferredBasePrice) {
        return getRealtimePriceForAggregation(symbol, preferredBasePrice, true);
    }

    private MarketDataDTO.PriceData getRealtimePriceForAggregation(
            String symbol,
            BigDecimal preferredBasePrice,
            boolean allowClickHouseFallback) {
        MarketDataDTO.PriceData sourcePrice = loadPriceFromSourceCache(symbol, "fused", preferredBasePrice);
        if (sourcePrice != null) return sourcePrice;

        String cached = redisGet(RedisKeys.buildPriceKey(symbol));
        if (cached != null) {
            MarketDataDTO.PriceData cachedPrice = JsonUtil.fromJson(cached, MarketDataDTO.PriceData.class);
            if (cachedPrice != null && cachedPrice.getPrice() != null) {
                return MarketDataDTO.PriceData.builder()
                        .symbol(symbol)
                        .quoteOrigin(cachedPrice.getQuoteOrigin())
                        .price(cachedPrice.getPrice())
                        .changePercent(resolveChangePercent(
                                cachedPrice.getPrice(),
                                preferredBasePrice,
                                cachedPrice.getChangePercent()))
                        .updateTime(cachedPrice.getUpdateTime())
                        .build();
            }
        }

        if (!allowClickHouseFallback) {
            return null;
        }

        KlineData latestKline = clickHouseRepository.queryLatestCanonicalKline(symbol, "1m");
        if (latestKline == null || latestKline.getClose() == null) {
            return null;
        }
        return MarketDataDTO.PriceData.builder()
                .symbol(symbol)
                .quoteOrigin(MarketDataDTO.QuoteOrigin.HISTORICAL_KLINE)
                .price(latestKline.getClose())
                .changePercent(resolveChangePercent(
                        latestKline.getClose(),
                        preferredBasePrice,
                        latestKline.calculateChangePercent()))
                .updateTime(toUtcInstant(latestKline.getCloseTime()))
                .build();
    }

    private BigDecimal resolveChangePercent(
            BigDecimal currentPrice,
            BigDecimal basePrice,
            BigDecimal fallbackChangePercent) {
        if (currentPrice != null
                && basePrice != null
                && basePrice.compareTo(BigDecimal.ZERO) > 0) {
            return currentPrice.subtract(basePrice)
                    .divide(basePrice, 6, RoundingMode.HALF_UP)
                    .multiply(new BigDecimal("100"));
        }
        if (fallbackChangePercent != null) {
            return fallbackChangePercent;
        }
        return null;
    }

    private MarketDataDTO.PriceData copyPriceDataWithChange(
            MarketDataDTO.PriceData priceData,
            BigDecimal changePercent) {
        return MarketDataDTO.PriceData.builder()
                .symbol(priceData.getSymbol())
                .quoteOrigin(priceData.getQuoteOrigin())
                .price(priceData.getPrice())
                .changePercent(changePercent)
                .updateTime(priceData.getUpdateTime())
                .build();
    }

    private MarketDataDTO createEmptyMarketData(String symbol) {
        return MarketDataDTO.builder()
                .symbol(symbol)
                .price(BigDecimal.ZERO)
                .change24h(BigDecimal.ZERO)
                .high24h(BigDecimal.ZERO)
                .low24h(BigDecimal.ZERO)
                .volume24h(BigDecimal.ZERO)
                .quoteVolume24h(BigDecimal.ZERO)
                .timestamp(DateTimeUtil.nowUtcInstant())
                .build();
    }

    private List<MarketDataDTO> copyMarketDataList(List<MarketDataDTO> items) {
        return items.stream()
                .map(this::copyMarketData)
                .collect(Collectors.toList());
    }

    private MarketDataDTO.PriceData copyPriceData(MarketDataDTO.PriceData source) {
        return MarketDataDTO.PriceData.builder()
                .symbol(source.getSymbol())
                .quoteOrigin(source.getQuoteOrigin())
                .price(source.getPrice())
                .changePercent(source.getChangePercent())
                .updateTime(source.getUpdateTime())
                .build();
    }

    private MarketDataDTO copyMarketData(MarketDataDTO source) {
        return MarketDataDTO.builder()
                .symbol(source.getSymbol())
                .price(source.getPrice())
                .change24h(source.getChange24h())
                .high24h(source.getHigh24h())
                .low24h(source.getLow24h())
                .volume24h(source.getVolume24h())
                .quoteVolume24h(source.getQuoteVolume24h())
                .timestamp(source.getTimestamp())
                .build();
    }

    private void invalidateMarketDataListCache() {
        marketDataListCache.set(null);
    }

    private void invalidateRealtimePriceCache(String symbol) {
        String normalizedSymbol = normalizeMarketSymbol(symbol);
        if (normalizedSymbol == null || normalizedSymbol.isBlank()) {
            return;
        }
        List<String> sources = List.of("fused", "okx", "binance", "bybit");
        for (String source : sources) {
            realtimePriceCache.remove(buildRealtimePriceCacheKey(normalizedSymbol, source));
        }
    }

    private String buildRealtimePriceCacheKey(String symbol, String source) {
        return normalizeSource(source) + "::" + normalizeMarketSymbol(symbol);
    }

    private String normalizeMarketSymbol(String symbol) {
        return SymbolUtils.normalizeSymbol(symbol);
    }

    private MarketDataDTO.PriceData createPriceDataFromLatestKline(
            String symbol,
            KlineData latestKline,
            BigDecimal preferredBasePrice) {
        return MarketDataDTO.PriceData.builder()
                .symbol(symbol)
                .quoteOrigin(MarketDataDTO.QuoteOrigin.HISTORICAL_KLINE)
                .price(latestKline.getClose())
                .changePercent(resolveChangePercent(
                        latestKline.getClose(),
                        preferredBasePrice,
                        latestKline.calculateChangePercent()))
                .updateTime(toUtcInstant(latestKline.getCloseTime()))
                .build();
    }

    private Instant toUtcInstant(LocalDateTime value) {
        return value == null ? null : DateTimeUtil.utcDateTimeToInstant(value);
    }

    private void refreshPriceCacheInternal(String symbol, KlineData latestKline) {
        if (latestKline != null) {
            MarketDataDTO.PriceData priceData = createPriceDataFromLatestKline(symbol, latestKline, null);
            String cacheKey = RedisKeys.buildPriceKey(symbol);
            cacheJson(cacheKey, priceData, 30, TimeUnit.SECONDS);
            log.debug("刷新价格缓存：交易对={}", symbol);
        }
        invalidateRealtimePriceCache(symbol);
    }

    private void cacheJson(String key, Object value, long ttl, TimeUnit unit) {
        String json = JsonUtil.toJson(value);
        if (json == null || redisUnavailable()) {
            return;
        }
        try {
            stringRedisTemplate.opsForValue().set(key, json, ttl, unit);
        } catch (DataAccessException e) {
            markRedisUnavailable(e);
        }
    }

    /**
     * 从Map中获取BigDecimal值
     */
    private BigDecimal getBigDecimalFromMap(Map<String, Object> map, String key) {
        if (map == null || !map.containsKey(key)) {
            return null;
        }
        return toBigDecimal(map.get(key));
    }

    private record CachedMarketDataList(List<MarketDataDTO> items, long expiresAtMillis) {
        private boolean isFresh(long now) {
            return now < expiresAtMillis;
        }
    }

    private record CachedRealtimePrice(MarketDataDTO.PriceData priceData, long expiresAtMillis) {
        private boolean isFresh(long now) {
            return now < expiresAtMillis;
        }
    }
}
