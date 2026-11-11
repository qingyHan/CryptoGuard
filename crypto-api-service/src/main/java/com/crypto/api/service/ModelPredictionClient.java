package com.crypto.api.service;

import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Java 到 Python 学习模型推断契约的唯一适配器。
 *
 * <p>Java 只负责提供已验证的事实快照并核对返回身份；归一化、工件加载和线性计算
 * 均由 Python sidecar 完成。任何契约、工件或服务不可用都返回空结果，调用方不得
 * 将其转换成伪造分数。</p>
 */
@Component
@Slf4j
public class ModelPredictionClient {

    private static final String PATH = "/internal/models/predict";
    private static final DateTimeFormatter RFC3339 = DateTimeFormatter.ISO_INSTANT;
    private static final Duration MAX_RESPONSE_CLOCK_SKEW = Duration.ofMinutes(5);

    private final CognitionSidecarGateway gateway;

    public ModelPredictionClient(@Nullable CognitionSidecarGateway gateway) {
        this.gateway = gateway;
    }

    public Optional<Prediction> predict(String requestId, String artifactDigest, Snapshot snapshot) {
        if (gateway == null || !gateway.isEnabled() || !isDigest(artifactDigest)
                || requestId == null || requestId.isBlank() || !validSnapshot(snapshot)) {
            return Optional.empty();
        }
        Map<String, Object> sample = snapshotPayload(snapshot);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("requestId", requestId);
        body.put("artifactDigest", artifactDigest.toLowerCase(java.util.Locale.ROOT));
        body.put("featureSpecDigest", SignalFeaturePreprocessor.FEATURE_SPEC_DIGEST);
        body.put("samples", java.util.List.of(sample));
        try {
            JsonNode response = gateway.post(PATH, body);
            JsonNode results = response == null ? null : response.path("results");
            if (response == null || !requestId.equals(response.path("requestId").asText())
                    || results == null || !results.isArray() || results.size() != 1) {
                log.warn("Python prediction response violates batch identity contract");
                return Optional.empty();
            }
            JsonNode item = results.get(0);
            if (!"OK".equals(item.path("status").asText())
                    || !snapshot.snapshotId().equals(item.path("snapshotId").asText())
                    || !snapshot.snapshotDigest().equals(item.path("snapshotDigest").asText())
                    || !artifactDigest.equalsIgnoreCase(item.path("requestedArtifactDigest").asText())
                    || !artifactDigest.equalsIgnoreCase(item.path("actualArtifactDigest").asText())
                    || !SignalFeaturePreprocessor.FEATURE_SPEC_DIGEST.equals(
                            item.path("featureSpecDigest").asText())
                    || !"logistic_regression".equals(item.path("modelFamily").asText())
                    || !"python_linear".equals(item.path("engine").asText())
                    || !"uncalibrated_direction_score".equals(item.path("scoreSemantics").asText())
                    || !freshGeneratedAt(item.path("generatedAt").asText(""))) {
                return Optional.empty();
            }
            String rawDecisionScore = item.path("decisionScore").asText("");
            String rawScore = item.path("scoreRaw").asText("");
            if (rawDecisionScore.isBlank() || rawScore.isBlank()) {
                return Optional.empty();
            }
            BigDecimal decisionScore = new BigDecimal(rawDecisionScore);
            BigDecimal scoreRaw = new BigDecimal(rawScore);
            if (decisionScore.signum() < 0 || decisionScore.compareTo(BigDecimal.ONE) > 0) {
                return Optional.empty();
            }
            if (scoreRaw.signum() < 0 || scoreRaw.compareTo(BigDecimal.ONE) > 0) {
                return Optional.empty();
            }
            BigDecimal expectedDecisionScore = scoreRaw.setScale(6, RoundingMode.HALF_UP);
            if (decisionScore.scale() != 6 || decisionScore.compareTo(expectedDecisionScore) != 0) {
                log.warn("Python prediction response violates score quantization contract");
                return Optional.empty();
            }
            return Optional.of(new Prediction(decisionScore, item.path("actualArtifactDigest").asText()));
        } catch (RuntimeException ex) {
            log.warn("Python prediction unavailable: reason={}", ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /** 保存和发送同一份推断输入，避免谱系记录与实际请求分叉。 */
    public Map<String, Object> snapshotPayload(Snapshot snapshot) {
        Map<String, Object> sample = new LinkedHashMap<>();
        sample.put("snapshotId", snapshot.snapshotId());
        sample.put("snapshotDigest", snapshot.snapshotDigest());
        sample.put("symbol", snapshot.symbol());
        sample.put("timeframe", snapshot.timeframe());
        sample.put("windowStart", format(snapshot.windowStart()));
        sample.put("windowEnd", format(snapshot.windowEnd()));
        sample.put("availableAt", format(snapshot.availableAt()));
        sample.put("lookbackBars", snapshot.lookbackBars());
        sample.put("qualityStatus", snapshot.qualityStatus());
        sample.put("rsi14", snapshot.rsi14());
        sample.put("macdRatio", snapshot.macdRatio());
        sample.put("realizedVolatility20", snapshot.realizedVolatility20());
        sample.put("trendBias", snapshot.trendBias());

        return sample;
    }

    private String format(LocalDateTime value) {
        return value.toInstant(ZoneOffset.UTC).atOffset(ZoneOffset.UTC).format(RFC3339);
    }

    private boolean isDigest(String value) {
        return value != null && value.matches("[0-9a-fA-F]{64}")
                && !value.matches("0{64}");
    }

    private boolean validSnapshot(Snapshot snapshot) {
        return snapshot != null
                && nonBlank(snapshot.snapshotId())
                && nonBlank(snapshot.snapshotDigest())
                && nonBlank(snapshot.symbol())
                && "1m".equals(snapshot.timeframe())
                && snapshot.windowStart() != null
                && snapshot.windowEnd() != null
                && snapshot.availableAt() != null
                && snapshot.windowStart().isBefore(snapshot.windowEnd())
                && !snapshot.availableAt().isBefore(snapshot.windowEnd())
                && snapshot.lookbackBars() == 120
                && "VALID".equals(snapshot.qualityStatus())
                && Double.isFinite(snapshot.rsi14()) && snapshot.rsi14() >= 0.0d && snapshot.rsi14() <= 100.0d
                && Double.isFinite(snapshot.macdRatio())
                && Double.isFinite(snapshot.realizedVolatility20()) && snapshot.realizedVolatility20() >= 0.0d
                && Double.isFinite(snapshot.trendBias()) && snapshot.trendBias() >= -0.5d
                && snapshot.trendBias() <= 0.5d;
    }

    private boolean nonBlank(String value) {
        return value != null && !value.isBlank();
    }

    private boolean freshGeneratedAt(String rawValue) {
        if (rawValue == null || rawValue.isBlank()) {
            return false;
        }
        try {
            Duration skew = Duration.between(Instant.parse(rawValue), Instant.now()).abs();
            return skew.compareTo(MAX_RESPONSE_CLOCK_SKEW) <= 0;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    public record Snapshot(
            String snapshotId,
            String snapshotDigest,
            String symbol,
            String timeframe,
            LocalDateTime windowStart,
            LocalDateTime windowEnd,
            LocalDateTime availableAt,
            int lookbackBars,
            String qualityStatus,
            double rsi14,
            double macdRatio,
            double realizedVolatility20,
            double trendBias) {
    }

    public record Prediction(BigDecimal decisionScore, String artifactDigest) {
    }
}
