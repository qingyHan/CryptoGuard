package com.crypto.cognition.evidence.model;

import lombok.Builder;
import lombok.Value;

import java.time.LocalDateTime;

/**
 * 触发证据图谱构建的预警/市场事件数据传输对象 (DTO)。
 * <p>
 * 它作为图谱构建的输入，包含了事件标识、事件类型、标的符号、发生时刻以及原始 JSON 载荷。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Value
@Builder
public class MarketEvent {

    /** 事件的唯一标识 ID */
    String eventId;

    /** 事件类型，例如 "ALERT", "SIGNAL", "ANOMALY" 等 */
    String eventType;

    /** 标的交易对，例如 "BTC_USDT" */
    String symbol;

    /** 事件发生/触发的 UTC 时刻 */
    LocalDateTime triggerTime;

    /** 事件携带的原始详细信息或消息描述 */
    String message;

    /** JSON 格式的元数据与详情载荷 */
    String payloadJson;
}
