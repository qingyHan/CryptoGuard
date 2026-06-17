package com.crypto.flink.function;

import com.crypto.common.entity.KlineData;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class PriceChangeWindow implements Serializable {

    private static final long serialVersionUID = 1L;

    private String symbol;
    private KlineData firstKline;
    private KlineData lastKline;
    private double realizedVolatilityPct;
}
