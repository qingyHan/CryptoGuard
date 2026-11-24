package com.crypto.flink.function;

import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * K线累加器
 * 用于聚合交易数据生成K线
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

    /**
     * 记录第一笔和最后一笔交易的事件时间，用于处理乱序数据
     */
    Long firstTradeTime;
    Long lastTradeTime;
    String firstTradeOrderKey;
    String lastTradeOrderKey;

    /**
     * 窗口内已计入的成交 eventId。上游 EXACTLY_ONCE 事务回滚重放时，read_uncommitted 的下游会
     * 再次收到同一笔成交；按 eventId 去重保证成交量、成交额与笔数只计一次（C-01）。
     */
    java.util.Set<String> countedEventIds = new java.util.HashSet<>();
}
