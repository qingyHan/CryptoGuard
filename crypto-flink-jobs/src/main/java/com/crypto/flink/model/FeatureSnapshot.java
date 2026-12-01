package com.crypto.flink.model;

import com.crypto.common.analytics.TechnicalFeatureSnapshot;
import lombok.AllArgsConstructor;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * ADS feature snapshot emitted by the streaming FeatureSnapshotJob.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class FeatureSnapshot implements Serializable {

    private static final long serialVersionUID = 1L;

    private String stdSymbol;
    private String timeframe;
    private LocalDateTime ts;
    private BigDecimal rsi;
    private BigDecimal macd;
    private BigDecimal vol;
    private BigDecimal macdRatio;
    private BigDecimal realizedVolatility20;
    private String trend;
    private String featureVersion;
    private LocalDateTime sourceWindowStart;
    private LocalDateTime sourceWindowEnd;
    private int lookbackBars;
    private String featureSetHash;
    private LocalDateTime closedAt;
    private LocalDateTime availableAt;
    private String featureSpecDigest;
    private List<Long> sourceRevisions;

    public List<Long> getSourceRevisions() {
        return sourceRevisions == null ? null : new ArrayList<>(sourceRevisions);
    }

    public void setSourceRevisions(List<Long> revisions) {
        this.sourceRevisions = revisions == null ? null : new ArrayList<>(revisions);
    }

    public static class FeatureSnapshotBuilder {
        public FeatureSnapshotBuilder sourceRevisions(List<Long> revisions) {
            this.sourceRevisions = revisions == null ? null : new ArrayList<>(revisions);
            return this;
        }
    }

    /** 可变 POJO 仅用于 Flink 传输；计算使用公共不可变合同。 */
    public static FeatureSnapshot from(TechnicalFeatureSnapshot snapshot) {
        return FeatureSnapshot.builder().stdSymbol(snapshot.stdSymbol()).timeframe(snapshot.timeframe())
                .ts(snapshot.ts()).rsi(snapshot.rsi()).macd(snapshot.macd()).vol(snapshot.vol())
                .macdRatio(snapshot.macdRatio()).realizedVolatility20(snapshot.realizedVolatility20())
                .trend(snapshot.trend().name()).featureVersion(snapshot.featureVersion())
                .sourceWindowStart(snapshot.sourceWindowStart()).sourceWindowEnd(snapshot.sourceWindowEnd())
                .lookbackBars(snapshot.lookbackBars()).featureSetHash(snapshot.featureSetHash())
                .closedAt(snapshot.closedAt()).availableAt(snapshot.availableAt()).featureSpecDigest(snapshot.featureSpecDigest())
                .sourceRevisions(new ArrayList<>(snapshot.sourceRevisions())).build();
    }

    public TechnicalFeatureSnapshot measured() {
        return new TechnicalFeatureSnapshot(stdSymbol, timeframe, ts, rsi, macd, vol,
                trend == null ? null : TechnicalFeatureSnapshot.Trend.valueOf(trend), featureVersion,
                sourceWindowStart, sourceWindowEnd, lookbackBars, featureSetHash, macdRatio,
                realizedVolatility20, closedAt, availableAt, featureSpecDigest, sourceRevisions);
    }
}
