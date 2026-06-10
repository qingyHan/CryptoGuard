package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 回测策略目录 Controller。
 * <p>
 * 仅暴露"可用策略列表"这一静态目录端点。实际回测执行统一由
 * {@link BacktestRunController}（{@code POST /api/backtests/runs}）承载。
 * </p>
 *
 * <p>历史说明：早期的单数便捷端点 {@code /api/backtest/macd}、{@code /api/backtest/rsi}
 * 已随接口规范化（单数 backtest → 复数 backtests）彻底移除，前端只调用
 * {@code /api/backtests/*} 规范路径。</p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@RestController
public class BacktestController {

    /**
     * 获取可用的回测策略列表。
     */
    @GetMapping("/api/backtests/strategies")
    public ApiResponse<List<Map<String, String>>> getAvailableStrategies() {
        List<Map<String, String>> strategies = List.of(
                Map.of("id", "macd", "name", "MACD Cross Strategy",
                        "description", "基于MACD金叉死叉的交易策略"),
                Map.of("id", "rsi", "name", "RSI Oversold/Overbought Strategy",
                        "description", "基于RSI超买超卖的交易策略"),
                Map.of("id", "bollinger", "name", "Bollinger Bands Strategy",
                        "description", "基于布林带突破的交易策略"),
                Map.of("id", "kdj", "name", "KDJ Strategy",
                        "description", "基于KDJ指标的交易策略"));

        return ApiResponse.success(strategies);
    }
}
