package com.crypto.api.dto;

import com.crypto.api.serialization.ExactIntegerDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.util.Map;

/**
 * 回测参数 DTO
 * <p>
 * 用于策略回测的参数封装
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BacktestParams implements Serializable {

    private static final long serialVersionUID = 1L;

    public static final int BASIS_POINTS_PER_UNIT = 10_000;
    /** 卖出有效价必须为正；整数 bps 不能达到或超过 100%。 */
    public static final int MAX_SLIPPAGE_BPS = BASIS_POINTS_PER_UNIT - 1;

    /**
     * 交易对符号
     */
    @NotBlank(message = "交易对符号不能为空")
    private String symbol;

    /**
     * 开始时间(时间戳，毫秒)
     */
    @Positive(message = "开始时间必须为正整数")
    private long startTime;

    /**
     * 结束时间(时间戳，毫秒)
     */
    @Positive(message = "结束时间必须为正整数")
    private long endTime;

    /**
     * 初始资金
     */
    @jakarta.validation.constraints.NotNull(message = "初始资金不能为空")
    @DecimalMin(value = "0", inclusive = false, message = "初始资金必须大于0")
    private BigDecimal initialCash;

    /**
     * 策略类型: MACD, RSI, 等
     */
    @jakarta.validation.constraints.NotBlank(message = "策略类型不能为空")
    private String strategyType;

    /**
     * K线周期: 1m, 5m, 15m, 1h
     */
    private String interval;

    /**
     * 引擎模式: BAR / TICK
     */
    private String engineMode;

    /**
     * 数据来源: KLINE / TRADE
     */
    private String dataSource;

    /**
     * 策略参数(JSON格式)
     */
    private Map<String, Object> strategyParams;

    /**
     * 手续费率 (例如 0.001 = 0.1%)
     */
    @DecimalMin(value = "0", message = "手续费率不能为负数")
    @DecimalMax(value = "0.1", message = "手续费率不能超过10%")
    private BigDecimal feeRate;

    /**
     * 滑点 (bps, 1bp = 0.01%)
     */
    @Min(value = 0, message = "滑点不能为负数")
    @Max(value = MAX_SLIPPAGE_BPS, message = "滑点必须小于10000 bps")
    @JsonDeserialize(using = ExactIntegerDeserializer.class)
    private Integer slippageBps;

    /**
     * 仓位比例 (0-1)
     */
    @DecimalMin(value = "0", inclusive = false, message = "仓位比例必须大于0")
    @DecimalMax(value = "1", message = "仓位比例不能超过1")
    private BigDecimal positionSize;
}
