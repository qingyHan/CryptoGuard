package com.crypto.api.service.impl;

import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.port.outbound.MarketDataQueryPort.QuoteStoreUnavailableException;
import com.crypto.api.entity.SymbolConfig;
import com.crypto.api.exception.ClickHouseQueryException;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.QuoteReferenceRepository;
import com.crypto.api.repository.SymbolConfigMapper;
import com.crypto.api.service.MarketDataService;
import com.crypto.api.service.support.KlineAggregationService;
import com.crypto.api.service.support.OkxApiFallbackService;
import com.crypto.common.constants.RedisKeys;
import com.crypto.common.entity.KlineData;
import com.crypto.common.market.QuoteAvailability;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.JsonUtil;
import com.crypto.common.utils.SymbolUtils;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.common.lang.Nullable;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

/**
 * 市场数据服务实现
 * <p>
 * 负责聚合 ClickHouse (历史数据)、Redis (实时缓存) 和 OKX API (降级兜底) 的数据。
 * </p>
 * 
 * 实时价格只采纳具有当前资格的完整 Redis 快照；历史 K 线兜底保留历史来源。
 * 行情列表补充规范 K 线的统计，并可读取 OKX 参考数据；参考数据不声明为合格融合报价。
 * K 线读取与聚合交由规范 K 线仓储和聚合服务承担。
 */
@Slf4j
@Service
public class MarketDataServiceImpl implements MarketDataService {

    private static final List<String> DEFAULT_MARKET_SYMBOLS = List.of(
            "BTC-USDT",
            "ETH-USDT",
            "BNB-USDT",
            "SOL-USDT");
    private static final long MARKET_DATA_LIST_CACHE_TTL_MS = 2_000L;
    private static final long REALTIME_PRICE_CACHE_TTL_MS = 1_000L;

    private final ClickHouseRepository clickHouseRepository;
    private final QuoteReferenceRepository quoteReferenceRepository;
    private final SymbolConfigMapper symbolConfigMapper;
    private final StringRedisTemplate stringRedisTemplate;
    private final OkxApiFallbackService okxApiFallbackService;
    private final KlineAggregationService klineAggregationService;
    private final ObjectMapper objectMapper;
    private final Counter referenceLookupFailures;
    private final Counter historicalKlineFallbacks;
    private final AtomicReference<CachedMarketDataList> marketDataListCache = new AtomicReference<>();
    // 使用带容量限制的缓存，防止极端情况下的内存膨胀
    private static final int MAX_REALTIME_PRICE_CACHE_SIZE = 200;
    private final Map<String, CachedRealtimePrice> realtimePriceCache = new ConcurrentHashMap<>();

    /**
     * Redis 不可用时实例暂停重复访问；展示读可降级为历史参考，交易读返回无当前报价。
     */
    public static final long REDIS_BACKOFF_MS = 15_000L;
    private LongSupplier clock = System::currentTimeMillis;
    private volatile long redisUnavailableUntil;

    private boolean redisUnavailable() {
        return clock.getAsLong() < redisUnavailableUntil;
    }

    private void markRedisUnavailable(DataAccessException e) {
        redisUnavailableUntil = clock.getAsLong() + REDIS_BACKOFF_MS;
        log.warn("行情 Redis 不可用，{} ms 内暂停访问: type={}", REDIS_BACKOFF_MS, e.getClass().getSimpleName());
    }

    /** 读一个行情键；Redis 不可用（或仍在退避期）时为 null，调用方按缓存缺失继续降级。 */
    @Nullable
    private String redisGet(String key) {
        return redisGet(key, false);
    }

    @Nullable
    private String redisGet(String key, boolean requireRedis) {
        if (redisUnavailable()) {
            if (requireRedis) {
                throw new QuoteStoreUnavailableException(null);
            }
            return null;
        }
        try {
            return stringRedisTemplate.opsForValue().get(key);
        } catch (DataAccessException e) {
            markRedisUnavailable(e);
            if (requireRedis) {
                throw new QuoteStoreUnavailableException(e);
            }
            return null;
        }
    }

    public MarketDataServiceImpl(ClickHouseRepository clickHouseRepository,
            SymbolConfigMapper symbolConfigMapper,
            StringRedisTemplate stringRedisTemplate,
            OkxApiFallbackService okxApiFallbackService,
            KlineAggregationService klineAggregationService,
            ObjectMapper objectMapper, MeterRegistry registry,
            QuoteReferenceRepository quoteReferenceRepository) {
        this.clickHouseRepository = clickHouseRepository;
        this.quoteReferenceRepository = quoteReferenceRepository;
        this.symbolConfigMapper = symbolConfigMapper;
        this.stringRedisTemplate = stringRedisTemplate;
        this.okxApiFallbackService = okxApiFallbackService;
        this.klineAggregationService = klineAggregationService;
        this.objectMapper = objectMapper;
        this.referenceLookupFailures = registry.counter("market.quote.reference.errors");
        this.historicalKlineFallbacks = registry.counter("market.quote.fallback.historical_kline");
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
    public MarketDataDTO.PriceData getCurrentQuote(String symbol, String source) {
        String normalizedSymbol = normalizeMarketSymbol(symbol);
        if (normalizedSymbol == null || normalizedSymbol.isBlank()) return null;
        // 交易读取直接核验共享投影，不复用可能为历史参考的展示缓存。
        return loadPriceFromSourceCache(normalizedSymbol, normalizeSource(source), null, true);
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
        long now = clock.getAsLong();
        CachedRealtimePrice cached = realtimePriceCache.get(cacheKey);
        if (cached != null && cached.isFresh(now)) {
            return copyPriceData(cached.priceData());
        }

        MarketDataDTO.PriceData current = loadPriceFromSourceCache(normalizedSymbol, normalizedSource, null, false);
        MarketDataDTO.PriceData loaded = resolveDisplayQuote(normalizedSymbol, current);
        if (loaded != null) {
            // 超过容量上限时清理过期条目
            if (realtimePriceCache.size() >= MAX_REALTIME_PRICE_CACHE_SIZE) {
                long evictNow = clock.getAsLong();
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
    private MarketDataDTO.PriceData resolveDisplayQuote(String symbol, @Nullable MarketDataDTO.PriceData current) {
        MarketDataDTO.PriceData quote = current == null ? loadFallbackPrice(symbol) : current;
        if (quote == null) return null;

        BigDecimal preferredBasePrice = loadPreferredBasePrice(symbol);
        if (current != null && !current.isRealtimeAvailable(Instant.ofEpochMilli(clock.getAsLong()))) {
            // 基准读等待期间报价仍可能过期，沿用同一结果和既有历史参考规则。
            quote = loadFallbackPrice(symbol);
        }
        if (quote != null) quote.setChangePercent(resolveChangePercent(quote.getPrice(), preferredBasePrice));
        return quote;
    }

    @Nullable
    private MarketDataDTO.PriceData loadFallbackPrice(String symbol) {
        MarketDataDTO.PriceData historical = loadHistoricalPriceCache(symbol, null);
        MarketDataDTO.PriceData fallback = historical != null ? historical : loadPriceFromClickHouse(symbol);
        if (fallback != null) {
            historicalKlineFallbacks.increment();
        }
        return fallback;
    }

    @Nullable
    private MarketDataDTO.PriceData loadHistoricalPriceCache(String symbol, BigDecimal preferredBasePrice) {
        String cached = redisGet(RedisKeys.buildPriceKey(symbol));
        MarketDataDTO.PriceData price = cached == null ? null : JsonUtil.fromJson(cached, MarketDataDTO.PriceData.class);
        if (price == null || price.getPrice() == null || price.getPrice().signum() <= 0
                || price.getQuoteOrigin() == MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT
                || price.getQuoteOrigin() == MarketDataDTO.QuoteOrigin.SOURCE_SNAPSHOT) return null;
        MarketDataDTO.PriceData result = copyPriceDataWithChange(price,
                resolveChangePercent(price.getPrice(), preferredBasePrice));
        result.setSymbol(price.getSymbol() == null ? symbol : price.getSymbol());
        result.setAvailability(QuoteAvailability.UNAVAILABLE);
        result.setValidUntil(null);
        return result;
    }

    @Nullable
    private MarketDataDTO.PriceData loadPriceFromClickHouse(String symbol) {
        String cacheKey = RedisKeys.buildPriceKey(symbol);
        KlineData latestKline = clickHouseRepository.queryLatestCanonicalKline(symbol, "1m");
        if (latestKline == null || latestKline.getClose() == null || latestKline.getClose().signum() <= 0) {
            log.warn("未找到有效K线收盘价：交易对={}", symbol);
            return null;
        }

        MarketDataDTO.PriceData priceData = createPriceDataFromLatestKline(symbol, latestKline);
        // 缓存30秒，提高后续查询性能
        cacheJson(cacheKey, priceData, 30, TimeUnit.SECONDS);

        return priceData;
    }

    @Nullable
    private MarketDataDTO.PriceData loadPriceFromSourceCache(
            String symbol, String source, BigDecimal preferredBasePrice, boolean requireRedis) {
        boolean fused = "fused".equals(source);
        String key = fused ? RedisKeys.buildMarketFusedStateKey(symbol) : RedisKeys.buildMarketSourceStateKey(source, symbol);
        Map<String, Object> snapshot = toMap(redisGet(key, requireRedis));
        return priceFromSnapshot(symbol, snapshot, fused, preferredBasePrice);
    }

    @Nullable
    private MarketDataDTO.PriceData priceFromSnapshot(String symbol, Map<String, Object> snapshot,
            boolean fused, BigDecimal preferredBasePrice) {
        BigDecimal observedPrice;
        try {
            observedPrice = toBigDecimal(snapshot.get(fused ? "fusedPrice" : "price"));
        } catch (NumberFormatException invalidPrice) {
            return null;
        }
        MarketDataDTO.PriceData price = MarketDataDTO.PriceData.builder()
                .symbol(symbol)
                .quoteOrigin(fused ? MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT : MarketDataDTO.QuoteOrigin.SOURCE_SNAPSHOT)
                .availability(QuoteAvailability.fromWire(snapshot.get("availability")))
                .validUntil(toSnapshotInstant(snapshot.get("validUntil")))
                .generatedAt(toSnapshotMillis(snapshot.get("generatedAt")))
                .price(observedPrice)
                .updateTime(toSnapshotInstant(snapshot.get(fused ? "timestamp" : "eventTime")))
                .build();
        if (!price.isRealtimeAvailable(Instant.ofEpochMilli(clock.getAsLong()))) return null;
        price.setChangePercent(resolveChangePercent(price.getPrice(), preferredBasePrice));
        return price;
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
        if (limit > MarketDataDTO.KlineQueryRequest.MAX_LIMIT) {
            limit = MarketDataDTO.KlineQueryRequest.MAX_LIMIT;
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
            String symbol = config.getSymbol();
            if (symbol == null || symbol.isBlank()) {
                continue;
            }
            Map<String, Object> stats = statsBySymbol.get(symbol);
            if (stats == null || stats.isEmpty()) {
                continue;
            }

            MarketDataDTO.PriceData priceData = getRealtimePriceForAggregation(
                    symbol,
                    getBigDecimalFromMap(stats, "open_24h"));
            if (priceData == null) {
                continue;
            }

            BigDecimal changePercent = resolveChangePercent(
                    priceData.getPrice(),
                    getBigDecimalFromMap(stats, "open_24h"));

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
            changePercent = resolveChangePercent(priceData.getPrice(), basePrice);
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
        long now = clock.getAsLong();
        CachedMarketDataList cached = marketDataListCache.get();
        if (cached != null && cached.isFresh(now)) {
            return copyMarketDataList(cached.items());
        }

        List<String> symbols = loadMarketDataSymbols();
        Map<String, Map<String, Object>> statsBySymbol = clickHouseRepository.queryCanonical24hStatisticsBatch(symbols);
        // 行情读取包含 I/O，避免在公共 ForkJoinPool 中并行阻塞。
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
        MarketDataDTO.PriceData current = priceFromSnapshot(normalizedSymbol, map, true, null);
        MarketDataDTO.PriceData priceData = resolveDisplayQuote(normalizedSymbol, current);
        if (priceData != null && priceData.getQuoteOrigin() == MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("stdSymbol", normalizedSymbol);
            payload.put("quoteOrigin", MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT);
            payload.put("fusedPrice", priceData.getPrice());
            payload.put("availability", priceData.getAvailability());
            payload.put("validUntil", priceData.getValidUntil());
            payload.put("generatedAt", priceData.getGeneratedAt());
            payload.put("changePercent", priceData.getChangePercent());
            payload.put("sourcePrices", normalizeDecimalMap(map.get("sourcePrices")));
            payload.put("sourceWeights", normalizeDecimalMap(map.get("sourceWeights")));
            payload.put("sourceDq", normalizeDecimalMap(map.get("sourceDq")));
            payload.put("sourceTrust", normalizeDecimalMap(map.get("sourceTrust")));
            payload.put("sourceRollingTrust", map.getOrDefault("sourceRollingTrust", Map.of()));
            payload.put("sourceEventTimes", map.getOrDefault("sourceEventTimes", Map.of()));
            payload.put("confidence", toBigDecimal(map.get("confidence")));
            payload.put("timestamp", toSnapshotInstant(map.get("timestamp")));
            // 采集端融合时使用的阈值；旧快照没有时不给
            Map<String, Object> thresholds = normalizeDecimalMap(map.get("thresholds"));
            if (!thresholds.isEmpty()) {
                payload.put("thresholds", thresholds);
            }
            return payload;
        }
        Long generatedAt = toSnapshotMillis(map.get("generatedAt"));
        boolean withdrawn = QuoteAvailability.fromWire(map.get("availability")) == QuoteAvailability.UNAVAILABLE
                && generatedAt != null && generatedAt > 0;
        if (priceData == null && !withdrawn) return Map.of();
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("stdSymbol", normalizedSymbol);
        fallback.put("quoteOrigin", priceData == null ? MarketDataDTO.QuoteOrigin.UNKNOWN : priceData.getQuoteOrigin());
        fallback.put("availability", QuoteAvailability.UNAVAILABLE);
        fallback.put("validUntil", null);
        fallback.put("generatedAt", generatedAt);
        fallback.put("fusedPrice", priceData == null ? null : priceData.getPrice());
        fallback.put("changePercent", priceData == null ? null : priceData.getChangePercent());
        fallback.put("sourcePrices", Map.of());
        fallback.put("sourceWeights", Map.of());
        fallback.put("sourceDq", Map.of());
        fallback.put("sourceTrust", Map.of());
        fallback.put("sourceRollingTrust", Map.of());
        fallback.put("sourceEventTimes", Map.of());
        fallback.put("confidence", null);
        fallback.put("timestamp", priceData == null ? toSnapshotInstant(map.get("timestamp")) : priceData.getUpdateTime());
        return fallback;
    }

    private Long toSnapshotMillis(Object value) {
        if (!(value instanceof Number number)) return null;
        try {
            return new BigDecimal(number.toString()).longValueExact();
        } catch (NumberFormatException | ArithmeticException invalid) {
            return null;
        }
    }

    /** 保留报价自身的时刻；裸价格或损坏时间不能用读取时刻冒充新鲜数据。 */
    private Instant toSnapshotInstant(Object value) {
        if (value == null) return null;
        if (value instanceof Instant instant) return instant;
        if (value instanceof Number number) {
            Long millis = toSnapshotMillis(number);
            return millis != null && millis > 0 ? Instant.ofEpochMilli(millis) : null;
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
        String normalized = source.trim().toLowerCase(Locale.ROOT);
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
                } catch (JsonProcessingException | NumberFormatException e) {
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
                        new TypeReference<Map<String, Object>>() {});
                return parsed == null ? Map.of() : parsed;
            } catch (JsonProcessingException ignore) {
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
        return unavailableMarketData(symbol);
    }

    private MarketDataDTO buildMarketData(
            String symbol,
            Map<String, Object> stats,
            boolean allowClickHouseFallback) {
        BigDecimal basePrice = getBigDecimalFromMap(stats, "open_24h");

        MarketDataDTO.PriceData priceData = getRealtimePriceForAggregation(symbol, basePrice, allowClickHouseFallback);
        if (priceData == null) {
            return null;
        }

        return MarketDataDTO.builder()
                .symbol(symbol)
                .price(priceData.getPrice())
                .quoteOrigin(priceData.getQuoteOrigin())
                .availability(priceData.getAvailability())
                .validUntil(priceData.getValidUntil())
                .generatedAt(priceData.getGeneratedAt())
                .change24h(resolveChangePercent(priceData.getPrice(), basePrice))
                .high24h(getBigDecimalFromMap(stats, "high_24h"))
                .low24h(getBigDecimalFromMap(stats, "low_24h"))
                .volume24h(getBigDecimalFromMap(stats, "volume_24h"))
                .quoteVolume24h(getBigDecimalFromMap(stats, "quote_volume_24h"))
                .timestamp(priceData.getUpdateTime())
                .build();
    }

    @Nullable
    private BigDecimal loadPreferredBasePrice(String symbol) {
        try {
            return quoteReferenceRepository.findFiveMinuteOpen(symbol);
        } catch (ClickHouseQueryException failure) {
            referenceLookupFailures.increment();
            log.debug("报价涨跌幅基准不可用: symbol={}, reason={}", symbol, failure.failureKind());
            return null;
        }
    }

    private MarketDataDTO.PriceData getRealtimePriceForAggregation(String symbol, BigDecimal preferredBasePrice) {
        return getRealtimePriceForAggregation(symbol, preferredBasePrice, true);
    }

    private MarketDataDTO.PriceData getRealtimePriceForAggregation(
            String symbol,
            BigDecimal preferredBasePrice,
            boolean allowClickHouseFallback) {
        MarketDataDTO.PriceData sourcePrice = loadPriceFromSourceCache(symbol, "fused", preferredBasePrice, false);
        if (sourcePrice != null) return sourcePrice;

        MarketDataDTO.PriceData historical = loadHistoricalPriceCache(symbol, preferredBasePrice);
        if (historical != null) return historical;

        if (!allowClickHouseFallback) {
            return null;
        }

        KlineData latestKline = clickHouseRepository.queryLatestCanonicalKline(symbol, "1m");
        if (latestKline == null || latestKline.getClose() == null || latestKline.getClose().signum() <= 0) {
            return null;
        }
        return MarketDataDTO.PriceData.builder()
                .symbol(symbol)
                .quoteOrigin(MarketDataDTO.QuoteOrigin.HISTORICAL_KLINE)
                .price(latestKline.getClose())
                .changePercent(resolveChangePercent(
                        latestKline.getClose(),
                        preferredBasePrice))
                .updateTime(toUtcInstant(latestKline.getCloseTime()))
                .build();
    }

    private BigDecimal resolveChangePercent(
            BigDecimal currentPrice,
            BigDecimal basePrice) {
        if (currentPrice != null
                && basePrice != null
                && basePrice.compareTo(BigDecimal.ZERO) > 0) {
            return currentPrice.subtract(basePrice)
                    .divide(basePrice, 6, RoundingMode.HALF_UP)
                    .multiply(new BigDecimal("100"));
        }
        return null;
    }

    private MarketDataDTO.PriceData copyPriceDataWithChange(
            MarketDataDTO.PriceData priceData,
            BigDecimal changePercent) {
        return MarketDataDTO.PriceData.builder()
                .symbol(priceData.getSymbol())
                .quoteOrigin(priceData.getQuoteOrigin())
                .availability(priceData.getAvailability())
                .validUntil(priceData.getValidUntil())
                .generatedAt(priceData.getGeneratedAt())
                .price(priceData.getPrice())
                .changePercent(changePercent)
                .updateTime(priceData.getUpdateTime())
                .build();
    }

    private MarketDataDTO unavailableMarketData(String symbol) {
        return MarketDataDTO.builder()
                .symbol(symbol)
                .quoteOrigin(MarketDataDTO.QuoteOrigin.UNKNOWN)
                .availability(QuoteAvailability.UNAVAILABLE)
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
                .availability(source.getAvailability())
                .validUntil(source.getValidUntil())
                .generatedAt(source.getGeneratedAt())
                .price(source.getPrice())
                .changePercent(source.getChangePercent())
                .updateTime(source.getUpdateTime())
                .build();
    }

    private MarketDataDTO copyMarketData(MarketDataDTO source) {
        return MarketDataDTO.builder()
                .symbol(source.getSymbol())
                .price(source.getPrice())
                .quoteOrigin(source.getQuoteOrigin())
                .availability(source.getAvailability())
                .validUntil(source.getValidUntil())
                .generatedAt(source.getGeneratedAt())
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

    @Override
    public void onRealtimeQuoteChanged(String symbol, QuoteAvailability availability) {
        invalidateRealtimePriceCache(symbol);
        CachedMarketDataList cached = marketDataListCache.get();
        if (cached == null) return;
        String normalizedSymbol = normalizeMarketSymbol(symbol);
        MarketDataDTO previous = cached.items().stream()
                .filter(item -> Objects.equals(normalizedSymbol, item.getSymbol()))
                .findFirst().orElse(null);
        // 正常价格推送不打穿包含 ClickHouse 统计的短期列表缓存，撤回和恢复则即时失效。
        if (previous != null && (availability != QuoteAvailability.AVAILABLE
                || previous.getAvailability() != QuoteAvailability.AVAILABLE)) {
            marketDataListCache.compareAndSet(cached, null);
        }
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

    private MarketDataDTO.PriceData createPriceDataFromLatestKline(String symbol, KlineData latestKline) {
        return MarketDataDTO.PriceData.builder()
                .symbol(symbol)
                .quoteOrigin(MarketDataDTO.QuoteOrigin.HISTORICAL_KLINE)
                .price(latestKline.getClose())
                .updateTime(toUtcInstant(latestKline.getCloseTime()))
                .build();
    }

    private Instant toUtcInstant(LocalDateTime value) {
        return value == null ? null : DateTimeUtil.utcDateTimeToInstant(value);
    }

    private void refreshPriceCacheInternal(String symbol, KlineData latestKline) {
        if (latestKline != null && latestKline.getClose() != null && latestKline.getClose().signum() > 0) {
            MarketDataDTO.PriceData priceData = createPriceDataFromLatestKline(symbol, latestKline);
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
            return now < expiresAtMillis && items.stream().noneMatch(item ->
                    item.getAvailability() == QuoteAvailability.AVAILABLE
                            && (item.getValidUntil() == null || !item.getValidUntil().isAfter(Instant.ofEpochMilli(now))));
        }
    }

    private record CachedRealtimePrice(MarketDataDTO.PriceData priceData, long expiresAtMillis) {
        private boolean isFresh(long now) {
            if (now >= expiresAtMillis) return false;
            return switch (priceData.getQuoteOrigin()) {
                case FUSED_SNAPSHOT, SOURCE_SNAPSHOT -> priceData.isRealtimeAvailable(Instant.ofEpochMilli(now));
                default -> true;
            };
        }
    }
}
