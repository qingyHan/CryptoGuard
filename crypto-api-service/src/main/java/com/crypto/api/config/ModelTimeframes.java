package com.crypto.api.config;

import com.crypto.common.analytics.TechnicalFeatureSnapshotFactory;
import com.crypto.common.constants.MarketDataTables;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 读取 API 与前端共用的模型周期，以及从中选择的 Java 发布周期。 */
public final class ModelTimeframes {
    private static final ReadContract READ = loadReadContract();

    private ModelTimeframes() {
    }

    public static List<String> supported() {
        return READ.timeframes();
    }

    public static String defaultRead() {
        return READ.defaultTimeframe();
    }

    public static boolean supports(String timeframe) {
        return timeframe != null && supported().contains(timeframe);
    }

    public static PublicationSelection forPublication(List<String> configured) {
        if (configured == null || configured.isEmpty()) {
            return new PublicationSelection(supported(), List.of());
        }

        Set<String> timeframes = new LinkedHashSet<>();
        Set<String> invalid = new LinkedHashSet<>();
        for (String value : configured) {
            String timeframe = value == null ? "" : value.trim();
            if (supports(timeframe)) {
                timeframes.add(timeframe);
            } else {
                invalid.add(timeframe.isBlank() ? "<blank>" : timeframe);
            }
        }
        return new PublicationSelection(List.copyOf(timeframes), List.copyOf(invalid));
    }

    private static ReadContract loadReadContract() {
        try (InputStream input = ModelTimeframes.class.getResourceAsStream("/contracts/model-timeframes.json")) {
            if (input == null) throw new IllegalStateException("model_timeframe_contract_unavailable");
            JsonNode contract = new ObjectMapper()
                    .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(input);
            if (contract == null || !contract.path("timeframes").isArray()) {
                throw new IllegalStateException("model_timeframe_contract_invalid");
            }

            Set<String> timeframes = new LinkedHashSet<>();
            for (JsonNode item : contract.path("timeframes")) {
                String timeframe = item.textValue();
                if (timeframe == null || MarketDataTables.canonicalKlineTable(timeframe).isEmpty()
                        || TechnicalFeatureSnapshotFactory.timeframeDuration(timeframe) == null
                        || !timeframes.add(timeframe)) {
                    throw new IllegalStateException("model_timeframe_contract_invalid");
                }
            }
            String defaultTimeframe = contract.path("defaultRead").textValue();
            if (!timeframes.contains(defaultTimeframe)) {
                throw new IllegalStateException("model_timeframe_contract_invalid");
            }
            return new ReadContract(List.copyOf(timeframes), defaultTimeframe);
        } catch (IOException failure) {
            throw new IllegalStateException("model_timeframe_contract_unavailable", failure);
        }
    }

    public record PublicationSelection(List<String> timeframes, List<String> invalid) {
    }

    private record ReadContract(List<String> timeframes, String defaultTimeframe) {
    }
}
