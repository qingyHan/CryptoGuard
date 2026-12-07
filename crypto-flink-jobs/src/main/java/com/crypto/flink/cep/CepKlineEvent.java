package com.crypto.flink.cep;

import com.crypto.common.entity.KlineData;
import com.crypto.common.cep.CepMetricObservation;
import com.crypto.common.cep.CepMetricSeries;
import com.crypto.common.utils.DateTimeUtil;
import lombok.AllArgsConstructor;
import lombok.AccessLevel;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.HashMap;

/**
 * CEP 状态专用的显式 Flink POJO。
 *
 * <p>时间统一存 epoch millis，避免把 {@link LocalDateTime} 以 generic/Kryo 形式写入
 * checkpoint；需要输出 late K 线或告警时再重建公共 {@link KlineData}。</p>
 */
@Data
@NoArgsConstructor
@AllArgsConstructor(access = AccessLevel.PRIVATE)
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
    private Long sourceVersion;
    private Map<Long, Long> sourceRevisions;
    private CepMetricObservation[] observations;

    public Map<Long, Long> getSourceRevisions() {
        return sourceRevisions == null ? null : new HashMap<>(sourceRevisions);
    }

    public void setSourceRevisions(Map<Long, Long> revisions) {
        this.sourceRevisions = revisions == null ? null : new HashMap<>(revisions);
    }

    public CepKlineEvent(KlineData kline) {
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
        this.sourceVersion = kline.getSourceVersion();
        this.sourceRevisions = kline.getSourceRevisions() == null ? null : new HashMap<>(kline.getSourceRevisions());
        this.observations = new CepMetricObservation[0];
    }

    public CepMetricSeries.Bar bar() {
        return new CepMetricSeries.Bar(openTimeMs, open, high, low, close, volume);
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
                .sourceVersion(sourceVersion)
                .sourceRevisions(sourceRevisions == null ? null : new HashMap<>(sourceRevisions))
                .build();
    }

    private static long epochMillis(LocalDateTime value) {
        return DateTimeUtil.utcDateTimeToInstant(value).toEpochMilli();
    }
}
