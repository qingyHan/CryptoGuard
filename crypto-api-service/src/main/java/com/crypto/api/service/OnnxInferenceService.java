package com.crypto.api.service;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.FloatBuffer;
import java.util.Map;

/**
 * ONNX Runtime 推断服务（Canary 模型）
 *
 * <p>通过反射加载 {@code ai.onnxruntime.*} 类，因此编译时不依赖 onnxruntime JAR。
 * 运行时若 classpath 上存在 onnxruntime JAR 且 {@code models/signal_model.onnx} 文件存在，
 * 则自动激活推断；否则 {@link #isReady()} 返回 {@code false}，
 * 调用方（{@link RuleBasedSignalScheduler}）回退到规则评分。</p>
 *
 * <h3>模型规格</h3>
 * <pre>
 *   Input  : "features"  — shape [1, 4]  dtype float32
 *   Output : "score"     — shape [1, 1]  dtype float32  (sigmoid 概率)
 * </pre>
 *
 * <h3>部署激活方式</h3>
 * <ol>
 *   <li>将 {@code onnxruntime-1.17.3.jar} 放入应用 classpath（如 lib/ 目录或 Maven provided scope 改 compile）</li>
 *   <li>将训练好的 {@code signal_model.onnx} 放入 {@code src/main/resources/models/}</li>
 *   <li>重启服务，日志将打印 "ONNX model loaded" 确认激活</li>
 * </ol>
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

    /** 反射持有的 OrtEnvironment 实例 */
    private Object ortEnv;
    /** 反射持有的 OrtSession 实例 */
    private Object ortSession;

    // 缓存的反射 Method 引用
    private Method createTensorMethod;
    private Method sessionRunMethod;
    private Method tensorCloseMethod;
    private Method resultGetMethod;
    private Method resultCloseMethod;
    private Method optionalGetValueMethod;

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    @PostConstruct
    public void init() {
        // 1. 检测 ONNX Runtime 类是否在 classpath 上
        try {
            Class.forName("ai.onnxruntime.OrtEnvironment");
        } catch (ClassNotFoundException e) {
            log.info("ONNX Runtime not on classpath — canary inference will use rule-based scoring.");
            return;
        }

        // 2. 检测模型文件是否存在
        ClassPathResource resource = new ClassPathResource(MODEL_PATH);
        if (!resource.exists()) {
            log.info("ONNX model not found at classpath:{} — inference will fall back to rule score.", MODEL_PATH);
            return;
        }

        // 3. 通过反射加载 ONNX Runtime 并创建 Session
        try (InputStream is = resource.getInputStream()) {
            byte[] modelBytes = is.readAllBytes();
            loadOnnxRuntime(modelBytes);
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
                ortSession.getClass().getMethod("close").invoke(ortSession);
            }
            // OrtEnvironment is shared, do not close it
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

    // ── Reflection-based ONNX loading ─────────────────────────────────────────

    private void loadOnnxRuntime(byte[] modelBytes) throws Exception {
        // OrtEnvironment.getEnvironment()
        Class<?> envClass = Class.forName("ai.onnxruntime.OrtEnvironment");
        Method getEnvMethod = envClass.getMethod("getEnvironment");
        ortEnv = getEnvMethod.invoke(null);

        // SessionOptions
        Class<?> sessionClass = Class.forName("ai.onnxruntime.OrtSession");
        Class<?> optionsClass = Class.forName("ai.onnxruntime.OrtSession$SessionOptions");
        Object opts = optionsClass.getDeclaredConstructor().newInstance();

        // opts.setOptimizationLevel(BASIC_OPT)
        try {
            Class<?> optLevelClass = Class.forName("ai.onnxruntime.OrtSession$SessionOptions$OptLevel");
            Object basicOpt = optLevelClass.getField("BASIC_OPT").get(null);
            optionsClass.getMethod("setOptimizationLevel", optLevelClass).invoke(opts, basicOpt);
        } catch (Exception e) {
            log.debug("Could not set optimization level: {}", e.getMessage());
        }

        // ortEnv.createSession(byte[], SessionOptions)
        Method createSession = envClass.getMethod("createSession", byte[].class, optionsClass);
        ortSession = createSession.invoke(ortEnv, modelBytes, opts);

        // Cache method references for inference
        Class<?> tensorClass = Class.forName("ai.onnxruntime.OnnxTensor");
        createTensorMethod = tensorClass.getMethod("createTensor", envClass, FloatBuffer.class, long[].class);
        sessionRunMethod = sessionClass.getMethod("run", Map.class);

        // OrtSession.Result methods
        Class<?> resultClass = Class.forName("ai.onnxruntime.OrtSession$Result");
        resultGetMethod = resultClass.getMethod("get", String.class);
        resultCloseMethod = resultClass.getMethod("close");

        // OnnxValue.getValue()
        Class<?> valueClass = Class.forName("ai.onnxruntime.OnnxValue");
        optionalGetValueMethod = valueClass.getMethod("getValue");
        tensorCloseMethod = tensorClass.getMethod("close");
    }

    private float invokeOnnxInference(float[] features) throws Exception {
        // OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(features), INPUT_SHAPE)
        Object inputTensor = createTensorMethod.invoke(null, ortEnv,
                FloatBuffer.wrap(features), INPUT_SHAPE);
        try {
            // session.run(Map.of(INPUT_NAME, inputTensor))
            Map<String, Object> inputs = Map.of(INPUT_NAME, inputTensor);
            Object result = sessionRunMethod.invoke(ortSession, inputs);
            try {
                // result.get(OUTPUT_NAME) → Optional
                Object optional = resultGetMethod.invoke(result, OUTPUT_NAME);
                // optional.get() → OnnxValue
                Method optGet = optional.getClass().getMethod("get");
                Object onnxValue = optGet.invoke(optional);
                // onnxValue.getValue() → float[][]
                Object value = optionalGetValueMethod.invoke(onnxValue);
                float[][] output = (float[][]) value;
                return output[0][0];
            } finally {
                resultCloseMethod.invoke(result);
            }
        } finally {
            tensorCloseMethod.invoke(inputTensor);
        }
    }
}
