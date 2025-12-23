package com.crypto.api.service.impl;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.entity.SymbolConfig;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.SymbolConfigMapper;
import com.crypto.api.service.MarketDataService;
import com.crypto.common.constants.RedisKeys;
import com.crypto.common.entity.KlineData;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.Arrays;

/**
 * 市场数据服务实现类
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */
@Slf4j
@Service
public class MarketDataServiceImpl implements MarketDataService {

    private final ClickHouseRepository clickHouseRepository;
    private final SymbolConfigMapper symbolConfigMapper;
    private final RedisTemplate<String, Object> redisTemplate;

    public MarketDataServiceImpl(ClickHouseRepository clickHouseRepository,
                                 SymbolConfigMapper symbolConfigMapper,
                                 RedisTemplate<String, Object> redisTemplate) {
        this.clickHouseRepository = clickHouseRepository;
        this.symbolConfigMapper = symbolConfigMapper;
        this.redisTemplate = redisTemplate;
    }

    @Override
    public MarketDataDTO.PriceData getRealtimePrice(String symbol) {
        // 尝试从Redis缓存获取
        String cacheKey = RedisKeys.buildPriceKey(symbol);
        Object cached = redisTemplate.opsForValue().get(cacheKey);

        if (cached != null) {
            log.debug("Price data found in cache for {}", symbol);
            return JSON.parseObject(JSON.toJSONString(cached), MarketDataDTO.PriceData.class);
        }

        // 缓存未命中,从ClickHouse查询最新K线
        KlineData latestKline = clickHouseRepository.queryLatestKline(symbol, "1m");
        if (latestKline == null) {
            log.warn("No kline data found for {}", symbol);
            return null;
        }

        // 构建价格数据
        MarketDataDTO.PriceData priceData = MarketDataDTO.PriceData.builder()
                .symbol(symbol)
                .price(latestKline.getClose())
                .changePercent(latestKline.calculateChangePercent())
                .updateTime(latestKline.getCloseTime())
                .build();

        // 缓存30秒
        redisTemplate.opsForValue().set(cacheKey, priceData, 30, TimeUnit.SECONDS);

        return priceData;
    }

    @Override
    public MarketDataDTO.KlineResponse getKlineData(MarketDataDTO.KlineQueryRequest request) {
        if (request.getSymbol() == null || request.getInterval() == null) {
            throw new IllegalArgumentException("Symbol and interval are required");
        }

        // 设置默认限制
        Integer limit = request.getLimit();
        if (limit == null || limit <= 0) {
            limit = 100;
        }
        if (limit > 1000) {
            limit = 1000; // 最多返回1000条
        }

        // 查询K线数据
        List<KlineData> klineDataList = clickHouseRepository.queryKlineData(
                request.getSymbol(),
                request.getInterval(),
                request.getStartTime(),
                request.getEndTime(),
                limit
        );

        // 转换为DTO
        List<MarketDataDTO.KlineData> klineList = klineDataList.stream()
                .map(this::convertToKlineDTO)
                .collect(Collectors.toList());

        return MarketDataDTO.KlineResponse.builder()
                .symbol(request.getSymbol())
                .interval(request.getInterval())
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

                BigDecimal changePercent = priceData.getChangePercent();
                if (changePercent != null) {
                    totalChangePercent = totalChangePercent.add(changePercent);

                    if (changePercent.compareTo(BigDecimal.ZERO) > 0) {
                        risingCount++;
                        if (changePercent.compareTo(maxGain) > 0) {
                            maxGain = changePercent;
                            topGainer = convertToSymbolInfoWithPrice(config, priceData, stats);
                        }
                    } else if (changePercent.compareTo(BigDecimal.ZERO) < 0) {
                        fallingCount++;
                        if (changePercent.compareTo(maxLoss) < 0) {
                            maxLoss = changePercent;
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
                log.warn("Failed to get statistics for {}: {}", config.getSymbol(), e.getMessage());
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
            log.warn("No kline data found for {}", symbol);
            return null;
        }
        
        // 获取实时价格
        MarketDataDTO.PriceData priceData = getRealtimePrice(symbol);
        if (priceData == null) {
            return null;
        }

        return MarketDataDTO.builder()
                .symbol(symbol)
                .price(priceData.getPrice())
                .change24h(priceData.getChangePercent())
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
            log.debug("Refreshed price cache for {}", symbol);
        }
    }

    @Override
    public void batchRefreshPriceCache(List<String> symbols) {
        for (String symbol : symbols) {
            try {
                refreshPriceCache(symbol);
            } catch (Exception e) {
                log.warn("Failed to refresh price cache for {}: {}", symbol, e.getMessage());
            }
        }
    }

    /**
     * 转换KlineData为DTO
     */
    private MarketDataDTO.KlineData convertToKlineDTO(KlineData klineData) {
        return MarketDataDTO.KlineData.builder()
                .openTime(klineData.getOpenTime())
                .open(klineData.getOpen())
                .high(klineData.getHigh())
                .low(klineData.getLow())
                .close(klineData.getClose())
                .volume(klineData.getVolume())
                .quoteVolume(klineData.getQuoteVolume())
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
                .status("TRADING")  // 默认状态
                .enabled(config.getIsActive())
                .lastPrice(priceData != null ? priceData.getPrice() : null)
                .change24h(priceData != null ? priceData.getChangePercent() : null)
                .volume24h(getBigDecimalFromMap(stats, "volume_24h"))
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
                .build();
    }

    @Override
    public List<MarketDataDTO> getMarketDataList() {
        List<MarketDataDTO.SymbolInfo> symbolInfos = getEnabledSymbols();
        List<MarketDataDTO> marketDataList = new ArrayList<>();

        // 如果没有启用的交易对，使用默认的4个交易对
        if (symbolInfos.isEmpty()) {
            symbolInfos = Arrays.asList(
                MarketDataDTO.SymbolInfo.builder().symbol("BTCUSDT").baseAsset("BTC").quoteAsset("USDT").enabled(true).build(),
                MarketDataDTO.SymbolInfo.builder().symbol("ETHUSDT").baseAsset("ETH").quoteAsset("USDT").enabled(true).build(),
                MarketDataDTO.SymbolInfo.builder().symbol("BNBUSDT").baseAsset("BNB").quoteAsset("USDT").enabled(true).build(),
                MarketDataDTO.SymbolInfo.builder().symbol("SOLUSDT").baseAsset("SOL").quoteAsset("USDT").enabled(true).build()
            );
        }

        for (MarketDataDTO.SymbolInfo symbolInfo : symbolInfos) {
            try {
            // 从ClickHouse获取24h数据
            MarketDataDTO marketData = get24hMarketData(symbolInfo.getSymbol());
            
                // 如果ClickHouse没有数据，尝试从OKX API获取
                if (marketData == null) {
                    marketData = fetchFromOkxApi(symbolInfo.getSymbol());
                }
                
                // 如果还是没有数据，创建默认数据占位符
                if (marketData == null) {
                    log.warn("No data available for {}, creating placeholder", symbolInfo.getSymbol());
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
                
                // 添加数据（包括占位符）
                marketDataList.add(marketData);
            } catch (Exception e) {
                log.error("Error getting market data for {}: {}", symbolInfo.getSymbol(), e.getMessage());
                // 即使出错也添加占位符，确保前端能显示
                marketDataList.add(MarketDataDTO.builder()
                        .symbol(symbolInfo.getSymbol())
                        .price(BigDecimal.ZERO)
                        .change24h(BigDecimal.ZERO)
                        .high24h(BigDecimal.ZERO)
                        .low24h(BigDecimal.ZERO)
                        .volume24h(BigDecimal.ZERO)
                        .quoteVolume24h(BigDecimal.ZERO)
                        .timestamp(LocalDateTime.now())
                        .build());
            }
        }

        return marketDataList;
    }
    
    /**
     * 从OKX API获取实时价格数据（作为fallback）
     */
    private MarketDataDTO fetchFromOkxApi(String symbol) {
        try {
            // 转换symbol格式: BTCUSDT -> BTC-USDT
            String instId = symbol.replace("USDT", "-USDT");
            
            // 尝试从Redis缓存获取OKX数据
            String cacheKey = "okx:ticker:" + instId;
            try {
                Object cached = redisTemplate.opsForValue().get(cacheKey);
                if (cached != null) {
                    MarketDataDTO cachedData = JSON.parseObject(JSON.toJSONString(cached), MarketDataDTO.class);
                    if (cachedData != null && cachedData.getPrice() != null && cachedData.getPrice().compareTo(BigDecimal.ZERO) > 0) {
                        log.debug("Using cached OKX data for {}", symbol);
                        return cachedData;
                    }
                }
            } catch (Exception e) {
                log.warn("Failed to get cached OKX data for {}: {}", symbol, e.getMessage());
            }
            
            // 调用OKX REST API（带超时配置）
            org.springframework.http.client.SimpleClientHttpRequestFactory factory = 
                new org.springframework.http.client.SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(5000);
            factory.setReadTimeout(10000);
            
            RestTemplate restTemplate = new RestTemplate(factory);
            String url = "https://www.okx.com/api/v5/market/ticker?instId=" + instId;
            
            String response = restTemplate.getForObject(url, String.class);
            if (response == null || response.isEmpty()) {
                log.warn("OKX API returned null or empty for {}", instId);
                return null;
            }
            
            JSONObject jsonResponse = JSON.parseObject(response);
            if (jsonResponse == null) {
                log.warn("OKX API response parse failed for {}", instId);
                return null;
            }
            
            String code = jsonResponse.getString("code");
            if (!"0".equals(code)) {
                log.warn("OKX API error for {}: code={}, msg={}", instId, code, jsonResponse.getString("msg"));
                return null;
            }
            
            JSONArray dataArray = jsonResponse.getJSONArray("data");
            if (dataArray == null || dataArray.isEmpty()) {
                log.warn("OKX API returned empty data array for {}", instId);
                return null;
            }
            
            JSONObject ticker = dataArray.getJSONObject(0);
            if (ticker == null) {
                log.warn("OKX API ticker object is null for {}", instId);
                return null;
            }
            
            BigDecimal lastPrice = new BigDecimal(ticker.getString("last"));
            BigDecimal open24h = new BigDecimal(ticker.getString("open24h"));
            BigDecimal high24h = new BigDecimal(ticker.getString("high24h"));
            BigDecimal low24h = new BigDecimal(ticker.getString("low24h"));
            BigDecimal vol24h = new BigDecimal(ticker.getString("vol24h"));
            BigDecimal volCcy24h = new BigDecimal(ticker.getString("volCcy24h"));
            
            // 计算24h涨跌幅
            BigDecimal change24h = BigDecimal.ZERO;
            if (open24h.compareTo(BigDecimal.ZERO) > 0) {
                change24h = lastPrice.subtract(open24h)
                        .divide(open24h, 4, RoundingMode.HALF_UP)
                        .multiply(new BigDecimal("100"));
            }
            
            MarketDataDTO marketData = MarketDataDTO.builder()
                    .symbol(symbol)
                    .price(lastPrice)
                    .change24h(change24h)
                    .high24h(high24h)
                    .low24h(low24h)
                    .volume24h(vol24h)
                    .quoteVolume24h(volCcy24h)
                    .timestamp(LocalDateTime.now())
                    .build();
            
            // 缓存30秒
            try {
                redisTemplate.opsForValue().set(cacheKey, marketData, 30, TimeUnit.SECONDS);
            } catch (Exception e) {
                log.warn("Failed to cache OKX data: {}", e.getMessage());
            }
            
            log.debug("Fetched {} data from OKX API: price={}, change={}%", 
                    symbol, lastPrice, change24h);
            
            return marketData;
            
        } catch (org.springframework.web.client.ResourceAccessException e) {
            log.warn("OKX API connection timeout for {}: {}", symbol, e.getMessage());
            return null;
        } catch (Exception e) {
            log.error("Failed to fetch {} from OKX API: {}", symbol, e.getMessage(), e);
            return null;
        }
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
