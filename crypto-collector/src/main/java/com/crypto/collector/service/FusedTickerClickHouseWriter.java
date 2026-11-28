package com.crypto.collector.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

public interface FusedTickerClickHouseWriter {

    void write(FusedTickerSnapshot snapshot);

    record FusedTickerSnapshot(
            String stdSymbol,
            BigDecimal fusedPrice,
            Map<String, BigDecimal> sourcePrices,
            Map<String, BigDecimal> sourceWeights,
            BigDecimal confidence,
            Instant timestamp
    ) {
        public FusedTickerSnapshot {
            sourcePrices = sourcePrices == null ? null : Map.copyOf(sourcePrices);
            sourceWeights = sourceWeights == null ? null : Map.copyOf(sourceWeights);
        }
    }
}
