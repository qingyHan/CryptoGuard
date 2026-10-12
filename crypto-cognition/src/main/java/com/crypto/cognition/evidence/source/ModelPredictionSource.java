package com.crypto.cognition.evidence.source;

import com.crypto.cognition.evidence.model.MarketEvent;

import java.util.Map;

/**
 * 机器学习模型预测信号的 SPI 接口。
 * <p>
 * 用于在事件发生时刻查询当时决策模型、线性模型或套利规则输出的预测评分及方向建议。
 * </p>
 */
public interface ModelPredictionSource {

    /**
     * 获取最邻近指定事件触发时刻的模型预测信号详情。
     *
     * @param trigger 触发事件
     * @return 使用 model_name/signal/score/score_semantics/ts 的事实载荷；ts 为 UTC 字符串，
     *         分数不是默认概率，未保存的语义为 UNKNOWN；无样本返回空 Map，查询故障向调用方传播
     */
    Map<String, Object> predictionAt(MarketEvent trigger);
}
