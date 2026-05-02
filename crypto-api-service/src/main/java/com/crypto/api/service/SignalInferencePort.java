package com.crypto.api.service;

/**
 * 信号推理端口（Hexagonal Architecture 中的次要端口）
 *
 * <p>定义了从特征向量推断价格信号概率的统一契约。
 * 实现类可以是基于 ONNX Runtime 的 {@link OnnxInferenceService}，
 * 也可以是用于测试的桩实现（Stub）。
 *
 * <h3>特征向量约定（{@link SignalFeaturePreprocessor#SCHEMA_VERSION}）</h3>
 * <pre>
 *   index 0 - normalized RSI : sigmoid((rsi - 50) / 20)              in [0, 1]
 *   index 1 - normalized MACD: tanh(macd / 0.005)                    in [-1, 1]
 *   index 2 - normalized Vol : 1 - 1 / (1 + max(vol, 0) / 0.02)      in [0, 1]
 *   index 3 - trend bias     : bullish=+0.5 / bearish=-0.5 / else 0
 * </pre>
 *
 * @author Qingyang Han
 * @since 2.1.0
 */
public interface SignalInferencePort {

    /**
     * 对给定特征向量执行推断，返回单一概率分数。
     *
     * @param features 长度为 4 的浮点特征向量（顺序见类注释）
     * @return [0, 1] 概率分数，越高表示看涨信号越强
     * @throws InferenceException 若模型文件未加载或推断执行失败
     */
    float infer(float[] features) throws InferenceException;

    /**
     * 推断服务是否已就绪（模型已加载且 ONNX 环境可用）。
     * 返回 {@code false} 时调用方应回退到规则评分。
     */
    boolean isReady();

    /** 推断过程中的受检异常（作为运行时语义异常暴露）。*/
    class InferenceException extends RuntimeException {
        public InferenceException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
