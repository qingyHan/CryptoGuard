package com.crypto.cognition.evidence.source;

import com.crypto.cognition.evidence.model.MarketEvent;

import java.util.Map;

/**
 * 机器学习模型预测信号的 SPI 接口。
 * <p>
 * 用于在事件发生时刻查询当时决策模型、ONNX 模型或套利规则输出的预测评分及方向建议。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
public interface ModelPredictionSource {

    /**
     * 获取最邻近指定事件触发时刻的模型预测信号详情。
     *
     * @param trigger 触发事件
     * @return 包含模型预测分值、方向、版本的 Map 结构，若无数据则返回空 Map
     */
    Map<String, Object> predictionAt(MarketEvent trigger);
}
