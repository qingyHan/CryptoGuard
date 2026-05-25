package com.crypto.cognition.evidence.model;

/**
 * 证据图节点类型枚举。
 * <p>
 * 定义了 Evidence Graph 中所有可能的节点类型，
 * 每个节点代表一个可追溯的结构化数据点。
 * </p>
 *
 * @see EvidenceNode
 */
public enum NodeType {

    /** 触发事件：告警 / 信号 / 异常 / 套利信号 */
    MARKET_EVENT("市场事件"),

    /** K 线快照：触发时刻前后的多根 K 线 */
    KLINE_SNAPSHOT("K线快照"),

    /** 盘口快照：最近一次深度快照 */
    ORDERBOOK_SNAPSHOT("盘口快照"),

    /** 成交簇：触发时刻附近的密集成交 */
    TRADE_BURST("成交脉冲"),

    /** 链上事件：大额转账等链上异动 */
    ON_CHAIN_EVENT("链上事件"),

    /** 时间锚点：亚洲盘/美盘开盘、CPI 数据时点 */
    MACRO_CLOCK("宏观时钟"),

    /** 技术特征快照：RSI / MACD / regime / trust */
    FEATURE("技术特征"),

    /** 历史相似案例：从案例库召回的匹配记录 */
    CASE_HISTORY("历史案例"),

    /** 模型预测：当时的 ONNX 模型输出 */
    MODEL_PREDICTION("模型预测"),

    /** 价格异常：交叉源价格偏离等可疑事件 */
    PRICE_ANOMALY("价格异常");

    private final String description;

    NodeType(String description) {
        this.description = description;
    }

    /**
     * 获取该节点类型的中文描述。
     *
     * @return 中文描述
     */
    public String getDescription() {
        return description;
    }
}
