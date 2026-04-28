package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Centralizes model/feature version metadata used when persisting model signals.
 */
@Service
public class ModelVersionRegistry {

    private static final Pattern SAFE_TIMEFRAME = Pattern.compile("^[0-9]+[mhd]$");

    private final ModelProperties properties;

    public ModelVersionRegistry(ModelProperties properties) {
        this.properties = properties;
    }

    public String featureVersion() {
        return blankTo(properties.getFeatureVersion(), "technical-1m-v1");
    }

    public String featureVersion(String timeframe) {
        String base = featureVersion();
        String safeTimeframe = timeframe == null || timeframe.isBlank() ? "1m" : timeframe.trim();
        if ("1m".equalsIgnoreCase(safeTimeframe)) {
            return base;
        }
        if (base.contains("-1m-")) {
            return base.replace("-1m-", "-" + safeTimeframe + "-");
        }
        return base + "." + safeTimeframe;
    }

    public String modelVersion(String modelName) {
        if (same(modelName, properties.getCanaryModelName())) {
            return blankTo(properties.getCanaryModelVersion(), modelName + ".v1");
        }
        if (same(modelName, properties.getBaselineModelName())) {
            return blankTo(properties.getBaselineModelVersion(), modelName + ".v1");
        }
        return blankTo(modelName, "unknown-model") + ".v1";
    }

    public String trainingWindow(String modelName) {
        if (same(modelName, properties.getCanaryModelName())) {
            return blankTo(properties.getCanaryTrainingWindow(), "offline-xgboost-bootstrap");
        }
        if (same(modelName, properties.getBaselineModelName())) {
            return blankTo(properties.getBaselineTrainingWindow(), "rule-calibrated-bootstrap");
        }
        return "unknown-training-window";
    }

    public RegistryReadiness evaluateReadiness() {
        List<String> reasons = new ArrayList<>();
        List<ModelRegistryEntry> models = List.of(
                modelEntry("baseline", properties.getBaselineModelName(), properties.getBaselineModelVersion(),
                        properties.getBaselineTrainingWindow()),
                modelEntry("canary", properties.getCanaryModelName(), properties.getCanaryModelVersion(),
                        properties.getCanaryTrainingWindow())
        );

        for (ModelRegistryEntry entry : models) {
            if (isBlank(entry.modelName())) {
                reasons.add(entry.role() + ".modelName=blank");
            }
            if (isBlank(entry.modelVersion())) {
                reasons.add(entry.role() + ".modelVersion=blank");
            }
            if (isBlank(entry.trainingWindow())) {
                reasons.add(entry.role() + ".trainingWindow=blank");
            }
        }

        String featureVersion = blankTo(properties.getFeatureVersion(), "");
        if (isBlank(featureVersion)) {
            reasons.add("featureVersion=blank");
        }

        List<String> timeframes = featureTimeframes();
        if (timeframes.isEmpty()) {
            reasons.add("featureTimeframes=empty");
        }
        for (String timeframe : timeframes) {
            if (!SAFE_TIMEFRAME.matcher(timeframe).matches()) {
                reasons.add("featureTimeframe.invalid=" + timeframe);
            }
        }

        boolean ready = reasons.isEmpty();
        return new RegistryReadiness(
                ready,
                ready ? "PASS" : "FAIL",
                featureVersion,
                timeframes,
                models,
                reasons);
    }

    public List<String> featureTimeframes() {
        List<String> configured = properties.getFeatureTimeframes();
        if (configured == null || configured.isEmpty()) {
            return List.of("1m");
        }
        return configured.stream()
                .filter(value -> value != null && !value.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
    }

    private ModelRegistryEntry modelEntry(String role, String modelName, String modelVersion, String trainingWindow) {
        return new ModelRegistryEntry(
                role,
                blankTo(modelName, ""),
                blankTo(modelVersion, ""),
                blankTo(trainingWindow, ""));
    }

    private static boolean same(String left, String right) {
        return left != null && right != null && left.trim().equalsIgnoreCase(right.trim());
    }

    private static String blankTo(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    public record RegistryReadiness(
            boolean ready,
            String status,
            String featureVersion,
            List<String> featureTimeframes,
            List<ModelRegistryEntry> models,
            List<String> reasons
    ) {}

    public record ModelRegistryEntry(
            String role,
            String modelName,
            String modelVersion,
            String trainingWindow
    ) {}
}
