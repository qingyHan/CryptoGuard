package com.crypto.cognition.logging;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 风控决策反馈埋点上报 DTO 实体。
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FeedbackRequest {

    /** 预警记录 ID */
    private String alertId;

    /** 交易对 (如 BTC) */
    private String symbol;

    /** 预警触发时间 */
    private LocalDateTime alertTime;

    /** 用户查阅（追因抽屉打开）时间 */
    private LocalDateTime readTime;

    /** 用户做出决策时间 */
    private LocalDateTime decisionTime;

    /** 决策动作 (ACCEPT / REJECT / HOLD) */
    private String decisionAction;

    /** 用户批注反馈 */
    private String userFeedback;
}
