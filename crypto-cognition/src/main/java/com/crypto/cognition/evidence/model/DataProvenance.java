package com.crypto.cognition.evidence.model;

/**
 * 证据数据来源等级 —— 标注一个证据节点的数据是"观测到的"还是"合成/推导的"。
 * <p>
 * 引入它的动机：证据图里并非每个节点都来自真实观测。例如盘口深度快照（{@link NodeType#ORDERBOOK_SNAPSHOT}）
 * 当前由 {@code OrderbookSourceImpl} 围绕真实成交价用随机模型动态生成，并非真实挂单簿。
 * 如果不加区分地把它当作"观测证据"喂给因果叙事，会让基于盘口失衡/价差的推断显得有据可依，
 * 实际上却建立在合成数据上。该枚举让每个节点显式声明自身可信等级，叙事层据此给出免责说明，
 * 前端也可据此渲染"模拟数据"标记。
 * </p>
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
