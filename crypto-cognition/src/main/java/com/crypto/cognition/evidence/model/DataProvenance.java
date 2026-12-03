package com.crypto.cognition.evidence.model;

/**
 * 证据节点的数据来源。可用性、数据质量和历史时点资格由各证据源独立判定。
 * 盘口证据来自 Redis 中的交易所深度快照。缺测或不满足资格时，证据源报告不可用。
 */
public enum DataProvenance {

    /** 来源未声明或无法可靠判断。未知数据不得被当作直接观测事实使用。 */
    UNKNOWN("未知"),

    /** 真实观测数据（来自交易所/链上/数仓的实际记录）。 */
    OBSERVED("观测"),

    /** 由模型/规则推导得到的数据（如特征快照、模型预测），有真实输入但经过加工。 */
    DERIVED("推导"),

    /** 合成/模拟数据（无真实底层记录，仅按模型生成），引用时必须显式免责。 */
    SYNTHETIC("模拟");

    private final String displayName;

    DataProvenance(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
