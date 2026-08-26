package com.crypto.cognition.evidence.model;

import com.crypto.common.utils.DateTimeUtil;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 证据图节点实体。
 * <p>
 * 代表 Evidence Graph 中的一个可追溯数据点（如 K 线快照、盘口、成交簇、链上事件等）。
 * 每个节点携带 JSON 格式的结构化数据 payload，以及与触发事件的相关度评分。
 * </p>
 *
 * @see EvidenceGraph
 * @see NodeType
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EvidenceNode {

    /** 所属证据图的唯一标识 */
    private String graphId;

    /** 节点唯一标识（图内唯一） */
    private String nodeId;

    /** 节点类型 */
    private NodeType nodeType;

    /** 结构化数据载荷（JSON 格式） */
    private String payload;

    /** 与触发事件的相关度评分，取值 [0, 1]，越高越相关 */
    private float relevanceScore;

    /**
     * 数据来源等级：标注本节点是真实观测、推导还是合成数据。
     * 默认 {@link DataProvenance#OBSERVED}，合成数据源（如模拟盘口）需显式置为 SYNTHETIC，
     * 以便叙事层给出免责说明、前端渲染"模拟数据"标记。
     */
    @Builder.Default
    private DataProvenance provenance = DataProvenance.OBSERVED;

    /** 创建时间 */
    @Builder.Default
    private LocalDateTime createdAt = DateTimeUtil.nowUtc();
}
