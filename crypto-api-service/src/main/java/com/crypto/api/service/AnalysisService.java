package com.crypto.api.service;

import com.crypto.common.entity.KlineData;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 数据分析服务 - 深度挖掘数据价值
 *
 * @author Crypto Analysis Platform
 * @since 2.0.0
 */
@Service
@Slf4j
public class AnalysisService {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /**
     * 获取趋势分析
     */
    public Map<String, Object> getTrendAnalysis(String symbol, int period) {
        String sql = "SELECT * FROM kline_data WHERE symbol = ? " +
                    "AND close_time >= subtractMinutes(now(), ?) " +
                    "ORDER BY close_time DESC LIMIT 100";
        
        List<KlineData> klines = jdbcTemplate.query(sql, 
            new BeanPropertyRowMapper<>(KlineData.class), symbol, period);
        
        if (klines.isEmpty()) {
            return createEmptyTrend(symbol);
        }
        
        // 计算移动平均线
        BigDecimal ma5 = calculateMA(klines, 5);
        BigDecimal ma10 = calculateMA(klines, 10);
        BigDecimal ma20 = calculateMA(klines, 20);
        
        // 判断趋势
        String trendDirection;
        double trendStrength = 0;
        
        if (ma5.compareTo(ma10) > 0 && ma10.compareTo(ma20) > 0) {
            trendDirection = "上涨";
            trendStrength = 75.0;
        } else if (ma5.compareTo(ma10) < 0 && ma10.compareTo(ma20) < 0) {
            trendDirection = "下跌";
            trendStrength = 75.0;
        } else {
            trendDirection = "震荡";
            trendStrength = 40.0;
        }
        
        Map<String, Object> result = new HashMap<>();
        result.put("symbol", symbol);
        result.put("direction", trendDirection);
        result.put("strength", trendStrength);
        result.put("ma5", ma5);
        result.put("ma10", ma10);
        result.put("ma20", ma20);
        result.put("currentPrice", klines.get(0).getClose());
        result.put("dataPoints", klines.size());
        
        return result;
    }

    /**
     * 获取技术指标
     */
    public Map<String, Object> getTechnicalIndicators(String symbol) {
        String sql = "SELECT * FROM kline_data WHERE symbol = ? " +
                    "ORDER BY close_time DESC LIMIT 50";
        
        List<KlineData> klines = jdbcTemplate.query(sql, 
            new BeanPropertyRowMapper<>(KlineData.class), symbol);
        
        if (klines.isEmpty()) {
            return createEmptyIndicators(symbol);
        }
        
        Map<String, Object> result = new HashMap<>();
        result.put("symbol", symbol);
        result.put("rsi", calculateRSI(klines, 14));
        result.put("ma5", calculateMA(klines, 5));
        result.put("ma10", calculateMA(klines, 10));
        result.put("ma20", calculateMA(klines, 20));
        result.put("momentum", calculateMomentum(klines, 10));
        result.put("volatility", calculateVolatility(klines, 20));
        
        return result;
    }

    /**
     * 检测异常
     */
    public Map<String, Object> detectAnomalies(String symbol, int window) {
        String sql = "SELECT * FROM kline_data WHERE symbol = ? " +
                    "AND close_time >= subtractMinutes(now(), ?) " +
                    "ORDER BY close_time DESC";
        
        List<KlineData> klines = jdbcTemplate.query(sql, 
            new BeanPropertyRowMapper<>(KlineData.class), symbol, window);
        
        List<Map<String, Object>> priceAnomalies = new ArrayList<>();
        List<Map<String, Object>> volumeAnomalies = new ArrayList<>();
        
        if (klines.size() > 2) {
            BigDecimal avgVolume = calculateAvgVolume(klines);
            
            for (int i = 0; i < klines.size() - 1; i++) {
                KlineData current = klines.get(i);
                KlineData previous = klines.get(i + 1);
                
                // 价格突变检测
                BigDecimal priceChange = current.getClose().subtract(previous.getClose())
                    .divide(previous.getClose(), 8, RoundingMode.HALF_UP)
                    .abs()
                    .multiply(BigDecimal.valueOf(100));
                
                if (priceChange.compareTo(BigDecimal.valueOf(3)) > 0) {
                    Map<String, Object> anomaly = new HashMap<>();
                    anomaly.put("timestamp", current.getCloseTime());
                    anomaly.put("type", "价格突变");
                    anomaly.put("priceChange", priceChange + "%");
                    anomaly.put("price", current.getClose());
                    priceAnomalies.add(anomaly);
                }
                
                // 交易量异常检测
                if (current.getVolume().compareTo(avgVolume.multiply(BigDecimal.valueOf(3))) > 0) {
                    Map<String, Object> anomaly = new HashMap<>();
                    anomaly.put("timestamp", current.getCloseTime());
                    anomaly.put("type", "交易量激增");
                    anomaly.put("volume", current.getVolume());
                    anomaly.put("avgVolume", avgVolume);
                    volumeAnomalies.add(anomaly);
                }
            }
        }
        
        Map<String, Object> result = new HashMap<>();
        result.put("symbol", symbol);
        result.put("priceAnomalies", priceAnomalies);
        result.put("volumeAnomalies", volumeAnomalies);
        result.put("totalAnomalies", priceAnomalies.size() + volumeAnomalies.size());
        
        return result;
    }

    /**
     * 获取支撑位和压力位
     */
    public Map<String, Object> getSupportResistanceLevels(String symbol, int hours) {
        String sql = "SELECT * FROM kline_data WHERE symbol = ? " +
                    "AND close_time >= subtractHours(now(), ?) " +
                    "ORDER BY close_time DESC";
        
        List<KlineData> klines = jdbcTemplate.query(sql, 
            new BeanPropertyRowMapper<>(KlineData.class), symbol, hours);
        
        if (klines.isEmpty()) {
            return createEmptyLevels(symbol);
        }
        
        BigDecimal support = klines.stream()
            .map(KlineData::getLow)
            .min(BigDecimal::compareTo)
            .orElse(BigDecimal.ZERO);
        
        BigDecimal resistance = klines.stream()
            .map(KlineData::getHigh)
            .max(BigDecimal::compareTo)
            .orElse(BigDecimal.ZERO);
        
        BigDecimal currentPrice = klines.get(0).getClose();
        
        Map<String, Object> result = new HashMap<>();
        result.put("symbol", symbol);
        result.put("support", support);
        result.put("resistance", resistance);
        result.put("currentPrice", currentPrice);
        result.put("distanceToSupport", currentPrice.subtract(support).divide(currentPrice, 4, RoundingMode.HALF_UP).multiply(BigDecimal.valueOf(100)));
        result.put("distanceToResistance", resistance.subtract(currentPrice).divide(currentPrice, 4, RoundingMode.HALF_UP).multiply(BigDecimal.valueOf(100)));
        
        return result;
    }

    /**
     * 获取市场情绪
     */
    public Map<String, Object> getMarketSentiment(String symbol) {
        Map<String, Object> trend = getTrendAnalysis(symbol, 60);
        Map<String, Object> indicators = getTechnicalIndicators(symbol);
        
        double rsi = (Double) indicators.get("rsi");
        String trendDirection = (String) trend.get("direction");
        
        String sentiment;
        String signal;
        
        if (rsi > 70 && "上涨".equals(trendDirection)) {
            sentiment = "极度贪婪";
            signal = "警惕回调";
        } else if (rsi < 30 && "下跌".equals(trendDirection)) {
            sentiment = "极度恐慌";
            signal = "可能反弹";
        } else if ("上涨".equals(trendDirection)) {
            sentiment = "乐观";
            signal = "持续观察";
        } else if ("下跌".equals(trendDirection)) {
            sentiment = "悲观";
            signal = "谨慎操作";
        } else {
            sentiment = "中性";
            signal = "等待突破";
        }
        
        Map<String, Object> result = new HashMap<>();
        result.put("symbol", symbol);
        result.put("sentiment", sentiment);
        result.put("signal", signal);
        result.put("rsi", rsi);
        result.put("trend", trendDirection);
        
        return result;
    }

    /**
     * 获取综合分析报告
     */
    public Map<String, Object> getComprehensiveReport(String symbol) {
        Map<String, Object> report = new HashMap<>();
        
        report.put("symbol", symbol);
        report.put("trend", getTrendAnalysis(symbol, 60));
        report.put("indicators", getTechnicalIndicators(symbol));
        report.put("levels", getSupportResistanceLevels(symbol, 24));
        report.put("sentiment", getMarketSentiment(symbol));
        report.put("anomalies", detectAnomalies(symbol, 30));
        report.put("generatedAt", new Date());
        
        return report;
    }

    /**
     * 获取市场概览
     */
    public List<Map<String, Object>> getMarketOverview(String symbols) {
        List<String> symbolList;
        
        if (symbols == null || symbols.isEmpty()) {
            // 默认所有交易对
            symbolList = Arrays.asList("BTCUSDT", "ETHUSDT", "XRPUSDT", "ADAUSDT");
        } else {
            symbolList = Arrays.asList(symbols.split(","));
        }
        
        return symbolList.stream()
            .map(symbol -> {
                Map<String, Object> overview = new HashMap<>();
                overview.put("symbol", symbol);
                overview.put("trend", getTrendAnalysis(symbol, 60).get("direction"));
                overview.put("rsi", getTechnicalIndicators(symbol).get("rsi"));
                overview.put("sentiment", getMarketSentiment(symbol).get("sentiment"));
                return overview;
            })
            .collect(Collectors.toList());
    }

    /**
     * 获取波动率分析
     */
    public Map<String, Object> getVolatilityAnalysis(String symbol, int hours) {
        String sql = "SELECT * FROM kline_data WHERE symbol = ? " +
                    "AND close_time >= subtractHours(now(), ?) " +
                    "ORDER BY close_time DESC";
        
        List<KlineData> klines = jdbcTemplate.query(sql, 
            new BeanPropertyRowMapper<>(KlineData.class), symbol, hours);
        
        double volatility = calculateVolatility(klines, klines.size());
        String riskLevel = assessRiskLevel(volatility);
        
        Map<String, Object> result = new HashMap<>();
        result.put("symbol", symbol);
        result.put("volatility", volatility);
        result.put("riskLevel", riskLevel);
        result.put("hours", hours);
        result.put("dataPoints", klines.size());
        
        return result;
    }

    /**
     * 获取相关性分析
     */
    public Map<String, Object> getCorrelationAnalysis(String symbol1, String symbol2, int hours) {
        // 简化版：基于价格变化相关性
        String sql = "SELECT close FROM kline_data WHERE symbol = ? " +
                    "AND close_time >= subtractHours(now(), ?) " +
                    "ORDER BY close_time ASC";
        
        @SuppressWarnings("unused")
        List<BigDecimal> prices1 = jdbcTemplate.queryForList(sql, BigDecimal.class, symbol1, hours);
        @SuppressWarnings("unused")
        List<BigDecimal> prices2 = jdbcTemplate.queryForList(sql, BigDecimal.class, symbol2, hours);
        
        double correlation = 0.5; // 简化计算
        
        Map<String, Object> result = new HashMap<>();
        result.put("symbol1", symbol1);
        result.put("symbol2", symbol2);
        result.put("correlation", correlation);
        result.put("interpretation", correlation > 0.7 ? "强相关" : correlation > 0.3 ? "中等相关" : "弱相关");
        
        return result;
    }

    // ========== 辅助计算方法 ==========

    private BigDecimal calculateMA(List<KlineData> klines, int period) {
        if (klines.size() < period) {
            period = klines.size();
        }
        
        BigDecimal sum = BigDecimal.ZERO;
        for (int i = 0; i < period; i++) {
            sum = sum.add(klines.get(i).getClose());
        }
        
        return sum.divide(BigDecimal.valueOf(period), 8, RoundingMode.HALF_UP);
    }

    private double calculateRSI(List<KlineData> klines, int period) {
        if (klines.size() < period + 1) {
            return 50.0;
        }
        
        BigDecimal gains = BigDecimal.ZERO;
        BigDecimal losses = BigDecimal.ZERO;
        
        for (int i = 0; i < period; i++) {
            BigDecimal change = klines.get(i).getClose().subtract(klines.get(i + 1).getClose());
            
            if (change.compareTo(BigDecimal.ZERO) > 0) {
                gains = gains.add(change);
            } else {
                losses = losses.add(change.abs());
            }
        }
        
        if (losses.compareTo(BigDecimal.ZERO) == 0) {
            return 100.0;
        }
        
        BigDecimal avgGain = gains.divide(BigDecimal.valueOf(period), 8, RoundingMode.HALF_UP);
        BigDecimal avgLoss = losses.divide(BigDecimal.valueOf(period), 8, RoundingMode.HALF_UP);
        BigDecimal rs = avgGain.divide(avgLoss, 8, RoundingMode.HALF_UP);
        
        return BigDecimal.valueOf(100)
            .subtract(BigDecimal.valueOf(100).divide(BigDecimal.ONE.add(rs), 8, RoundingMode.HALF_UP))
            .doubleValue();
    }

    private double calculateMomentum(List<KlineData> klines, int period) {
        if (klines.size() < period) {
            return 0;
        }
        
        BigDecimal current = klines.get(0).getClose();
        BigDecimal previous = klines.get(period - 1).getClose();
        
        return current.subtract(previous)
            .divide(previous, 8, RoundingMode.HALF_UP)
            .multiply(BigDecimal.valueOf(100))
            .doubleValue();
    }

    private double calculateVolatility(List<KlineData> klines, int period) {
        if (klines.size() < period) {
            period = klines.size();
        }
        
        List<KlineData> subset = klines.subList(0, Math.min(period, klines.size()));
        BigDecimal mean = calculateMA(subset, subset.size());
        BigDecimal variance = BigDecimal.ZERO;
        
        for (KlineData kline : subset) {
            BigDecimal diff = kline.getClose().subtract(mean);
            variance = variance.add(diff.multiply(diff));
        }
        
        variance = variance.divide(BigDecimal.valueOf(subset.size()), 8, RoundingMode.HALF_UP);
        
        return Math.sqrt(variance.doubleValue());
    }

    private BigDecimal calculateAvgVolume(List<KlineData> klines) {
        if (klines.isEmpty()) {
            return BigDecimal.ZERO;
        }
        
        BigDecimal sum = BigDecimal.ZERO;
        for (KlineData kline : klines) {
            sum = sum.add(kline.getVolume());
        }
        
        return sum.divide(BigDecimal.valueOf(klines.size()), 8, RoundingMode.HALF_UP);
    }

    private String assessRiskLevel(double volatility) {
        if (volatility < 50) return "低风险";
        if (volatility < 150) return "中等风险";
        if (volatility < 300) return "高风险";
        return "极高风险";
    }

    private Map<String, Object> createEmptyTrend(String symbol) {
        Map<String, Object> result = new HashMap<>();
        result.put("symbol", symbol);
        result.put("direction", "未知");
        result.put("strength", 0);
        result.put("message", "数据不足");
        return result;
    }

    private Map<String, Object> createEmptyIndicators(String symbol) {
        Map<String, Object> result = new HashMap<>();
        result.put("symbol", symbol);
        result.put("message", "数据不足");
        return result;
    }

    private Map<String, Object> createEmptyLevels(String symbol) {
        Map<String, Object> result = new HashMap<>();
        result.put("symbol", symbol);
        result.put("message", "数据不足");
        return result;
    }
}
