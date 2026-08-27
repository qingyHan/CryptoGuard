package com.crypto.flink.function;

import com.crypto.common.entity.KlineData;
import lombok.Data;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 价格变化累加器
 */
@Data
public class PriceChangeAccumulator implements Serializable {

    private static final long serialVersionUID = 1L;

    String symbol;
    KlineData firstKline;
    KlineData lastKline;
    List<KlineData> klines = new ArrayList<>();
}
