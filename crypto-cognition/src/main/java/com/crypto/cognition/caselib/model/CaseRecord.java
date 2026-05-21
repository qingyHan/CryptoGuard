package com.crypto.cognition.caselib.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 案例库历史案例实体记录类 (CaseRecord)。
 * <p>
 * 对应 PostgreSQL 中 `cog_case_library` 表的实体映射，包含量化特征向量、回标标签数据以及关联的匹配相似度。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CaseRecord {

    /** 案例的唯一追踪标识 ID */
    private String caseId;

    /** 标的交易对，例如 "BTC_USDT" */
    private String symbol;

    /** 事件触发/发生的 UTC 时刻 */
    private LocalDateTime triggerTime;

    /** 事件类型，例如 "ALERT_VOLUME_BURST" */
    private String eventType;

    /** 事件消息描述 */
    private String message;

    /** 30 维高维特征向量 */
    private double[] featureVector;

    /** 后续 30 分钟的价格收益率 */
    private Double postReturn30m;

    /** 后续 2 小时的价格收益率 */
    private Double postReturn2h;

    /** 后续 30 分钟内的最大价格回撤比例 */
    private Double maxDrawdown30m;

    /** 后续 2 小时内的最大价格回撤比例 */
    private Double maxDrawdown2h;

    /** 回标与回填处理状态: PENDING / COMPLETED / FAILED */
    private String status;

    /** 异常/错误信息 */
    private String errorMessage;

    /** 记录创建时间 */
    private LocalDateTime createdAt;

    /** 记录更新时间 */
    private LocalDateTime updatedAt;

    /** 与检索向量的余弦相似度分值，取值范围 [0, 1]，仅在查询时填充 */
    private double similarity;
}
