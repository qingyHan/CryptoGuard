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
import java.util.concurrent.locks.ReentrantReadWriteLock;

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

    /**
     * 保护 ortSession 的生命周期与并发推理：
     * - read lock：并发 infer 调用持有，允许多线程并发但禁止与 shutdown 交错
     * - write lock：init / shutdown 持有，独占
     * OrtSession.run 本身在 ONNX Runtime 中是线程安全的，但 session/env 的
     * close 必须独占；用 RW 锁同时满足吞吐与生命周期安全。
     */
    private final ReentrantReadWriteLock lifecycleLock = new ReentrantReadWriteLock();

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    @PostConstruct
    public void init() {
        ClassPathResource resource = new ClassPathResource(MODEL_PATH);
        if (!resource.exists()) {
            log.info("ONNX model not found at classpath:{} — inference will fall back to rule score.", MODEL_PATH);
            return;
        }

        lifecycleLock.writeLock().lock();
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
        } finally {
            lifecycleLock.writeLock().unlock();
        }
    }

    @PreDestroy
    public void shutdown() {
        lifecycleLock.writeLock().lock();
        try {
            ready = false;
            if (ortSession != null) {
                try {
                    ortSession.close();
                } catch (Exception e) {
                    log.warn("Error closing ORT session: {}", e.getMessage());
                }
            }
            ortSession = null;
            // OrtEnvironment 是 ONNX Runtime 的全局单例，不应在此关闭；
            // 仅释放本服务的引用，避免误关导致其他组件不可用。
            ortEnv = null;
            log.info("ONNX inference service shut down.");
        } finally {
            lifecycleLock.writeLock().unlock();
        }
    }

    // ── SignalInferencePort ───────────────────────────────────────────────────

    @Override
    public float infer(float[] features) throws InferenceException {
        if (features == null || features.length != 4) {
            throw new InferenceException("Feature vector must have exactly 4 elements", null);
        }
        // 用 read lock 保护整个调用，避免与 shutdown 交错触发 NPE / use-after-close。
        // OrtSession.run 自身线程安全，read lock 允许多线程并发推理。
        lifecycleLock.readLock().lock();
        try {
            if (!ready || ortSession == null || ortEnv == null) {
                throw new InferenceException("ONNX session not ready", null);
            }
            return invokeOnnxInference(features);
        } catch (InferenceException ie) {
            throw ie;
        } catch (Exception e) {
            throw new InferenceException("ONNX inference failed: " + e.getMessage(), e);
        } finally {
            lifecycleLock.readLock().unlock();
        }
    }

    @Override
    public boolean isReady() {
        return ready;
    }

    // ── Direct ONNX Runtime API ───────────────────────────────────────────────

    private float invokeOnnxInference(float[] features) throws Exception {
        // 调用方已持有 lifecycleLock.readLock()，此处不再重复加锁。
        try (OnnxTensor inputTensor = OnnxTensor.createTensor(
                ortEnv, FloatBuffer.wrap(features), INPUT_SHAPE)) {

            try (OrtSession.Result result = ortSession.run(Map.of(INPUT_NAME, inputTensor))) {
                float[][] output = (float[][]) result.get(OUTPUT_NAME).get().getValue();
                return output[0][0];
            }
        }
    }
}
