package com.crypto.api.service;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.nio.FloatBuffer;
import java.util.Map;

/**
 * ONNX Runtime 推断服务（Canary 模型）
 *
 * <p>直接使用 ONNX Runtime Java API 加载和执行模型推断。
 * 运行时若 {@code models/signal_model.onnx} 文件存在，
 * 则自动激活推断；否则 {@link #isReady()} 返回 {@code false}，
 * 调用方（{@link RuleBasedSignalScheduler}）回退到规则评分。</p>
 *
 * <h3>模型规格</h3>
 * <pre>
 *   Input  : "features"  — shape [1, 4]  dtype float32
 *   Output : "score"     — shape [1, 1]  dtype float32  (sigmoid 概率)
 * </pre>
 *
 * @author Qingyang Han
 * @since 2.1.0
 */
@Slf4j
@Service
public class OnnxInferenceService implements SignalInferencePort {

    private static final String MODEL_PATH  = "models/signal_model.onnx";
    private static final String INPUT_NAME  = "features";
    private static final String OUTPUT_NAME = "score";
    private static final long[] INPUT_SHAPE = {1L, 4L};

    private volatile boolean ready = false;
    private OrtEnvironment ortEnv;
    private OrtSession ortSession;

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    @PostConstruct
    public void init() {
        ClassPathResource resource = new ClassPathResource(MODEL_PATH);
        if (!resource.exists()) {
            log.info("ONNX model not found at classpath:{} — inference will fall back to rule score.", MODEL_PATH);
            return;
        }

        try (InputStream is = resource.getInputStream()) {
            byte[] modelBytes = is.readAllBytes();

            ortEnv = OrtEnvironment.getEnvironment();
            OrtSession.SessionOptions opts = new OrtSession.SessionOptions();
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT);

            ortSession = ortEnv.createSession(modelBytes, opts);
            ready = true;
            log.info("ONNX model loaded from {} — canary inference enabled.", MODEL_PATH);
        } catch (Exception e) {
            log.warn("Failed to load ONNX model, falling back to rule score: {}", e.getMessage(), e);
        }
    }

    @PreDestroy
    public void shutdown() {
        try {
            if (ortSession != null) {
                ortSession.close();
            }
        } catch (Exception e) {
            log.warn("Error closing ORT session: {}", e.getMessage());
        }
        ready = false;
        ortSession = null;
        ortEnv = null;
        log.info("ONNX inference service shut down.");
    }

    // ── SignalInferencePort ───────────────────────────────────────────────────

    @Override
    public float infer(float[] features) throws InferenceException {
        if (!ready) {
            throw new InferenceException("ONNX session not ready", null);
        }
        if (features == null || features.length != 4) {
            throw new InferenceException("Feature vector must have exactly 4 elements", null);
        }
        try {
            return invokeOnnxInference(features);
        } catch (InferenceException ie) {
            throw ie;
        } catch (Exception e) {
            throw new InferenceException("ONNX inference failed: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean isReady() {
        return ready;
    }

    // ── Direct ONNX Runtime API ───────────────────────────────────────────────

    private float invokeOnnxInference(float[] features) throws Exception {
        try (OnnxTensor inputTensor = OnnxTensor.createTensor(
                ortEnv, FloatBuffer.wrap(features), INPUT_SHAPE)) {

            try (OrtSession.Result result = ortSession.run(Map.of(INPUT_NAME, inputTensor))) {
                float[][] output = (float[][]) result.get(OUTPUT_NAME).get().getValue();
                return output[0][0];
            }
        }
    }
}
