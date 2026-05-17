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
 *
 * <p>[L-X4] 当前无任何 Java 代码引用本类；融合行情链路使用
 * {@code MarketDataService.getFusedTicker(symbol)} 返回 {@code Map<String,Object>}。
 * 标记为 {@code @Deprecated(forRemoval = true)}，下个迭代如仍无引用即可删除。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Deprecated(since = "2026-05-17", forRemoval = true)
public class FusedTicker implements Serializable {

    private static final long serialVersionUID = 1L;

    private String stdSymbol;
    private BigDecimal fusedPrice;
    private Map<String, BigDecimal> sourcePrices;
    private Map<String, BigDecimal> sourceWeights;
    private BigDecimal confidence;
    private LocalDateTime timestamp;
}
