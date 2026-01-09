package com.crypto.api.controller;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.BacktestResult;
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
 * @since 1.0.0
 */
@Slf4j
@RestController
@RequestMapping("/api/backtest")
@CrossOrigin(origins = { "http://localhost:3000", "http://127.0.0.1:3000" })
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
    public Map<String, Object> runMACDBacktest(@RequestBody BacktestParams params) {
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
            BacktestResult result = backtestService.runMACDBacktest(klines, params);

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
    public Map<String, Object> runRSIBacktest(@RequestBody BacktestParams params) {
        Map<String, Object> response = new HashMap<>();

        try {
            List<KlineData> klines = loadHistoricalKlines(params);

            if (klines.isEmpty()) {
                response.put("success", false);
                response.put("message", "No historical data found for the specified period");
                return response;
            }

            BacktestResult result = backtestService.runRSIBacktest(klines, params);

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
                        "description", "基于KDJ指标的交易策略(开发中)")));

        return response;
    }

    /**
     * 将 symbol 转换为数据库格式（如 BTCUSDT -> BTC-USDT）
     */
    private String normalizeSymbol(String symbol) {
        if (symbol == null) return null;
        if (symbol.contains("-")) return symbol;
        if (symbol.endsWith("USDT")) return symbol.replace("USDT", "-USDT");
        if (symbol.endsWith("BTC")) return symbol.replace("BTC", "-BTC");
        if (symbol.endsWith("ETH")) return symbol.replace("ETH", "-ETH");
        return symbol;
    }

    /**
     * 从ClickHouse加载历史K线数据
     * 只映射KlineData实体类中存在的字段
     */
    @SuppressWarnings("deprecation")
    private List<KlineData> loadHistoricalKlines(BacktestParams params) {
        String dbSymbol = normalizeSymbol(params.getSymbol());
        
        // 将时间戳转换为 LocalDateTime
        LocalDateTime startDt = LocalDateTime.ofInstant(
            java.time.Instant.ofEpochMilli(params.getStartTime()), 
            java.time.ZoneId.systemDefault()
        );
        LocalDateTime endDt = LocalDateTime.ofInstant(
            java.time.Instant.ofEpochMilli(params.getEndTime()), 
            java.time.ZoneId.systemDefault()
        );
        
        String sql = "SELECT " +
                "symbol, `interval`, open_time as window_time, open, high, low, close, volume, " +
                "quote_volume, now() as insert_time " +
                "FROM kline_data " +
                "WHERE symbol = ? " +
                "AND open_time >= ? " +
                "AND open_time <= ? " +
                "ORDER BY open_time ASC";

        return clickHouseJdbcTemplate.query(
                sql,
                new Object[] {
                        dbSymbol,
                        startDt,
                        endDt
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
                });
    }
}
