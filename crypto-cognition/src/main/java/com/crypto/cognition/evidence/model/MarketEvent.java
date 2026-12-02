package com.crypto.cognition.evidence.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Builder;
import lombok.Value;

import java.time.LocalDateTime;

/**
 * 触发证据图谱构建的预警/市场事件数据传输对象 (DTO)。
 * <p>
 * 它作为图谱构建的输入，包含了事件标识、事件类型、标的符号、发生时刻以及原始 JSON 载荷。
 * </p>
 */
@Value
@Builder
public class MarketEvent {

    /** 事件的唯一标识 ID */
    String eventId;

    /** 事件类型，例如 "ALERT", "SIGNAL", "ANOMALY" 等 */
    String eventType;

    /** 告警严重度；日报统计必须使用数据库事实，不能从消息文本猜测。 */
    String severity;

    /** 标的交易对，例如 "BTC_USDT" */
    String symbol;

    /** 事件发生/触发的 UTC 时刻 */
    LocalDateTime triggerTime;

    /** 事件携带的原始详细信息或消息描述 */
    String message;

    /** JSON 格式的元数据与详情载荷 */
    String payloadJson;

    /** 仅在 Java 进程内传递原告警归属与版本，不能由叙事请求提供或向 LLM 序列化。 */
    @JsonIgnore
    CaseReference caseReference;

    @JsonIgnore
    Long caseOwnerId;

    @JsonIgnore
    CaseReader caseReader;

    /**
     * 触发事件本身的来源等级。告警通常是规则/模型计算产物，不能仅因已写入数据库就视为交易所观测。
     * 未由调用方声明时保持 UNKNOWN，由证据图和叙事层按未知事实处理。
     */
    @Builder.Default
    DataProvenance provenance = DataProvenance.UNKNOWN;
}
