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
 * 代表证据节点间已被证明的关系或共同参与调查的关联，
 * 关联本身不赋予节点事实资格。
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

    /** 来源实测关系分数，取值 [0, 1]；未测量为 null，不表示概率。 */
    private Float weight;

    /** 创建时间 */
    @Builder.Default
    private LocalDateTime createdAt = DateTimeUtil.nowUtc();
}
