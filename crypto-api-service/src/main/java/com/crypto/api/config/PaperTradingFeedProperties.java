package com.crypto.api.config;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

import static com.crypto.api.dto.MarketDataDTO.KlineQueryRequest.MAX_LIMIT;

/** 实时模拟盘的单批恢复量与策略历史窗口；查询预算受行情端口单次上限约束。 */
@Data
@Validated
@Component
@ConfigurationProperties(prefix = "crypto.paper-trading.feed")
public class PaperTradingFeedProperties {

    @Min(1)
    @Max(MAX_LIMIT)
    private int maxBarsPerBatch = 100;

    @Min(1)
    @Max(MAX_LIMIT)
    private int strategyWindowBars = 500;

    @AssertTrue(message = "strategyWindowBars + maxBarsPerBatch - 1 must not exceed the market query limit")
    public boolean isQueryBudgetValid() {
        return (long) strategyWindowBars + maxBarsPerBatch - 1 <= MAX_LIMIT;
    }
}
