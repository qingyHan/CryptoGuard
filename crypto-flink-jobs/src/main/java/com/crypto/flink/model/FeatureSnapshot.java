package com.crypto.flink.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * ADS feature snapshot emitted by the streaming FeatureSnapshotJob.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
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
}
