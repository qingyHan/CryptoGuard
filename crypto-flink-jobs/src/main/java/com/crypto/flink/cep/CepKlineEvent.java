package com.crypto.flink.cep;

import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * CEP 状态专用的显式 Flink POJO。
 *
 * <p>时间统一存 epoch millis，避免把 {@link LocalDateTime} 以 generic/Kryo 形式写入
 * checkpoint；需要输出 late K 线或告警时再重建公共 {@link KlineData}。</p>
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public final class CepKlineEvent implements Serializable {

    private String symbol;
    private String interval;
    private long openTimeMs;
    private long closeTimeMs;
    private BigDecimal open;
    private BigDecimal high;
    private BigDecimal low;
    private BigDecimal close;
    private BigDecimal volume;
    private BigDecimal quoteVolume;
    private Integer trades;
    private long insertTimeMs;
    private BigDecimal previousVolume;

    public CepKlineEvent(KlineData kline, BigDecimal previousVolume) {
        if (kline == null || kline.getOpenTime() == null || kline.getCloseTime() == null) {
            throw new IllegalArgumentException("valid kline with open/close time is required");
        }
        this.symbol = kline.getSymbol();
        this.interval = kline.getInterval();
        this.openTimeMs = epochMillis(kline.getOpenTime());
        this.closeTimeMs = epochMillis(kline.getCloseTime());
        this.open = kline.getOpen();
        this.high = kline.getHigh();
        this.low = kline.getLow();
        this.close = kline.getClose();
        this.volume = kline.getVolume();
        this.quoteVolume = kline.getQuoteVolume();
        this.trades = kline.getTrades();
        this.insertTimeMs = kline.getInsertTime() == null ? -1L : epochMillis(kline.getInsertTime());
        this.previousVolume = previousVolume;
    }

    public CepKlineEvent withPreviousVolume(BigDecimal prior) {
        return new CepKlineEvent(
                symbol, interval, openTimeMs, closeTimeMs, open, high, low, close,
                volume, quoteVolume, trades, insertTimeMs, prior);
    }

    /** 保留 record 时代的读取契约，避免条件代码暴露 Lombok getter。 */
    public BigDecimal previousVolume() {
        return previousVolume;
    }

    public KlineData kline() {
        return KlineData.builder()
                .symbol(symbol)
                .interval(interval)
                .openTime(DateTimeUtil.timestampToUtcDateTime(openTimeMs))
                .closeTime(DateTimeUtil.timestampToUtcDateTime(closeTimeMs))
                .open(open)
                .high(high)
                .low(low)
                .close(close)
                .volume(volume)
                .quoteVolume(quoteVolume)
                .trades(trades)
                .insertTime(insertTimeMs < 0L ? null : DateTimeUtil.timestampToUtcDateTime(insertTimeMs))
                .build();
    }

    private static long epochMillis(LocalDateTime value) {
        return DateTimeUtil.utcDateTimeToInstant(value).toEpochMilli();
    }
}
