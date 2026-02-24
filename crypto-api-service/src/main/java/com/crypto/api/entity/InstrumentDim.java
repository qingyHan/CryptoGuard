package com.crypto.api.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 交易所符号映射实体（instrument_dim）
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("instrument_dim")
public class InstrumentDim implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("exchange")
    private String exchange;

    @TableField("source_symbol")
    private String sourceSymbol;

    @TableField("std_symbol")
    private String stdSymbol;

    @TableField("base_currency")
    private String baseCurrency;

    @TableField("quote_currency")
    private String quoteCurrency;

    @TableField("status")
    private Integer status;

    @TableField("created_at")
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;
}
