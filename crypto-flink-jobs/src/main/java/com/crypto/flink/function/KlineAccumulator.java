package com.crypto.flink.function;

import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * K线累加器
 * 用于聚合交易数据生成K线
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */
@Data
public class KlineAccumulator implements Serializable {

    private static final long serialVersionUID = 1L;

    String symbol;
    LocalDateTime openTime;
    LocalDateTime closeTime;
    BigDecimal open;
    BigDecimal high;
    BigDecimal low;
    BigDecimal close;
    BigDecimal volume = BigDecimal.ZERO;
    BigDecimal quoteVolume = BigDecimal.ZERO;
    int trades = 0;
}
