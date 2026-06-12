package com.crypto.common.entity;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;

/**
 * 盘口单档（价格 + 挂单量）。
 *
 * @author Qingyang Han
 * @since 2.2.0
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class OrderBookLevel implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 档位价格 */
    private BigDecimal price;

    /** 该价位挂单量 */
    private BigDecimal quantity;

    /** 名义金额 = price × quantity（便于下游算 depth@x% 流动性，反序列化时可为空） */
    public BigDecimal notional() {
        if (price == null || quantity == null) {
            return BigDecimal.ZERO;
        }
        return price.multiply(quantity);
    }
}
