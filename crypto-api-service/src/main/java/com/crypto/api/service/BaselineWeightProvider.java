package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * 基线模型权重提供者 — 从 JSON 文件加载训练权重，替代硬编码。
 *
 * <p>加载 {@code models/baseline_weights.json}（由 Python 训练脚本生成），
 * 为 {@link RuleBasedSignalScheduler#computeBaselineScore} 提供数据驱动的权重。</p>
 *
 * <p>资源缺失、哈希不匹配或元数据不兼容时启动失败关闭；不会回退到未受治理的默认身份。</p>
 *
 * @author Qingyang Han
 * @since 2.1.0
 */
@Slf4j
@Component
public class BaselineWeightProvider {

    private static final String WEIGHTS_PATH = "models/baseline_weights.json";

    // Fallback weights used only when the trained resource is unavailable.
    private static final double DEFAULT_RSI = 0.6;
    private static final double DEFAULT_MACD = 0.9;
    private static final double DEFAULT_VOL = -0.3;
    private static final double DEFAULT_TREND = 1.0;
    private static final double DEFAULT_BIAS = 0.0;

    private final ModelProperties modelProperties;

    private volatile double wRsi = DEFAULT_RSI;
    private volatile double wMacd = DEFAULT_MACD;
    private volatile double wVol = DEFAULT_VOL;
    private volatile double wTrend = DEFAULT_TREND;
    private volatile double bias = DEFAULT_BIAS;
    private volatile String version = "v1-hardcoded";
    private volatile String featurePreprocessingVersion = SignalFeaturePreprocessor.SCHEMA_VERSION;
    private volatile String artifactSha256 = "";
    private volatile boolean verified;

    public BaselineWeightProvider() {
        this(new ModelProperties());
    }

    @Autowired
    public BaselineWeightProvider(ModelProperties modelProperties) {
        this.modelProperties = modelProperties;
    }

    @PostConstruct
    public void init() {
        ClassPathResource resource = new ClassPathResource(WEIGHTS_PATH);
        if (!resource.exists()) {
            throw new IllegalStateException("packaged baseline artifact is unavailable: " + WEIGHTS_PATH);
        }
        try (InputStream is = resource.getInputStream()) {
            byte[] bytes = is.readAllBytes();
            String actualSha256 = HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            String expectedSha256 = modelProperties.getBaselineArtifactSha256();
            if (expectedSha256 == null || !actualSha256.equalsIgnoreCase(expectedSha256.trim())) {
                throw new IllegalStateException(
                        "baseline artifact sha256 mismatch: expected=" + expectedSha256 + ", actual=" + actualSha256);
            }
            ObjectMapper mapper = new ObjectMapper();
            JsonNode root = mapper.readTree(bytes);
            if (!applyWeights(root)) {
                throw new IllegalStateException("packaged baseline artifact metadata is incompatible");
            }
            artifactSha256 = actualSha256;
            verified = true;

            log.info("加载并验证训练权重 {} (featurePreprocessing={}): rsi={}, macd={}, vol={}, trend={}, bias={}",
                    version, featurePreprocessingVersion, wRsi, wMacd, wVol, wTrend, bias);
        } catch (IllegalStateException ex) {
            verified = false;
            throw ex;
        } catch (Exception ex) {
            verified = false;
            throw new IllegalStateException("packaged baseline artifact could not be verified", ex);
        }
    }

    boolean applyWeights(JsonNode root) {
        String artifactFeaturePreprocessingVersion = root.path("featurePreprocessingVersion").asText("");
        if (!SignalFeaturePreprocessor.SCHEMA_VERSION.equals(artifactFeaturePreprocessingVersion)) {
            log.warn("权重文件 featurePreprocessingVersion 不匹配: expected={}, actual={}, 使用默认权重",
                    SignalFeaturePreprocessor.SCHEMA_VERSION,
                    artifactFeaturePreprocessingVersion.isBlank() ? "<missing>" : artifactFeaturePreprocessingVersion);
            return false;
        }

        JsonNode lw = root.path("linearWeights");
        if (!lw.isMissingNode()) {
            wRsi = lw.path("normalizedRsi").asDouble(DEFAULT_RSI);
            wMacd = lw.path("normalizedMacd").asDouble(DEFAULT_MACD);
            wVol = lw.path("normalizedVol").asDouble(DEFAULT_VOL);
            wTrend = lw.path("trendBias").asDouble(DEFAULT_TREND);
        }
        bias = root.path("bias").asDouble(DEFAULT_BIAS);
        version = root.path("version").asText("v1-hardcoded");
        featurePreprocessingVersion = artifactFeaturePreprocessingVersion;
        return true;
    }

    /** 计算加权 logit 分数。 */
    public double computeLogit(double normalizedRsi, double normalizedMacd,
                                double normalizedVol, double trendBias) {
        return wMacd * normalizedMacd
                + wRsi * normalizedRsi
                + wVol * normalizedVol
                + wTrend * trendBias
                + bias;
    }

    public double getWeightRsi()   { return wRsi; }
    public double getWeightMacd()  { return wMacd; }
    public double getWeightVol()   { return wVol; }
    public double getWeightTrend() { return wTrend; }
    public double getBias()        { return bias; }
    public String getVersion()     { return version; }
    public String getFeaturePreprocessingVersion() { return featurePreprocessingVersion; }

    public BaselineIdentity identity() {
        return new BaselineIdentity(modelProperties.getBaselineModelName(), modelProperties.getBaselineModelVersion(),
                modelProperties.getBaselineArtifactUri(), artifactSha256, featurePreprocessingVersion, version, verified);
    }

    public record BaselineIdentity(String modelName, String modelVersion, String artifactUri, String artifactSha256,
            String featurePreprocessingVersion, String weightsVersion, boolean verified) {
    }
}
