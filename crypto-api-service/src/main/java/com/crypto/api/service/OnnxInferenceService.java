package com.crypto.api.service;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OnnxJavaType;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.TensorInfo;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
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
    private static final long[] OUTPUT_SHAPE = {1L, 1L};
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final String EXPECTED_SCHEMA_VERSION_KEY = "featurePreprocessingVersion";

    private volatile boolean ready = false;
    private volatile String loadedSchemaVersion = "";
    private volatile String loadedModelVersion = "";
    private volatile ModelVersionRegistry modelVersionRegistry;
    private volatile com.crypto.api.config.ModelProperties modelProperties =
            new com.crypto.api.config.ModelProperties();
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

    @Autowired(required = false)
    public void configureReloadPolicy(ModelVersionRegistry registry,
            com.crypto.api.config.ModelProperties properties) {
        this.modelVersionRegistry = registry;
        if (properties != null) {
            this.modelProperties = properties;
        }
    }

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
            ModelVersionRegistry registry = modelVersionRegistry;
            if (registry == null) {
                throw new IllegalStateException("physical model registry is required for hot reload");
            }
            ModelVersionRegistry.PhysicalModelRegistryEntry registered =
                    registry.requireActiveArtifact(newModelPath);
            byte[] modelBytes = readApprovedArtifact(newModelPath);
            String actualSha256 = HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(modelBytes));
            if (!actualSha256.equalsIgnoreCase(registered.artifactSha256())) {
                throw new IllegalStateException("model artifact SHA-256 does not match ACTIVE registry identity");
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
            if (!loadedModelVersion.equals(registered.modelVersion())) {
                closeSessionSafely(candidateSession, "registry version mismatch during reload");
                throw new IllegalStateException("ONNX modelVersion does not match ACTIVE registry entry");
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
        } catch (Exception e) {
            log.error("Failed to hot-reload ONNX model from {}: {}", newModelPath, e.getMessage(), e);
            throw new RuntimeException("Model hot-reload failed", e);
        } finally {
            lifecycleLock.writeLock().unlock();
        }
    }

    private byte[] readApprovedArtifact(String artifactUri) throws Exception {
        if (artifactUri.startsWith("classpath:")) {
            String resourcePath = artifactUri.substring("classpath:".length());
            if (!resourcePath.startsWith("models/") || resourcePath.contains("..")) {
                throw new IllegalArgumentException("classpath model must stay under models/");
            }
            ClassPathResource resource = new ClassPathResource(resourcePath);
            if (!resource.exists()) {
                throw new IllegalArgumentException("Classpath resource not found: " + resourcePath);
            }
            try (InputStream is = resource.getInputStream()) {
                return is.readAllBytes();
            }
        }

        Path artifact = Path.of(artifactUri).toAbsolutePath().normalize();
        Path configuredRoot = Path.of(modelProperties.getTraining().getArtifactRoot());
        if (!configuredRoot.isAbsolute()) {
            configuredRoot = Path.of(System.getProperty("user.dir", "."))
                    .toAbsolutePath().normalize().resolve(configuredRoot).normalize();
        }
        if (!artifact.startsWith(configuredRoot) || !Files.isRegularFile(artifact)) {
            throw new IllegalArgumentException(
                    "model artifact must be a regular file under configured artifact root");
        }
        return Files.readAllBytes(artifact);
    }

    /**
     * [F-K2] 校验 ONNX 模型元数据中的契约字段是否与运行时一致。
     *
     * <p>严格校验:
     * <ul>
     *   <li>{@code featurePreprocessingVersion} 必须等于 {@link SignalFeaturePreprocessor#SCHEMA_VERSION}</li>
     *   <li>modelVersion、featureNames 必须存在且与在线特征顺序一致</li>
     *   <li>输入/输出名称、shape、dtype 必须分别为 features/[batch,4]/float32 和 score/[batch,1]/float32</li>
     * </ul>
     *
     * @return 错误描述；通过返回 {@code null}
     */
    String validateModelContract(OrtSession session) {
        if (session == null) {
            return "ONNX session is null";
        }
        String schemaVersion = "";
        String modelVersion = "";
        String featureNamesJson = "";
        try {
            Map<String, String> metadata = session.getMetadata().getCustomMetadata();
            if (metadata != null) {
                schemaVersion = metadata.getOrDefault(EXPECTED_SCHEMA_VERSION_KEY, "");
                modelVersion = metadata.getOrDefault("modelVersion", "");
                featureNamesJson = metadata.getOrDefault("featureNames", "");
            }
        } catch (Exception e) {
            return "unable to read ONNX metadata: " + e.getClass().getSimpleName();
        }
        loadedSchemaVersion = schemaVersion;
        loadedModelVersion = modelVersion;

        if (schemaVersion == null || schemaVersion.isBlank()) {
            return "missing metadata: " + EXPECTED_SCHEMA_VERSION_KEY;
        }
        if (!SignalFeaturePreprocessor.SCHEMA_VERSION.equals(schemaVersion)) {
            return String.format(
                    "expected %s=%s, actual=%s",
                    EXPECTED_SCHEMA_VERSION_KEY,
                    SignalFeaturePreprocessor.SCHEMA_VERSION,
                    schemaVersion);
        }
        if (modelVersion == null || modelVersion.isBlank()) {
            return "missing metadata: modelVersion";
        }
        try {
            List<String> featureNames = OBJECT_MAPPER.readValue(
                    featureNamesJson, new TypeReference<List<String>>() {});
            if (!featureNames.equals(Arrays.asList(SignalFeaturePreprocessor.FEATURE_NAMES))) {
                return "featureNames mismatch: " + featureNames;
            }
        } catch (Exception e) {
            return "featureNames metadata is missing or invalid";
        }

        try {
            String inputError = validateTensor(session.getInputInfo(), INPUT_NAME, INPUT_SHAPE);
            if (inputError != null) {
                return "input contract invalid: " + inputError;
            }
            String outputError = validateTensor(session.getOutputInfo(), OUTPUT_NAME, OUTPUT_SHAPE);
            return outputError == null ? null : "output contract invalid: " + outputError;
        } catch (Exception e) {
            return "unable to read ONNX tensor contract: " + e.getClass().getSimpleName();
        }
    }

    private String validateTensor(Map<String, ai.onnxruntime.NodeInfo> nodes,
            String expectedName, long[] expectedShape) {
        if (nodes.size() != 1 || !nodes.containsKey(expectedName)) {
            return "expected single tensor named " + expectedName + ", actual=" + nodes.keySet();
        }
        if (!(nodes.get(expectedName).getInfo() instanceof TensorInfo tensorInfo)) {
            return expectedName + " is not a tensor";
        }
        if (tensorInfo.type != OnnxJavaType.FLOAT) {
            return expectedName + " dtype must be float32, actual=" + tensorInfo.type;
        }
        long[] actualShape = tensorInfo.getShape();
        if (actualShape.length != expectedShape.length
                || actualShape[actualShape.length - 1] != expectedShape[expectedShape.length - 1]
                || (actualShape[0] != -1L && actualShape[0] != expectedShape[0])) {
            return expectedName + " shape mismatch: " + Arrays.toString(actualShape);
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
        for (float feature : features) {
            if (!Float.isFinite(feature)) {
                throw new InferenceException("Feature vector contains a non-finite value", null);
            }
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
                float score = output[0][0];
                if (!Float.isFinite(score) || score < 0.0f || score > 1.0f) {
                    throw new InferenceException("ONNX output must be a finite probability", null);
                }
                return score;
            }
        }
    }
}
