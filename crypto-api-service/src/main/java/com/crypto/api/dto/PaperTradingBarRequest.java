package com.crypto.api.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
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
public class PaperTradingBarRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    @NotNull(message = "时间戳不能为空")
    @Positive(message = "时间戳必须为正整数")
    private Long timestamp;

    /** 必填且为正（N-07：曾经缺省或为 0 时引擎除零得 500，负价被接受）。 */
    @NotNull(message = "开盘价不能为空")
    @jakarta.validation.constraints.Positive(message = "开盘价必须大于 0")
    private BigDecimal open;

    @NotNull(message = "收盘价不能为空")
    @jakarta.validation.constraints.Positive(message = "收盘价必须大于 0")
    private BigDecimal close;

    private String signal;

    private String signalLabel;

    private String feedMode;

    private String interval;

    private String signalSource;

    private String dataSource;

    private Long dataFreshnessMs;
}
