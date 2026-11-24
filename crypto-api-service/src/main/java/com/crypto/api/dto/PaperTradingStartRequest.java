package com.crypto.api.dto;

import com.crypto.api.serialization.ExactIntegerDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaperTradingStartRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    @NotBlank(message = "交易对符号不能为空")
    private String symbol;

    private String strategyType;

    private String interval;

    @jakarta.validation.constraints.NotNull(message = "初始资金不能为空")
    @DecimalMin(value = "0", inclusive = false, message = "初始资金必须大于0")
    private BigDecimal initialCash;

    @DecimalMin(value = "0", message = "手续费率不能为负数")
    @DecimalMax(value = "0.1", message = "手续费率不能超过10%")
    private BigDecimal feeRate;

    @Min(value = 0, message = "滑点不能为负数")
    @Max(value = BacktestParams.MAX_SLIPPAGE_BPS, message = "滑点必须小于10000 bps")
    @JsonDeserialize(using = ExactIntegerDeserializer.class)
    private Integer slippageBps;

    @DecimalMin(value = "0", inclusive = false, message = "仓位比例必须大于0")
    @DecimalMax(value = "1", message = "仓位比例不能超过1")
    private BigDecimal positionSize;
}
