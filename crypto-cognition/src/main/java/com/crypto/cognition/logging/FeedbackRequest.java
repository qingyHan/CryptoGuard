package com.crypto.cognition.logging;

import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 风控决策反馈埋点上报 DTO 实体。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FeedbackRequest {

    /** 预警记录 ID 或业务 ID */
    @NotBlank
    @Size(max = 128)
    private String alertId;

    /** 兼容客户端字段，持久化时使用预警交易对。 */
    @Size(max = 64)
    private String symbol;

    /** 兼容客户端字段，持久化时使用预警触发时间。 */
    private LocalDateTime alertTime;

    /** 用户查阅（追因抽屉打开）时间 */
    @NotNull
    private LocalDateTime readTime;

    /** 兼容客户端字段，持久化时使用服务端接收时间。 */
    private LocalDateTime decisionTime;

    /** 决策动作 */
    @NotBlank
    @Size(max = 32)
    private String decisionAction;

    /** 用户批注反馈 */
    @Size(max = 4_000)
    private String userFeedback;
}
