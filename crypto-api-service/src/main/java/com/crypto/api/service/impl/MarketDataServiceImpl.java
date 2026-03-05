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

import io.micrometer.common.lang.Nullable;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.Arrays;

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
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Service
@SuppressWarnings("null")
public class MarketDataServiceImpl implements MarketDataService {

    private final ClickHouseRepository clickHouseRepository;
    private final SymbolConfigMapper symbolConfigMapper;
    private final RedisTemplate<String, Object> redisTemplate;
    private final OkxApiFallbackService okxApiFallbackService;
    private final KlineAggregationService klineAggregationService;
    private final ObjectMapper objectMapper;

    public MarketDataServiceImpl(ClickHouseRepository clickHouseRepository,
            SymbolConfigMapper symbolConfigMapper,
            RedisTemplate<String, Object> redisTemplate,
            OkxApiFallbackService okxApiFallbackService,
            KlineAggregationService klineAggregationService,
            ObjectMapper objectMapper) {
        this.clickHouseRepository = clickHouseRepository;
        this.symbolConfigMapper = symbolConfigMapper;
        this.redisTemplate = redisTemplate;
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
        String normalizedSource = normalizeSource(source);

        // 1) 优先读取多源实时缓存
        MarketDataDTO.PriceData fromSource = loadPriceFromSourceCache(symbol, normalizedSource);
        if (fromSource != null) {
            return fromSource;
        }

        // 2) 读取旧缓存
        String cacheKey = RedisKeys.buildPriceKey(symbol);
        Object cached = redisTemplate.opsForValue().get(cacheKey);
        if (cached != null) {
            if (cached instanceof MarketDataDTO.PriceData) {
                return (MarketDataDTO.PriceData) cached;
            }
            return objectMapper.convertValue(cached, MarketDataDTO.PriceData.class);
        }

        // 3) 回退到ClickHouse
        return loadPriceFromClickHouse(symbol);
    }

    @Nullable
    private MarketDataDTO.PriceData loadPriceFromClickHouse(String symbol) {
        String cacheKey = RedisKeys.buildPriceKey(symbol);
        KlineData latestKline = clickHouseRepository.queryLatestKline(symbol, "1m");
        if (latestKline == null) {
            log.warn("未找到K线数据：交易对={}", symbol);
            return null;
        }

        // 计算5分钟涨跌幅：查询5分钟前的K线
        BigDecimal changePercent = calculate5MinChangePercent(symbol, latestKline.getClose());

        // 构建价格数据：使用K线的收盘价作为当前价格，使用5分钟涨跌幅
        MarketDataDTO.PriceData priceData = MarketDataDTO.PriceData.builder()
                .symbol(symbol)
                .price(latestKline.getClose())
                .changePercent(changePercent)
                .updateTime(latestKline.getCloseTime())
                .build();

        // 缓存30秒，提高后续查询性能
        redisTemplate.opsForValue().set(cacheKey, priceData, 30, TimeUnit.SECONDS);

        return priceData;
    }

    @Nullable
    private MarketDataDTO.PriceData loadPriceFromSourceCache(String symbol, String source) {
        if ("fused".equals(source)) {
            Map<String, Object> map = toMap(redisTemplate.opsForValue().get("market:fused:" + symbol));
            if (!map.isEmpty()) {
                BigDecimal price = toBigDecimal(map.get("fusedPrice"));
                if (price != null && price.compareTo(BigDecimal.ZERO) > 0) {
                    return MarketDataDTO.PriceData.builder()
                            .symbol(symbol)
                            .price(price)
                            .changePercent(calculate5MinChangePercent(symbol, price))
                            .updateTime(LocalDateTime.now())
                            .build();
                }
            }
            Object fusedPriceObj = redisTemplate.opsForValue().get("market:price:fused:" + symbol);
            BigDecimal fusedPrice = toBigDecimal(fusedPriceObj);
            if (fusedPrice != null && fusedPrice.compareTo(BigDecimal.ZERO) > 0) {
                return MarketDataDTO.PriceData.builder()
                        .symbol(symbol)
                        .price(fusedPrice)
                        .changePercent(calculate5MinChangePercent(symbol, fusedPrice))
                        .updateTime(LocalDateTime.now())
                        .build();
            }
            return null;
        }

        Map<String, Object> map = toMap(redisTemplate.opsForValue()
                .get(String.format("market:source:%s:%s", source, symbol)));
        if (!map.isEmpty()) {
            BigDecimal price = toBigDecimal(map.get("price"));
            if (price != null && price.compareTo(BigDecimal.ZERO) > 0) {
                return MarketDataDTO.PriceData.builder()
                        .symbol(symbol)
                        .price(price)
                        .changePercent(calculate5MinChangePercent(symbol, price))
                        .updateTime(LocalDateTime.now())
                        .build();
            }
        }
        Object sourcePriceObj = redisTemplate.opsForValue().get(String.format("market:price:%s:%s", source, symbol));
        BigDecimal sourcePrice = toBigDecimal(sourcePriceObj);
        if (sourcePrice != null && sourcePrice.compareTo(BigDecimal.ZERO) > 0) {
            return MarketDataDTO.PriceData.builder()
                    .symbol(symbol)
                    .price(sourcePrice)
                    .changePercent(calculate5MinChangePercent(symbol, sourcePrice))
                    .updateTime(LocalDateTime.now())
                    .build();
        }
        return null;
    }

    /**
     * 计算5分钟涨跌幅
     * 
     * @param symbol       交易对
     * @param currentPrice 当前价格
     * @return 5分钟涨跌幅百分比
     */
    private BigDecimal calculate5MinChangePercent(String symbol, BigDecimal currentPrice) {
        try {
            // 查询5分钟前的K线
            KlineData oldKline = clickHouseRepository.queryKlineByTimeOffset(symbol, "1m", 5);
            if (oldKline == null || oldKline.getClose() == null
                    || oldKline.getClose().compareTo(BigDecimal.ZERO) == 0) {
                return BigDecimal.ZERO;
            }

            BigDecimal oldPrice = oldKline.getClose();
            // 涨跌幅 = (当前价格 - 5分钟前价格) / 5分钟前价格 × 100
            return currentPrice.subtract(oldPrice)
                    .divide(oldPrice, 6, RoundingMode.HALF_UP)
                    .multiply(new BigDecimal("100"));
        } catch (Exception e) {
            log.warn("计算5分钟涨跌幅失败：symbol={}, error={}", symbol, e.getMessage());
            return BigDecimal.ZERO;
        }
    }

    /**
     * 查询 K 线数据
     * <p>
     * 支持多种时间周期。数据库只存储1分钟K线，其他周期通过实时聚合生成。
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
        if ("1m".equals(interval)) {
            // 1分钟数据直接查询
            klineDataList = clickHouseRepository.queryKlineData(
                    request.getSymbol(),
                    "1m",
                    request.getStartTime(),
                    request.getEndTime(),
                    limit);
        } else {
            // 其他周期需要从1分钟数据聚合
            klineDataList = klineAggregationService.aggregate(
                    request.getSymbol(),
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
                .symbol(request.getSymbol())
                .interval(interval)
                .data(klineList)
                .count(klineList.size())
                .build();
    }

    @Override
    public List<MarketDataDTO.SymbolInfo> getAllSymbols() {
        List<SymbolConfig> configs = symbolConfigMapper.selectList(null);
        return configs.stream()
                .map(this::convertToSymbolInfo)
                .collect(Collectors.toList());
    }

    @Override
    public List<MarketDataDTO.SymbolInfo> getEnabledSymbols() {
        QueryWrapper<SymbolConfig> wrapper = new QueryWrapper<>();
        wrapper.eq("is_active", 1).eq("collect_enabled", 1);
        List<SymbolConfig> configs = symbolConfigMapper.selectList(wrapper);
        return configs.stream()
                .map(this::convertToSymbolInfo)
                .collect(Collectors.toList());
    }

    @Override
    public MarketDataDTO.MarketStatistics getMarketStatistics() {
        QueryWrapper<SymbolConfig> wrapper = new QueryWrapper<>();
        wrapper.eq("is_active", 1).eq("collect_enabled", 1);
        List<SymbolConfig> enabledSymbols = symbolConfigMapper.selectList(wrapper);

        int totalSymbols = enabledSymbols.size();
        int risingCount = 0;
        int fallingCount = 0;
        int flatCount = 0;

        BigDecimal totalVolume = BigDecimal.ZERO;
        BigDecimal totalChangePercent = BigDecimal.ZERO;

        MarketDataDTO.SymbolInfo topGainer = null;
        MarketDataDTO.SymbolInfo topLoser = null;
        BigDecimal maxGain = BigDecimal.valueOf(-1000);
        BigDecimal maxLoss = BigDecimal.valueOf(1000);

        // 统计各个交易对的数据
        for (SymbolConfig config : enabledSymbols) {
            try {
                Map<String, Object> stats = clickHouseRepository.query24hStatistics(config.getSymbol());
                if (stats == null || stats.isEmpty()) {
                    continue;
                }

                MarketDataDTO.PriceData priceData = getRealtimePrice(config.getSymbol());
                if (priceData == null) {
                    continue;
                }

                // 统一口径：使用5分钟涨跌幅来统计上涨/下跌家数
                BigDecimal changePercent = BigDecimal.ZERO;
                BigDecimal basePrice = clickHouseRepository.getOpenPriceBefore(config.getSymbol(), 5);
                if (basePrice != null && basePrice.compareTo(BigDecimal.ZERO) > 0) {
                    changePercent = priceData.getPrice().subtract(basePrice)
                            .divide(basePrice, 6, RoundingMode.HALF_UP)
                            .multiply(new BigDecimal("100"));
                } else if (priceData.getChangePercent() != null) {
                    changePercent = priceData.getChangePercent();
                }

                if (changePercent != null) {
                    totalChangePercent = totalChangePercent.add(changePercent);

                    if (changePercent.compareTo(BigDecimal.ZERO) > 0) {
                        risingCount++;
                        if (changePercent.compareTo(maxGain) > 0) {
                            maxGain = changePercent;
                            // 注意：这里需要传入新的changePercent构造临时对象
                            priceData.setChangePercent(changePercent); 
                            topGainer = convertToSymbolInfoWithPrice(config, priceData, stats);
                        }
                    } else if (changePercent.compareTo(BigDecimal.ZERO) < 0) {
                        fallingCount++;
                        if (changePercent.compareTo(maxLoss) < 0) {
                            maxLoss = changePercent;
                            priceData.setChangePercent(changePercent);
                            topLoser = convertToSymbolInfoWithPrice(config, priceData, stats);
                        }
                    } else {
                        flatCount++;
                    }
                }

                // 累加24小时成交量
                Object volume24h = stats.get("volume_24h");
                if (volume24h != null) {
                    totalVolume = totalVolume.add(new BigDecimal(volume24h.toString()));
                }

            } catch (Exception e) {
                log.warn("获取统计数据失败：交易对={}，错误={}", config.getSymbol(), e.getMessage());
            }
        }

        // 计算平均涨跌幅
        BigDecimal avgChangePercent = totalSymbols > 0
                ? totalChangePercent.divide(BigDecimal.valueOf(totalSymbols), 4, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;

        return MarketDataDTO.MarketStatistics.builder()
                .totalSymbols(totalSymbols)
                .risingCount(risingCount)
                .fallingCount(fallingCount)
                .flatCount(flatCount)
                .totalVolume24h(totalVolume)
                .avgChangePercent(avgChangePercent)
                .topGainer(topGainer)
                .topLoser(topLoser)
                .statisticsTime(LocalDateTime.now())
                .build();
    }

    @Override
    public MarketDataDTO get24hMarketData(String symbol) {
        // 获取24小时统计数据
        Map<String, Object> stats = clickHouseRepository.query24hStatistics(symbol);

        // 如果ClickHouse无数据，返回null以触发fallback逻辑
        if (stats == null || stats.isEmpty()) {
            log.warn("未找到K线数据：交易对={}", symbol);
            return null;
        }

        // 获取实时价格
        MarketDataDTO.PriceData priceData = getRealtimePrice(symbol);
        if (priceData == null) {
            return null;
        }

        // 计算动态涨跌幅：优先使用5分钟前价格，以展示更实时的波动
        // 这解决了刚启动时因数据不足24小时显示0%的问题
        BigDecimal changePercent = BigDecimal.ZERO;
        BigDecimal basePrice = clickHouseRepository.getOpenPriceBefore(symbol, 5);
        
        // 如果5分钟前没数据（比如刚启动），降级尝试24h前数据
        if (basePrice == null) {
            basePrice = getBigDecimalFromMap(stats, "open_24h");
        }

        BigDecimal currentPrice = priceData.getPrice();

        if (basePrice != null && basePrice.compareTo(BigDecimal.ZERO) > 0 && currentPrice != null) {
            changePercent = currentPrice.subtract(basePrice)
                    .divide(basePrice, 6, RoundingMode.HALF_UP)
                    .multiply(new BigDecimal("100"));
        } else if (priceData.getChangePercent() != null) {
            // 最后的兜底
            changePercent = priceData.getChangePercent();
        }

        return MarketDataDTO.builder()
                .symbol(symbol)
                .price(currentPrice)
                .change24h(changePercent) // 此时这里实际存放的是5m或24h涨跌幅
                .high24h(getBigDecimalFromMap(stats, "high_24h"))
                .low24h(getBigDecimalFromMap(stats, "low_24h"))
                .volume24h(getBigDecimalFromMap(stats, "volume_24h"))
                .quoteVolume24h(getBigDecimalFromMap(stats, "quote_volume_24h"))
                .timestamp(priceData.getUpdateTime())
                .build();
    }

    @Override
    public void refreshPriceCache(String symbol) {
        KlineData latestKline = clickHouseRepository.queryLatestKline(symbol, "1m");
        if (latestKline != null) {
            MarketDataDTO.PriceData priceData = MarketDataDTO.PriceData.builder()
                    .symbol(symbol)
                    .price(latestKline.getClose())
                    .changePercent(latestKline.calculateChangePercent())
                    .updateTime(latestKline.getCloseTime())
                    .build();

            String cacheKey = RedisKeys.buildPriceKey(symbol);
            redisTemplate.opsForValue().set(cacheKey, priceData, 30, TimeUnit.SECONDS);
            log.debug("刷新价格缓存：交易对={}", symbol);
        }
    }

    @Override
    public void batchRefreshPriceCache(List<String> symbols) {
        for (String symbol : symbols) {
            try {
                refreshPriceCache(symbol);
            } catch (Exception e) {
                log.warn("刷新价格缓存失败：交易对={}，错误={}", symbol, e.getMessage());
            }
        }
    }

    /**
     * 转换KlineData为DTO
     */
    private MarketDataDTO.KlineData convertToKlineDTO(KlineData klineData) {
        return MarketDataDTO.KlineData.builder()
                .openTime(klineData.getOpenTime())
                .open(klineData.getOpen() != null ? klineData.getOpen().toPlainString() : "0.00")
                .high(klineData.getHigh() != null ? klineData.getHigh().toPlainString() : "0.00")
                .low(klineData.getLow() != null ? klineData.getLow().toPlainString() : "0.00")
                .close(klineData.getClose() != null ? klineData.getClose().toPlainString() : "0.00")
                .volume(klineData.getVolume() != null ? klineData.getVolume().toPlainString() : "0.00")
                .quoteVolume(klineData.getQuoteVolume() != null ? klineData.getQuoteVolume().toPlainString() : "0.00")
                .trades(klineData.getTrades())
                .build();
    }

    /**
     * 转换SymbolConfig为SymbolInfo
     */
    private MarketDataDTO.SymbolInfo convertToSymbolInfo(SymbolConfig config) {
        MarketDataDTO.PriceData priceData = getRealtimePrice(config.getSymbol());
        Map<String, Object> stats = clickHouseRepository.query24hStatistics(config.getSymbol());

        return MarketDataDTO.SymbolInfo.builder()
                .symbol(config.getSymbol())
                .baseAsset(config.getBaseCurrency())
                .quoteAsset(config.getQuoteCurrency())
                .status("TRADING") // 默认状态
                .enabled(config.getIsActive())
                .lastPrice(priceData != null ? priceData.getPrice() : null)
                .change24h(priceData != null ? priceData.getChangePercent() : null)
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
        List<MarketDataDTO.SymbolInfo> symbolInfos = getEnabledSymbols();

        // 如果没有启用的交易对，使用默认的4个交易对
        if (symbolInfos.isEmpty()) {
            symbolInfos = Arrays.asList(
                    MarketDataDTO.SymbolInfo.builder().symbol("BTC-USDT").baseAsset("BTC").quoteAsset("USDT")
                            .enabled(true).build(),
                    MarketDataDTO.SymbolInfo.builder().symbol("ETH-USDT").baseAsset("ETH").quoteAsset("USDT")
                            .enabled(true).build(),
                    MarketDataDTO.SymbolInfo.builder().symbol("BNB-USDT").baseAsset("BNB").quoteAsset("USDT")
                            .enabled(true).build(),
                    MarketDataDTO.SymbolInfo.builder().symbol("SOL-USDT").baseAsset("SOL").quoteAsset("USDT")
                            .enabled(true).build());
        }

        // 使用并行流并发获取数据，显著提升性能
        return symbolInfos.parallelStream().map(symbolInfo -> {
            try {
                // 从ClickHouse获取24h数据
                MarketDataDTO marketData = get24hMarketData(symbolInfo.getSymbol());

                // 如果ClickHouse没有数据，尝试从OKX API获取
                if (marketData == null) {
                    marketData = okxApiFallbackService.fetchTicker(symbolInfo.getSymbol());
                }

                // 如果还是没有数据，创建默认数据占位符
                if (marketData == null) {
                    // log.warn("No data available for {}, creating placeholder",
                    // symbolInfo.getSymbol());
                    marketData = MarketDataDTO.builder()
                            .symbol(symbolInfo.getSymbol())
                            .price(BigDecimal.ZERO)
                            .change24h(BigDecimal.ZERO)
                            .high24h(BigDecimal.ZERO)
                            .low24h(BigDecimal.ZERO)
                            .volume24h(BigDecimal.ZERO)
                            .quoteVolume24h(BigDecimal.ZERO)
                            .timestamp(LocalDateTime.now())
                            .build();
                }
                return marketData;
            } catch (Exception e) {
                log.error("获取市场数据失败：交易对={}，错误={}", symbolInfo.getSymbol(), e.getMessage());
                // 出错时返回占位符
                return MarketDataDTO.builder()
                        .symbol(symbolInfo.getSymbol())
                        .price(BigDecimal.ZERO)
                        .change24h(BigDecimal.ZERO)
                        .high24h(BigDecimal.ZERO)
                        .low24h(BigDecimal.ZERO)
                        .volume24h(BigDecimal.ZERO)
                        .quoteVolume24h(BigDecimal.ZERO)
                        .timestamp(LocalDateTime.now())
                        .build();
            }
        }).collect(Collectors.toList());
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
        Map<String, Object> map = toMap(redisTemplate.opsForValue().get("market:fused:" + symbol));
        if (!map.isEmpty()) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("stdSymbol", symbol);
            payload.put("fusedPrice", toBigDecimal(map.get("fusedPrice")));
            payload.put("sourcePrices", normalizeDecimalMap(map.get("sourcePrices")));
            payload.put("sourceWeights", normalizeDecimalMap(map.get("sourceWeights")));
            payload.put("confidence", toBigDecimal(map.get("confidence")));
            Object ts = map.get("timestamp");
            payload.put("timestamp", ts == null ? LocalDateTime.now().toString() : ts);
            return payload;
        }
        MarketDataDTO.PriceData priceData = getRealtimePrice(symbol, "fused");
        if (priceData == null) {
            return Map.of();
        }
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("stdSymbol", symbol);
        fallback.put("fusedPrice", priceData.getPrice());
        fallback.put("sourcePrices", Map.of());
        fallback.put("sourceWeights", Map.of());
        fallback.put("confidence", BigDecimal.ZERO);
        fallback.put("timestamp", LocalDateTime.now().toString());
        return fallback;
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
                } catch (Exception e) {
                    log.debug("JSON数组解析失败: {}", trimmed);
                }
            }
            try {
                return new BigDecimal(trimmed);
            } catch (Exception e) {
                return null;
            }
        }
        try {
            return new BigDecimal(String.valueOf(value));
        } catch (Exception e) {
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
            } catch (Exception ignore) {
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

    /**
     * 从Map中获取BigDecimal值
     */
    private BigDecimal getBigDecimalFromMap(Map<String, Object> map, String key) {
        if (map == null || !map.containsKey(key)) {
            return null;
        }
        Object value = map.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal) {
            return (BigDecimal) value;
        }
        return new BigDecimal(value.toString());
    }
}
