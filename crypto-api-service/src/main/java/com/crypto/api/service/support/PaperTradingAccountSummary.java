package com.crypto.api.service.support;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * 模拟盘账户列表中的一行（FR-17）：只含列表需要的字段，不带引擎状态与成交明细。
 * 时间为 epoch 毫秒；库里没有的值为 null（JSON 中省略），不以当前时间或 0 顶替。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaperTradingAccountSummary {

    private String accountId;
    private String symbol;
    private String strategyType;
    /** RUNNING 或 STOPPED；已删除的账户不出现在列表中。 */
    private String status;
    private String feedMode;
    private String interval;
    private BigDecimal initialCash;
    private Double finalCapital;
    private Double totalReturn;
    private Integer totalTrades;
    private Long lastBarTimestamp;
    private String sourceBacktestRunId;
    private Long createdAt;
    private Long updatedAt;
}
