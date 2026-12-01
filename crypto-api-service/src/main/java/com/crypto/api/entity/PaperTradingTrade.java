package com.crypto.api.entity;

import com.crypto.api.dto.Trade;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("paper_trading_trade")
public class PaperTradingTrade implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("account_id")
    private String accountId;

    @TableField("trade_index")
    private Integer tradeIndex;

    @TableField("timestamp_ms")
    private Long timestampMs;

    @TableField("type")
    private String type;

    @TableField("price")
    private BigDecimal price;

    @TableField("quantity")
    private BigDecimal quantity;

    @TableField("profit")
    private BigDecimal profit;

    @TableField("`signal`")
    private String signal;

    @TableField("calculation_mode")
    private Trade.CalculationMode calculationMode;

    @TableField("calculated_at_ms")
    private Long calculatedAt;

    @TableField("created_at")
    private LocalDateTime createdAt;
}
