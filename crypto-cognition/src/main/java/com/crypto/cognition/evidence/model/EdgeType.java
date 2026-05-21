package com.crypto.cognition.evidence.model;

/**
 * 证据图边类型枚举。
 * <p>
 * 定义了 Evidence Graph 中节点间所有可能的关系类型，
 * 用于构建因果链和时序关联。
 * </p>
 *
 * @see EvidenceEdge
 */
public enum EdgeType {

    /** 强因果关系：A 触发了 B */
    TRIGGERED_BY("触发"),

    /** 时间共现关系：A 与 B 在同一时间窗口内发生 */
    CO_OCCURRED_WITH("共现"),

    /** 类比关系：A 与历史案例 B 相似 */
    SIMILAR_TO("相似"),

    /** 衍生关系：B 由 A 计算/派生得出 */
    DERIVED_FROM("衍生"),

    /** 时序前驱关系：A 发生在 B 之前 */
    PRECEDES("前驱"),

    /** 时序后继关系：A 发生在 B 之后 */
    FOLLOWS("后继");

    private final String description;

    EdgeType(String description) {
        this.description = description;
    }

    /**
     * 获取该边类型的中文描述。
     *
     * @return 中文描述
     */
    public String getDescription() {
        return description;
    }
}
