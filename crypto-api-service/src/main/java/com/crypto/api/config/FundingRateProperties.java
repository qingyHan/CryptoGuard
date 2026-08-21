package com.crypto.api.config;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/** 资金费率与基差历史管道配置。 */
@Data
@Validated
@Component
@ConfigurationProperties(prefix = "crypto.funding-history")
public class FundingRateProperties {

    /** 默认关闭；当前开发阶段只完成离线可验证链路。 */
    private boolean enabled = false;

    /** 采集周期。小时表会按 UTC 小时桶幂等写入，多次调度不会制造重复业务行。 */
    @Min(1)
    private long pollIntervalMs = 300_000L;

    @NotBlank
    private String sourceBaseUrl = "https://fapi.binance.com";
    @Min(100)
    private int timeoutMs = 5_000;
    @Min(1_000)
    private long maxObservationSkewMs = 600_000L;
    @NotBlank
    private String exchange = "binance";
    @NotEmpty
    private List<@NotBlank String> symbols =
            new ArrayList<>(List.of("BTC-USDT", "ETH-USDT", "BNB-USDT", "SOL-USDT"));

    public List<String> getSymbols() {
        return List.copyOf(symbols);
    }

    public void setSymbols(List<String> symbols) {
        this.symbols = symbols == null ? new ArrayList<>() : new ArrayList<>(symbols);
    }

    /** 当前数据源标的采用的结算间隔；用于计算不复利的简单年化费率。 */
    @Min(1)
    @Max(24)
    private int fundingIntervalHours = 8;

    /** 小数费率，0.0005 表示单个配置结算周期 0.05%。 */
    @DecimalMin("0")
    private BigDecimal fundingWarningRate = new BigDecimal("0.0005");
    @DecimalMin("0")
    private BigDecimal fundingCriticalRate = new BigDecimal("0.0010");
    @DecimalMin("0")
    private BigDecimal signFlipMinAbsRate = new BigDecimal("0.0001");

    /** 小数比例，0.005 表示 0.5% 基差。 */
    @DecimalMin("0")
    private BigDecimal basisWarningRate = new BigDecimal("0.005");
    @DecimalMin("0")
    private BigDecimal basisCriticalRate = new BigDecimal("0.010");

    /** 告警严重阈值不得小于预警阈值，否则同一观测会产生反直觉等级。 */
    @AssertTrue(message = "资金费率和基差的严重阈值不得小于预警阈值")
    public boolean isThresholdOrderValid() {
        return fundingWarningRate != null
                && fundingCriticalRate != null
                && basisWarningRate != null
                && basisCriticalRate != null
                && fundingCriticalRate.compareTo(fundingWarningRate) >= 0
                && basisCriticalRate.compareTo(basisWarningRate) >= 0;
    }
}
