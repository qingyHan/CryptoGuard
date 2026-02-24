package com.crypto.common.entity.v2;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * 融合行情 v2
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FusedTicker implements Serializable {

    private static final long serialVersionUID = 1L;

    private String stdSymbol;
    private BigDecimal fusedPrice;
    private Map<String, BigDecimal> sourcePrices;
    private Map<String, BigDecimal> sourceWeights;
    private BigDecimal confidence;
    private LocalDateTime timestamp;
}
