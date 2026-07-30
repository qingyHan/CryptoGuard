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
    /** [F-K2] 模型 metadata 中预期的特征预处理版本，用于训练-推断契约校验。 */
    private static final String EXPECTED_SCHEMA_VERSION_KEY = "featurePreprocessingVersion";

    private volatile boolean ready = false;
    private volatile String loadedSchemaVersion = "";
    private volatile String loadedModelVersion = "";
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

            OrtSession candidateSession = ortEnv.createSession(modelBytes, opts);

            // [F-K2] 训练-推断契约校验：拒绝 schema 不匹配的产物，防止线上特征
            // 预处理与训练侧错位（例如训练用 v2 但 ONNX 元数据写成 v1）。
            String validationError = validateModelContract(candidateSession);
            if (validationError != null) {
                closeSessionSafely(candidateSession, "invalid model during initialization");
                log.error("ONNX model contract validation failed: {} — fallback to rule score.", validationError);
                ortEnv = null;
                return;
            }

            ortSession = candidateSession;
            ready = true;
            log.info("ONNX model loaded from {} (schema={}, modelVersion={}) — canary inference enabled.",
                    MODEL_PATH, loadedSchemaVersion, loadedModelVersion);
        } catch (Exception e) {
            log.warn("Failed to load ONNX model, falling back to rule score: {}", e.getMessage(), e);
        } finally {
            lifecycleLock.writeLock().unlock();
        }
    }

    /**
     * 在 ReentrantReadWriteLock 写锁的保护下安全热重载模型，防止并发推断崩溃。
     *
     * @param newModelPath 模型文件路径（支持 "classpath:..." 或绝对路径）
     */
    public void reloadModel(String newModelPath) {
        if (newModelPath == null || newModelPath.isBlank()) {
            throw new IllegalArgumentException("Model path cannot be empty");
        }
        log.info("Starting model hot-reload from path: {}", newModelPath);
        lifecycleLock.writeLock().lock();
        try {
            byte[] modelBytes;
            if (newModelPath.startsWith("classpath:")) {
                String resourcePath = newModelPath.substring("classpath:".length());
                ClassPathResource resource = new ClassPathResource(resourcePath);
                if (!resource.exists()) {
                    throw new IllegalArgumentException("Classpath resource not found: " + resourcePath);
                }
                try (InputStream is = resource.getInputStream()) {
                    modelBytes = is.readAllBytes();
                }
            } else {
                java.nio.file.Path path = java.nio.file.Paths.get(newModelPath);
                if (!java.nio.file.Files.exists(path)) {
                    // Try classpath as fallback
                    ClassPathResource resource = new ClassPathResource(newModelPath);
                    if (resource.exists()) {
                        try (InputStream is = resource.getInputStream()) {
                            modelBytes = is.readAllBytes();
                        }
                    } else {
                        throw new IllegalArgumentException("Model file not found on filesystem or classpath: " + newModelPath);
                    }
                } else {
                    modelBytes = java.nio.file.Files.readAllBytes(path);
                }
            }

            // 创建新的 session
            OrtEnvironment tempEnv = OrtEnvironment.getEnvironment();
            OrtSession.SessionOptions opts = new OrtSession.SessionOptions();
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT);

            OrtSession candidateSession = tempEnv.createSession(modelBytes, opts);

            // 契约校验
            String validationError = validateModelContract(candidateSession);
            if (validationError != null) {
                closeSessionSafely(candidateSession, "invalid model during reload");
                throw new IllegalStateException("Model contract validation failed during reload: " + validationError);
            }

            // 销毁旧的 Session
            if (this.ortSession != null) {
                try {
                    this.ortSession.close();
                } catch (Exception e) {
                    log.warn("Error closing old ORT session during reload: {}", e.getMessage());
                }
            }

            this.ortSession = candidateSession;
            this.ortEnv = tempEnv;
            this.ready = true;
            log.info("Successfully hot-reloaded ONNX model from {} (schema={}, modelVersion={})",
                    newModelPath, loadedSchemaVersion, loadedModelVersion);
        } catch (java.io.IOException | ai.onnxruntime.OrtException | RuntimeException e) {
            log.error("Failed to hot-reload ONNX model from {}: {}", newModelPath, e.getMessage(), e);
            throw new RuntimeException("Model hot-reload failed", e);
        } finally {
            lifecycleLock.writeLock().unlock();
        }
    }

    /**
     * [F-K2] 校验 ONNX 模型元数据中的契约字段是否与运行时一致。
     *
     * <p>当前严格校验:
     * <ul>
     *   <li>{@code featurePreprocessingVersion} 必须等于 {@link SignalFeaturePreprocessor#SCHEMA_VERSION}</li>
     * </ul>
     * 输入/输出 shape 不在此校验（依赖 ONNX runtime 推断时报错），但记录到日志。
     *
     * @return 错误描述；通过返回 {@code null}
     */
    String validateModelContract(OrtSession session) {
        String schemaVersion = "";
        String modelVersion = "";
        try {
            Map<String, String> metadata = session.getMetadata().getCustomMetadata();
            if (metadata != null) {
                schemaVersion = metadata.getOrDefault(EXPECTED_SCHEMA_VERSION_KEY, "");
                modelVersion = metadata.getOrDefault("modelVersion", "");
            }
        } catch (Exception e) {
            // 元数据读取失败不阻塞，仅记录
            log.debug("Failed to read ONNX custom metadata: {}", e.getMessage());
        }
        loadedSchemaVersion = schemaVersion;
        loadedModelVersion = modelVersion;

        if (schemaVersion == null || schemaVersion.isBlank()) {
            // 缺失 metadata 时降级为 WARN（兼容旧 bootstrap 模型，不阻断启动）
            log.warn("ONNX model missing '{}' metadata; loading anyway. " +
                    "Future training artifacts must populate this field.",
                    EXPECTED_SCHEMA_VERSION_KEY);
            return null;
        }
        if (!SignalFeaturePreprocessor.SCHEMA_VERSION.equals(schemaVersion)) {
            return String.format(
                    "expected %s=%s, actual=%s",
                    EXPECTED_SCHEMA_VERSION_KEY,
                    SignalFeaturePreprocessor.SCHEMA_VERSION,
                    schemaVersion);
        }
        return null;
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

    private void closeSessionSafely(OrtSession session, String context) {
        try {
            session.close();
        } catch (Exception closeError) {
            log.warn("Error closing ORT session ({}): {}", context, closeError.getMessage());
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

    /**
     * [F-K2] 暴露已加载模型的契约信息，供 ReleaseGate / 监控接口审计。
     *
     * @return featurePreprocessingVersion 元数据值；未加载或无元数据时返回空串
     */
    public String getLoadedSchemaVersion() {
        return loadedSchemaVersion == null ? "" : loadedSchemaVersion;
    }

    /**
     * [F-K2] 暴露已加载模型的版本号，供运维定位"线上跑的是哪个 ONNX 产物"。
     *
     * @return modelVersion 元数据值；未加载或无元数据时返回空串
     */
    public String getLoadedModelVersion() {
        return loadedModelVersion == null ? "" : loadedModelVersion;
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
