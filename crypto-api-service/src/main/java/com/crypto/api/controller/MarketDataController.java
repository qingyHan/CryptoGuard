package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.service.MarketDataService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 市场数据API控制器
 * 提供市场行情数据查询接口
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */
@Slf4j
@RestController
@RequestMapping("/api/market")
public class MarketDataController {

    private final MarketDataService marketDataService;

    public MarketDataController(MarketDataService marketDataService) {
        this.marketDataService = marketDataService;
    }

    /**
     * 获取实时价格
     * <p>
     * GET /api/market/price/{symbol}
     *
     * @param symbol 交易对符号(如BTCUSDT)
     * @return 实时价格数据
     */
    @GetMapping("/price/{symbol}")
    public ApiResponse<MarketDataDTO.PriceData> getRealtimePrice(@PathVariable String symbol) {
        log.debug("Get realtime price for: {}", symbol);

        MarketDataDTO.PriceData priceData = marketDataService.getRealtimePrice(symbol);

        if (priceData == null) {
            return ApiResponse.notFound("Price data not found for symbol: " + symbol);
        }

        return ApiResponse.success(priceData);
    }

    /**
     * 获取K线数据 - 前端K线图数据接口
     * 
     * 这是前端K线图组件的主要数据接口，支持多种查询方式。
     * 
     * 数据来源优先级：
     * 1. 优先从ClickHouse数据库查询（Flink作业生成的K线数据）
     * 2. 如果数据库无数据，从OKX REST API获取（MarketDataServiceImpl实现）
     * 
     * 支持的查询参数：
     * - symbol：交易对符号（路径参数），如"BTCUSDT"
     * - interval：时间周期，支持：1m、5m、15m、30m、1h、4h、1d
     * - startTime：开始时间（可选），格式：yyyy-MM-dd HH:mm:ss
     * - endTime：结束时间（可选），格式：yyyy-MM-dd HH:mm:ss
     * - limit：返回数量限制（可选，默认100）
     * 
     * 使用示例：
     * GET /api/market/kline/BTCUSDT?interval=1m&limit=200
     * GET /api/market/kline/ETHUSDT?interval=1h&startTime=2025-12-10 00:00:00&endTime=2025-12-10 23:59:59
     * 
     * API端点：GET /api/market/kline/{symbol}?interval=1h&startTime=xxx&endTime=xxx&limit=100
     *
     * @param symbol    交易对符号（如：BTCUSDT、ETHUSDT）
     * @param interval  时间周期，支持：1m、5m、15m、30m、1h、4h、1d
     * @param startTime 开始时间（可选），格式：yyyy-MM-dd HH:mm:ss
     * @param endTime   结束时间（可选），格式：yyyy-MM-dd HH:mm:ss
     * @param limit     返回数量限制（可选，默认100）
     * @return K线数据响应，包含K线数组和数据量
     */
    @GetMapping("/kline/{symbol}")
    public ApiResponse<MarketDataDTO.KlineResponse> getKlineData(
            @PathVariable String symbol,
            @RequestParam(defaultValue = "1h") String interval,
            @RequestParam(required = false) String startTime,
            @RequestParam(required = false) String endTime,
            @RequestParam(defaultValue = "100") Integer limit) {

        log.debug("Get kline data for: {} interval: {} limit: {}", symbol, interval, limit);

        // 构建查询请求
        MarketDataDTO.KlineQueryRequest request = MarketDataDTO.KlineQueryRequest.builder()
                .symbol(symbol)
                .interval(interval)
                .limit(limit)
                .build();

        // 解析时间参数(如果提供)
        if (startTime != null && !startTime.isEmpty()) {
            try {
                request.setStartTime(java.time.LocalDateTime.parse(startTime.replace(" ", "T")));
            } catch (Exception e) {
                return ApiResponse.badRequest("Invalid startTime format, expected: yyyy-MM-dd HH:mm:ss");
            }
        }

        if (endTime != null && !endTime.isEmpty()) {
            try {
                request.setEndTime(java.time.LocalDateTime.parse(endTime.replace(" ", "T")));
            } catch (Exception e) {
                return ApiResponse.badRequest("Invalid endTime format, expected: yyyy-MM-dd HH:mm:ss");
            }
        }

        MarketDataDTO.KlineResponse response = marketDataService.getKlineData(request);

        return ApiResponse.success(response);
    }

    /**
     * 获取交易对列表
     * <p>
     * GET /api/market/symbols?enabled=true
     *
     * @param enabled 是否只返回启用的交易对(可选,默认null返回全部)
     * @return 交易对列表
     */
    @GetMapping("/symbols")
    public ApiResponse<List<MarketDataDTO.SymbolInfo>> getSymbols(
            @RequestParam(name = "enabled", required = false) Boolean enabled) {

        log.debug("Get symbols list, enabled: {}", enabled);

        List<MarketDataDTO.SymbolInfo> symbols;

        if (enabled != null && enabled) {
            symbols = marketDataService.getEnabledSymbols();
        } else {
            symbols = marketDataService.getAllSymbols();
        }

        return ApiResponse.success(symbols);
    }

    /**
     * 获取市场统计数据
     * <p>
     * GET /api/market/statistics
     *
     * @return 市场统计信息
     */
    @GetMapping("/statistics")
    public ApiResponse<MarketDataDTO.MarketStatistics> getMarketStatistics() {
        log.debug("Get market statistics");

        MarketDataDTO.MarketStatistics statistics = marketDataService.getMarketStatistics();

        return ApiResponse.success(statistics);
    }

    /**
     * 获取24小时行情数据
     * <p>
     * GET /api/market/24h/{symbol}
     *
     * @param symbol 交易对符号
     * @return 24小时行情数据
     */
    @GetMapping("/24h/{symbol}")
    public ApiResponse<MarketDataDTO> get24hMarketData(@PathVariable String symbol) {
        log.debug("Get 24h market data for: {}", symbol);

        MarketDataDTO marketData = marketDataService.get24hMarketData(symbol);

        if (marketData == null) {
            return ApiResponse.notFound("Market data not found for symbol: " + symbol);
        }

        return ApiResponse.success(marketData);
    }

    /**
     * 刷新价格缓存
     * <p>
     * POST /api/market/refresh/{symbol}
     *
     * @param symbol 交易对符号
     * @return 操作结果
     */
    @PostMapping("/refresh/{symbol}")
    public ApiResponse<Void> refreshPriceCache(@PathVariable String symbol) {
        log.info("Refresh price cache for: {}", symbol);

        if (symbol == null || symbol.isBlank()) {
            return ApiResponse.badRequest("Symbol is required");
        }

        try {
            marketDataService.refreshPriceCache(symbol);
            return ApiResponse.success("Price cache refreshed successfully", null);
        } catch (Exception e) {
            log.error("Failed to refresh price cache: {}", e.getMessage(), e);
            return ApiResponse.error("Failed to refresh price cache: " + e.getMessage());
        }
    }

    /**
     * 获取市场行情数据列表(前端Market页面使用)
     * <p>
     * GET /api/market/data
     *
     * @return 所有启用的交易对的市场行情数据列表
     */
    @GetMapping("/data")
    public ApiResponse<List<MarketDataDTO>> getMarketData() {
        log.debug("Get market data list");

        try {
            List<MarketDataDTO> marketDataList = marketDataService.getMarketDataList();
            return ApiResponse.success(marketDataList);
        } catch (Exception e) {
            log.error("Failed to get market data list: {}", e.getMessage(), e);
            return ApiResponse.error("Failed to get market data list: " + e.getMessage());
        }
    }

    /**
     * 获取市场概览统计(前端Dashboard使用)
     * <p>
     * GET /api/market/overview
     *
     * @return 市场概览统计信息
     */
    @GetMapping("/overview")
    public ApiResponse<Map<String, Object>> getMarketOverview() {
        log.debug("Get market overview");

        try {
            Map<String, Object> overview = marketDataService.getMarketOverview();
            return ApiResponse.success(overview);
        } catch (Exception e) {
            log.error("Failed to get market overview: {}", e.getMessage(), e);
            return ApiResponse.error("Failed to get market overview: " + e.getMessage());
        }
    }
}
