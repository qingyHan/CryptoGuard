package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 只读候选比较适配器。
 *
 * <p>Java 只查询业务快照并负责审计落库；候选工件加载、归一化和评分全部由
 * Python sidecar 完成，避免两个运行时维护容易漂移的推断实现。</p>
 */
@Component
public class ReadOnlyShadowComparisonExecutor {

    private static final String PATH = "/internal/models/shadow-comparisons";
    private static final DateTimeFormatter RFC3339 = DateTimeFormatter.ISO_INSTANT;
    private final ModelProperties modelProperties;
    private final CognitionSidecarGateway gateway;

    public ReadOnlyShadowComparisonExecutor(ModelProperties modelProperties,
            @Nullable CognitionSidecarGateway gateway) {
        this.modelProperties = modelProperties;
        this.gateway = gateway;
    }

    public List<Map<String, Object>> loadFeatureSnapshots(FeatureModelRepository repository,
            List<String> symbols, LocalDateTime start, LocalDateTime end,
            String timeframe, int limit) {
        return repository.queryFeatureSnapshots(symbols, start, end, timeframe, limit);
    }

    public BaselineIdentity baselineIdentity() {
        return new BaselineIdentity(modelProperties.getBaselineModelName(),
                modelProperties.getBaselineModelVersion(), modelProperties.getBaselineArtifactUri(),
                modelProperties.getBaselineArtifactSha256(), SignalFeaturePreprocessor.SCHEMA_VERSION,
                "deterministic-rule-score", true);
    }

    public ShadowMetrics compare(String requestId, String artifactDigest,
            String baselineModelName, String baselineModelVersion,
            List<Map<String, Object>> snapshots) {
        if (gateway == null || !gateway.isEnabled()) {
            throw new IllegalStateException("shadow worker is unavailable");
        }
        if (snapshots == null || snapshots.isEmpty()) {
            throw new IllegalStateException("shadow comparison has no feature snapshots");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("requestId", requestId);
        body.put("artifactDigest", artifactDigest);
        body.put("featureSpecDigest", SignalFeaturePreprocessor.FEATURE_SPEC_DIGEST);
        body.put("baselineModelName", baselineModelName);
        body.put("baselineModelVersion", baselineModelVersion);
        body.put("samples", snapshots.stream().map(this::toPredictionSample).toList());
        JsonNode response = gateway.post(PATH, body);
        if (response == null || !requestId.equals(response.path("requestId").asText())) {
            throw new IllegalStateException("shadow worker response identity mismatch");
        }
        String status = response.path("status").asText();
        if (!"COMPLETED".equals(status)) {
            String error = response.path("errorCode").asText("");
            throw new IllegalStateException(error.isBlank() ? "shadow worker did not complete" : error);
        }
        String actualDigest = response.path("candidateArtifactDigest").asText();
        if (!artifactDigest.equalsIgnoreCase(actualDigest)
                || !SignalFeaturePreprocessor.FEATURE_SPEC_DIGEST.equals(response.path("featureSpecDigest").asText())) {
            throw new IllegalStateException("shadow worker artifact or feature identity mismatch");
        }
        int coverage = response.path("coverageCount").asInt(-1);
        int source = response.path("sourceSnapshotCount").asInt(-1);
        int failed = response.path("failedSnapshotCount").asInt(-1);
        double difference = response.path("differenceRate").asDouble(Double.NaN);
        double failure = response.path("failureRate").asDouble(Double.NaN);
        if (source < 0 || failed < 0 || coverage < 0 || failed + coverage != source
                || !Double.isFinite(difference) || difference < 0.0d || difference > 1.0d
                || !Double.isFinite(failure) || failure < 0.0d || failure > 1.0d) {
            throw new IllegalStateException("shadow worker metrics violate bounded contract");
        }
        return new ShadowMetrics(
                coverage, difference, failure, source, failed);
    }

    private Map<String, Object> toPredictionSample(Map<String, Object> row) {
        Map<String, Object> sample = new LinkedHashMap<>();
        String symbol = text(row.get("std_symbol"));
        String end = timestamp(first(row, "source_window_end", "closed_at", "ts"));
        String start = timestamp(first(row, "source_window_start", "ts"));
        String snapshotDigest = textOr(row.get("feature_set_hash"), "missing");
        sample.put("snapshotId", symbol + ":" + end);
        sample.put("snapshotDigest", snapshotDigest);
        sample.put("symbol", symbol);
        sample.put("timeframe", textOr(row.get("timeframe"), "1m"));
        sample.put("windowStart", start);
        sample.put("windowEnd", end);
        sample.put("availableAt", timestamp(first(row, "available_at", "closed_at", "ts")));
        sample.put("lookbackBars", number(row.get("lookback_bars"), 0));
        sample.put("qualityStatus", validRow(row) ? "VALID" : "INVALID");
        sample.put("rsi14", number(row.get("rsi"), 0.0d));
        sample.put("macdRatio", number(row.get("macd_ratio"), 0.0d));
        sample.put("realizedVolatility20", number(row.get("realized_volatility_20"), 0.0d));
        sample.put("trendBias", trendBias(row.get("trend")));
        return sample;
    }

    private boolean validRow(Map<String, Object> row) {
        return SignalFeaturePreprocessor.FEATURE_SPEC_DIGEST.equals(text(row.get("feature_spec_digest")))
                && number(row.get("lookback_bars"), 0) == 120
                && Double.isFinite(number(row.get("rsi"), Double.NaN))
                && Double.isFinite(number(row.get("macd_ratio"), Double.NaN))
                && Double.isFinite(number(row.get("realized_volatility_20"), Double.NaN));
    }

    private double trendBias(Object value) {
        return switch (text(value).toUpperCase(java.util.Locale.ROOT)) {
            case "BULLISH", "UP", "BUY" -> 0.5d;
            case "BEARISH", "DOWN", "SELL" -> -0.5d;
            default -> 0.0d;
        };
    }

    private Object first(Map<String, Object> row, String... names) {
        for (String name : names) {
            Object value = row.get(name);
            if (value != null && !text(value).isBlank()) {
                return value;
            }
        }
        return null;
    }

    private String timestamp(Object value) {
        if (value instanceof LocalDateTime local) {
            return local.toInstant(ZoneOffset.UTC).atOffset(ZoneOffset.UTC).format(RFC3339);
        }
        String valueText = text(value);
        if (valueText.isBlank()) {
            return "1970-01-01T00:00:00Z";
        }
        try {
            return LocalDateTime.parse(valueText.replace(' ', 'T'))
                    .toInstant(ZoneOffset.UTC).atOffset(ZoneOffset.UTC).format(RFC3339);
        } catch (RuntimeException ignored) {
            return valueText;
        }
    }

    private double number(Object value, double fallback) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        try {
            return Double.parseDouble(text(value));
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    private String textOr(Object value, String fallback) {
        String valueText = text(value);
        return valueText.isBlank() ? fallback : valueText;
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    public record ShadowMetrics(int coverageCount, double differenceRate, double failureRate,
            int sourceSnapshotCount, int failedSnapshotCount) {
    }

    public record BaselineIdentity(String modelName, String modelVersion, String artifactUri,
            String artifactSha256, String featurePreprocessingVersion, String weightsVersion,
            boolean verified) {
    }
}
