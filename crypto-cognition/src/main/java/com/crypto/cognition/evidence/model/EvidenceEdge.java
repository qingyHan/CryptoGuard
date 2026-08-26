package com.crypto.cognition.evidence.model;

import com.crypto.common.utils.DateTimeUtil;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 证据图边实体。
 * <p>
 * 代表 Evidence Graph 中两个节点之间的因果或时序关系，
 * 包含关系类型和强度权重。
 * </p>
 *
 * @see EvidenceGraph
 * @see EdgeType
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EvidenceEdge {

    /** 所属证据图的唯一标识 */
    private String graphId;

    /** 源节点标识 */
    private String srcNodeId;

    /** 目标节点标识 */
    private String dstNodeId;

    /** 边类型（因果/共现/类比等） */
    private EdgeType edgeType;

    /** 关系强度权重，取值 [0, 1] */
    private float weight;

    /** 创建时间 */
    @Builder.Default
    private LocalDateTime createdAt = DateTimeUtil.nowUtc();
}
