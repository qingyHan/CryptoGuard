package com.crypto.api.controller;

import com.crypto.api.service.BacktestService;
import com.crypto.common.entity.KlineData;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 策略回测Controller
 * 提供交易策略的历史数据回测功能
 *
 * @author Crypto Analysis Platform
 * @since 2.0.0
 */
@Slf4j
@RestController
@RequestMapping("/api/backtest")
@CrossOrigin(origins = "*")
public class BacktestController {

    private final BacktestService backtestService;
    private final JdbcTemplate clickHouseJdbcTemplate;

    public BacktestController(BacktestService backtestService,
                            JdbcTemplate clickHouseJdbcTemplate) {
        this.backtestService = backtestService;
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    /**
     * 执行MACD策略回测
     */
    @PostMapping("/macd")
    public Map<String, Object> runMACDBacktest(@RequestBody BacktestService.BacktestParams params) {
        Map<String, Object> response = new HashMap<>();
        
        try {
            // 从ClickHouse查询历史K线数据
            List<KlineData> klines = loadHistoricalKlines(params);
            
            if (klines.isEmpty()) {
                response.put("success", false);
                response.put("message", "No historical data found for the specified period");
                return response;
            }

            // 执行回测
            BacktestService.BacktestResult result = backtestService.runMACDBacktest(klines, params);
            
            response.put("success", true);
            response.put("result", result);
            response.put("dataPoints", klines.size());

        } catch (Exception e) {
            log.error("Error running MACD backtest: {}", e.getMessage(), e);
            response.put("success", false);
            response.put("error", e.getMessage());
        }

        return response;
    }

    /**
     * 执行RSI策略回测
     */
    @PostMapping("/rsi")
    public Map<String, Object> runRSIBacktest(@RequestBody BacktestService.BacktestParams params) {
        Map<String, Object> response = new HashMap<>();
        
        try {
            List<KlineData> klines = loadHistoricalKlines(params);
            
            if (klines.isEmpty()) {
                response.put("success", false);
                response.put("message", "No historical data found for the specified period");
                return response;
            }

            BacktestService.BacktestResult result = backtestService.runRSIBacktest(klines, params);
            
            response.put("success", true);
            response.put("result", result);
            response.put("dataPoints", klines.size());

        } catch (Exception e) {
            log.error("Error running RSI backtest: {}", e.getMessage(), e);
            response.put("success", false);
            response.put("error", e.getMessage());
        }

        return response;
    }

    /**
     * 获取可用的回测策略列表
     */
    @GetMapping("/strategies")
    public Map<String, Object> getAvailableStrategies() {
        Map<String, Object> response = new HashMap<>();
        
        response.put("strategies", List.of(
                Map.of("id", "macd", "name", "MACD Cross Strategy", 
                       "description", "基于MACD金叉死叉的交易策略"),
                Map.of("id", "rsi", "name", "RSI Oversold/Overbought Strategy",
                       "description", "基于RSI超买超卖的交易策略"),
                Map.of("id", "bollinger", "name", "Bollinger Bands Strategy",
                       "description", "基于布林带突破的交易策略(开发中)"),
                Map.of("id", "kdj", "name", "KDJ Strategy",
                       "description", "基于KDJ指标的交易策略(开发中)")
        ));

        return response;
    }

    /**
     * 从ClickHouse加载历史K线数据
     * 只映射KlineData实体类中存在的字段
     */
    @SuppressWarnings("deprecation")
    private List<KlineData> loadHistoricalKlines(BacktestService.BacktestParams params) {
        String sql = "SELECT " +
                "symbol, `interval`, window_time, open, high, low, close, volume, " +
                "quote_volume, now() as insert_time " +
                "FROM crypto.kline_data " +
                "WHERE symbol = ? " +
                "AND window_time >= ? " +
                "AND window_time <= ? " +
                "ORDER BY window_time ASC";

        return clickHouseJdbcTemplate.query(
                sql,
                new Object[]{
                        params.getSymbol(),
                        new Timestamp(params.getStartTime()),
                        new Timestamp(params.getEndTime())
                },
                (rs, rowNum) -> {
                    KlineData kline = new KlineData();
                    kline.setSymbol(rs.getString("symbol"));
                    kline.setInterval(rs.getString("interval"));
                    
                    // 使用openTime而不是windowTime
                    Timestamp windowTime = rs.getTimestamp("window_time");
                    LocalDateTime openTime = windowTime.toLocalDateTime();
                    kline.setOpenTime(openTime);
                    
                    // 假设closeTime = openTime + interval (简化处理)
                    kline.setCloseTime(openTime); // 实际可以根据interval计算
                    
                    kline.setOpen(rs.getBigDecimal("open"));
                    kline.setHigh(rs.getBigDecimal("high"));
                    kline.setLow(rs.getBigDecimal("low"));
                    kline.setClose(rs.getBigDecimal("close"));
                    kline.setVolume(rs.getBigDecimal("volume"));
                    kline.setQuoteVolume(rs.getBigDecimal("quote_volume"));
                    
                    // trades字段设置为默认值
                    kline.setTrades(0);
                    
                    // insertTime
                    kline.setInsertTime(rs.getTimestamp("insert_time").toLocalDateTime());
                    
                    return kline;
                }
        );
    }
}
