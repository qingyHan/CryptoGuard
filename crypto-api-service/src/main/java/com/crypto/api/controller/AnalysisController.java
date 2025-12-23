package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.service.AnalysisService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 数据分析控制器 - 提供深度数据分析服务
 *
 * 核心功能：
 * 1. 趋势分析：识别市场趋势方向和强度
 * 2. 技术指标：RSI、MACD、MA等
 * 3. 异常检测：价格/交易量异常识别
 * 4. 支撑/压力位分析
 * 5. 市场情绪分析
 *
 * @author Crypto Analysis Platform
 * @since 2.0.0
 */
@RestController
@RequestMapping("/api/analysis")
@Slf4j
public class AnalysisController {

    @Autowired
    private AnalysisService analysisService;

    /**
     * 获取交易对趋势分析
     * @param symbol 交易对代码 (例如: BTCUSDT)
     * @param period 分析周期（分钟），默认60
     */
    @GetMapping("/trend/{symbol}")
    public ApiResponse<Map<String, Object>> getTrendAnalysis(
            @PathVariable String symbol,
            @RequestParam(defaultValue = "60") int period) {
        
        log.info("获取趋势分析: symbol={}, period={}", symbol, period);
        
        try {
            Map<String, Object> trend = analysisService.getTrendAnalysis(symbol, period);
            return ApiResponse.success(trend);
        } catch (Exception e) {
            log.error("获取趋势分析失败", e);
            return ApiResponse.error("获取趋势分析失败: " + e.getMessage());
        }
    }

    /**
     * 获取技术指标 (RSI, MACD, MA等)
     * @param symbol 交易对代码
     */
    @GetMapping("/indicators/{symbol}")
    public ApiResponse<Map<String, Object>> getTechnicalIndicators(
            @PathVariable String symbol) {
        
        log.info("获取技术指标: symbol={}", symbol);
        
        try {
            Map<String, Object> indicators = analysisService.getTechnicalIndicators(symbol);
            return ApiResponse.success(indicators);
        } catch (Exception e) {
            log.error("获取技术指标失败", e);
            return ApiResponse.error("获取技术指标失败: " + e.getMessage());
        }
    }

    /**
     * 检测价格异常
     * @param symbol 交易对代码
     * @param window 检测窗口（分钟），默认30
     */
    @GetMapping("/anomaly/{symbol}")
    public ApiResponse<Map<String, Object>> detectAnomalies(
            @PathVariable String symbol,
            @RequestParam(defaultValue = "30") int window) {
        
        log.info("检测价格异常: symbol={}, window={}", symbol, window);
        
        try {
            Map<String, Object> anomalies = analysisService.detectAnomalies(symbol, window);
            return ApiResponse.success(anomalies);
        } catch (Exception e) {
            log.error("检测价格异常失败", e);
            return ApiResponse.error("检测价格异常失败: " + e.getMessage());
        }
    }

    /**
     * 获取支撑位和压力位
     * @param symbol 交易对代码
     * @param hours 分析窗口（小时），默认24
     */
    @GetMapping("/levels/{symbol}")
    public ApiResponse<Map<String, Object>> getSupportResistanceLevels(
            @PathVariable String symbol,
            @RequestParam(defaultValue = "24") int hours) {
        
        log.info("获取支撑/压力位: symbol={}, hours={}", symbol, hours);
        
        try {
            Map<String, Object> levels = analysisService.getSupportResistanceLevels(symbol, hours);
            return ApiResponse.success(levels);
        } catch (Exception e) {
            log.error("获取支撑/压力位失败", e);
            return ApiResponse.error("获取支撑/压力位失败: " + e.getMessage());
        }
    }

    /**
     * 获取市场情绪分析
     * @param symbol 交易对代码
     */
    @GetMapping("/sentiment/{symbol}")
    public ApiResponse<Map<String, Object>> getMarketSentiment(
            @PathVariable String symbol) {
        
        log.info("获取市场情绪: symbol={}", symbol);
        
        try {
            Map<String, Object> sentiment = analysisService.getMarketSentiment(symbol);
            return ApiResponse.success(sentiment);
        } catch (Exception e) {
            log.error("获取市场情绪失败", e);
            return ApiResponse.error("获取市场情绪失败: " + e.getMessage());
        }
    }

    /**
     * 获取综合分析报告
     * @param symbol 交易对代码
     */
    @GetMapping("/report/{symbol}")
    public ApiResponse<Map<String, Object>> getComprehensiveReport(
            @PathVariable String symbol) {
        
        log.info("获取综合分析报告: symbol={}", symbol);
        
        try {
            Map<String, Object> report = analysisService.getComprehensiveReport(symbol);
            return ApiResponse.success(report);
        } catch (Exception e) {
            log.error("获取综合分析报告失败", e);
            return ApiResponse.error("获取综合分析报告失败: " + e.getMessage());
        }
    }

    /**
     * 批量获取市场概览分析
     * @param symbols 交易对列表 (逗号分隔，例如: BTCUSDT,ETHUSDT)
     */
    @GetMapping("/overview")
    public ApiResponse<List<Map<String, Object>>> getMarketOverview(
            @RequestParam(required = false) String symbols) {
        
        log.info("获取市场概览分析: symbols={}", symbols);
        
        try {
            List<Map<String, Object>> overview = analysisService.getMarketOverview(symbols);
            return ApiResponse.success(overview);
        } catch (Exception e) {
            log.error("获取市场概览分析失败", e);
            return ApiResponse.error("获取市场概览分析失败: " + e.getMessage());
        }
    }

    /**
     * 获取波动率分析
     * @param symbol 交易对代码
     * @param hours 统计周期（小时），默认24
     */
    @GetMapping("/volatility/{symbol}")
    public ApiResponse<Map<String, Object>> getVolatilityAnalysis(
            @PathVariable String symbol,
            @RequestParam(defaultValue = "24") int hours) {
        
        log.info("获取波动率分析: symbol={}, hours={}", symbol, hours);
        
        try {
            Map<String, Object> volatility = analysisService.getVolatilityAnalysis(symbol, hours);
            return ApiResponse.success(volatility);
        } catch (Exception e) {
            log.error("获取波动率分析失败", e);
            return ApiResponse.error("获取波动率分析失败: " + e.getMessage());
        }
    }

    /**
     * 获取相关性分析
     * @param symbol1 交易对1
     * @param symbol2 交易对2
     * @param hours 分析周期（小时），默认24
     */
    @GetMapping("/correlation")
    public ApiResponse<Map<String, Object>> getCorrelationAnalysis(
            @RequestParam String symbol1,
            @RequestParam String symbol2,
            @RequestParam(defaultValue = "24") int hours) {
        
        log.info("获取相关性分析: symbol1={}, symbol2={}, hours={}", symbol1, symbol2, hours);
        
        try {
            Map<String, Object> correlation = analysisService.getCorrelationAnalysis(symbol1, symbol2, hours);
            return ApiResponse.success(correlation);
        } catch (Exception e) {
            log.error("获取相关性分析失败", e);
            return ApiResponse.error("获取相关性分析失败: " + e.getMessage());
        }
    }
}
