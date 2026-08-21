package com.crypto.api.service;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import com.crypto.api.repository.FeatureModelRepository;
import org.springframework.stereotype.Component;

import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * 仅用于候选模型离线影子比较的受控推断执行器。
 *
 * <p>该组件只读取特征快照和候选 ONNX 产物，且仅将聚合结果交给训练治理服务审计；
 * 不写模型信号、活动路由、预警或模拟盘。</p>
 */
@Component
public class ReadOnlyShadowComparisonExecutor {

    private static final String INPUT_NAME = "features";
    private static final String OUTPUT_NAME = "score";
    private static final long[] INPUT_SHAPE = {1L, 4L};

    private final BaselineWeightProvider baselineWeightProvider;

    public ReadOnlyShadowComparisonExecutor(BaselineWeightProvider baselineWeightProvider) {
        this.baselineWeightProvider = baselineWeightProvider;
    }

    public List<Map<String, Object>> loadFeatureSnapshots(FeatureModelRepository repository, List<String> symbols,
            java.time.LocalDateTime start, java.time.LocalDateTime end, String timeframe, int limit) {
        return repository.queryFeatureSnapshots(symbols, start, end, timeframe, limit);
    }

    public BaselineWeightProvider.BaselineIdentity baselineIdentity() {
        return baselineWeightProvider.identity();
    }

    public ShadowMetrics compare(Path candidateArtifact, List<Map<String, Object>> snapshots) {
        if (snapshots == null || snapshots.isEmpty()) {
            throw new IllegalStateException("shadow comparison has no feature snapshots");
        }
        try {
            byte[] modelBytes = Files.readAllBytes(candidateArtifact);
            OrtEnvironment environment = OrtEnvironment.getEnvironment();
            try (OrtSession.SessionOptions options = new OrtSession.SessionOptions();
                    OrtSession session = environment.createSession(modelBytes, options)) {
                validateModelContract(session);
                int valid = 0;
                int failed = 0;
                int different = 0;
                for (Map<String, Object> snapshot : snapshots) {
                    try {
                        SignalFeaturePreprocessor.FeatureVector features = SignalFeaturePreprocessor.fromRaw(
                                decimal(snapshot.get("rsi")), decimal(snapshot.get("macd")), decimal(snapshot.get("vol")),
                                text(snapshot.get("trend")));
                        double baselineScore = sigmoid(baselineWeightProvider.computeLogit(
                                features.normalizedRsi(), features.normalizedMacd(), features.normalizedVol(),
                                features.trendBias()));
                        float candidateScore = infer(session, environment, features.toFloatArray());
                        if (!Float.isFinite(candidateScore) || candidateScore < 0.0f || candidateScore > 1.0f) {
                            throw new IllegalStateException("candidate emitted an invalid score");
                        }
                        valid++;
                        if ((baselineScore >= 0.5d) != (candidateScore >= 0.5f)) {
                            different++;
                        }
                    } catch (RuntimeException ex) {
                        failed++;
                    }
                }
                if (valid == 0) {
                    throw new IllegalStateException("all shadow feature snapshots failed inference");
                }
                int total = valid + failed;
                return new ShadowMetrics(valid, (double) different / valid, (double) failed / total, total, failed);
            }
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("controlled shadow inference failed", ex);
        }
    }

    private void validateModelContract(OrtSession session) throws Exception {
        String schemaVersion = session.getMetadata().getCustomMetadata()
                .getOrDefault("featurePreprocessingVersion", "");
        if (!SignalFeaturePreprocessor.SCHEMA_VERSION.equals(schemaVersion)) {
            throw new IllegalStateException("candidate ONNX preprocessing contract does not match shadow evaluator");
        }
    }

    private float infer(OrtSession session, OrtEnvironment environment, float[] features) throws Exception {
        try (OnnxTensor input = OnnxTensor.createTensor(environment, FloatBuffer.wrap(features), INPUT_SHAPE);
                OrtSession.Result result = session.run(Map.of(INPUT_NAME, input))) {
            float[][] output = (float[][]) result.get(OUTPUT_NAME).orElseThrow().getValue();
            if (output.length != 1 || output[0].length != 1) {
                throw new IllegalStateException("candidate ONNX output shape is invalid");
            }
            return output[0][0];
        }
    }

    private static double decimal(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        return Double.parseDouble(String.valueOf(value));
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static double sigmoid(double value) {
        return 1.0d / (1.0d + Math.exp(-value));
    }

    public record ShadowMetrics(int coverageCount, double differenceRate, double failureRate,
            int sourceSnapshotCount, int failedSnapshotCount) {
    }
}
