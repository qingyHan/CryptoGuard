package com.crypto.api.service;

import com.crypto.common.constants.RedisKeys;
import com.crypto.common.utils.MonitoringUtils;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class SourceHealthEvidenceService {

    private static final TypeReference<Map<String, Object>> STRING_OBJECT_MAP_TYPE = new TypeReference<>() {
    };
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 源心跳过期阈值，与 collector {@code collector.source-health.health-stale-ms} 默认值对齐。 */
    private static final long SOURCE_HEARTBEAT_STALE_MS = 180_000L;

    private final StringRedisTemplate redisTemplate;

    public SourceHealthEvidenceService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public Map<String, Object> getSourceHealth(String sources) {
        Map<String, Object> payload = toMap(redisTemplate.opsForValue().get(RedisKeys.SOURCE_HEALTH_GLOBAL));
        if (payload.isEmpty()) {
            payload = new LinkedHashMap<>();
            payload.put("trackedSymbols", 0);
            payload.put("activeSymbols", 0);
            payload.put("expectedSources", 3);
            payload.put("healthySymbols", 0);
            payload.put("degradedSymbols", 0);
            payload.put(
                    "globalCoverage",
                    MonitoringUtils.toDouble(redisTemplate.opsForValue().get(RedisKeys.SOURCE_COVERAGE_GLOBAL)));
            payload.put("sourceActiveSymbols", Map.of("okx", 0, "binance", 0, "bybit", 0));
            payload.put("updatedAt", null);
            payload.put("status", "STARTING");
        } else {
            int activeSymbols = toInt(payload.get("activeSymbols"));
            int degradedSymbols = toInt(payload.get("degradedSymbols"));
            double globalCoverage = MonitoringUtils.toDouble(payload.get("globalCoverage"));
            double minHealthyCoverage = MonitoringUtils.toDouble(payload.get("minHealthyCoverage"));
            double degradedRatio = activeSymbols > 0 ? (double) degradedSymbols / activeSymbols : 0.0d;
            double normalizedRatio = Math.round(degradedRatio * 10000.0d) / 10000.0d;

            String status;
            String statusReason;
            if (activeSymbols <= 0) {
                status = "STARTING";
                statusReason = "no-active-symbols";
            } else if (degradedSymbols <= 0) {
                status = "HEALTHY";
                statusReason = "all-symbols-healthy";
            } else if (normalizedRatio <= 0.05d && globalCoverage + 1e-6d >= minHealthyCoverage) {
                status = "HEALTHY";
                statusReason = "minor-degraded-ratio";
            } else {
                status = "DEGRADED";
                statusReason = "coverage-or-ratio-threshold-exceeded";
            }
            payload.put("degradedRatio", normalizedRatio);
            payload.put("status", status);
            payload.put("statusReason", statusReason);
        }
        // 读取时间不能替代生产快照时间；旧指标仅保留作诊断，不具备当前证据资格。
        long now = System.currentTimeMillis();
        Object rawTime = payload.get("updatedAt");
        Long updatedAt = rawTime instanceof Long || rawTime instanceof Integer
                ? ((Number) rawTime).longValue() : null;
        String qualityStatus = updatedAt == null || updatedAt <= 0 ? "MISSING_TIMESTAMP"
                : updatedAt > now ? "FUTURE_TIMESTAMP"
                : now - updatedAt > SOURCE_HEARTBEAT_STALE_MS ? "STALE" : "CURRENT";
        boolean available = "CURRENT".equals(qualityStatus);
        payload.put("available", available);
        payload.put("qualityStatus", qualityStatus);
        payload.put("retrievedAt", now);
        payload.put("missingReason", available ? null : qualityStatus);
        if (!available) {
            payload.put("status", "UNKNOWN");
            payload.put("statusReason", "source-snapshot-unavailable");
        }
        enrichSelectedSourceHealth(payload, parseSources(sources));
        return payload;
    }

    private int toInt(Object value) {
        if (value == null) {
            return 0;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(value.toString());
        } catch (Exception e) {
            return 0;
        }
    }

    private Set<String> parseSources(String sources) {
        Set<String> selected = new LinkedHashSet<>();
        if (sources != null && !sources.isBlank()) {
            for (String part : sources.split(",")) {
                String normalized = normalizeSource(part);
                if (normalized != null) {
                    selected.add(normalized);
                }
            }
        }
        if (selected.isEmpty()) {
            selected.add("okx");
            selected.add("binance");
            selected.add("bybit");
        }
        return selected;
    }

    private String normalizeSource(String source) {
        if (source == null || source.isBlank()) {
            return null;
        }
        return switch (source.trim().toLowerCase()) {
            case "okx", "binance", "bybit" -> source.trim().toLowerCase();
            default -> null;
        };
    }

    private void enrichSelectedSourceHealth(Map<String, Object> payload, Set<String> selectedSources) {
        Map<String, Object> activeSymbols = toMap(payload.get("sourceActiveSymbols"));
        Map<String, Object> connectivity = new LinkedHashMap<>();
        Set<String> connectedSources = new LinkedHashSet<>();
        long now = System.currentTimeMillis();
        for (String source : selectedSources) {
            int active = toInt(activeSymbols.get(source));
            long lastSeen = MonitoringUtils.toLong(
                    redisTemplate.opsForValue().get(RedisKeys.buildSourceLastSeenKey(source)));
            long ageMs = lastSeen > 0 ? now - lastSeen : -1L;
            boolean stale = lastSeen <= 0 || ageMs < 0 || ageMs > SOURCE_HEARTBEAT_STALE_MS;
            boolean connected = Boolean.TRUE.equals(payload.get("available")) && active > 0 && !stale;
            if (connected) connectedSources.add(source);
            Map<String, Object> sourceConnectivity = new LinkedHashMap<>();
            sourceConnectivity.put("connected", connected);
            sourceConnectivity.put("activeSymbols", active);
            sourceConnectivity.put("lastSeenMs", lastSeen);
            sourceConnectivity.put("lastSeenAgeMs", ageMs);
            sourceConnectivity.put("stale", stale);
            connectivity.put(source, sourceConnectivity);
        }
        double selectedCoverage = selectedSources.isEmpty()
                ? 0.0d
                : Math.round(((double) connectedSources.size() / selectedSources.size()) * 10000.0d) / 10000.0d;
        payload.put("selectedSources", List.copyOf(selectedSources));
        payload.put("connectedSources", List.copyOf(connectedSources));
        payload.put("selectedSourceConnectivity", connectivity);
        payload.put("selectedSourceCount", selectedSources.size());
        payload.put("connectedSourceCount", connectedSources.size());
        payload.put("selectedSourceCoverage", selectedCoverage);
        payload.put("qualityMode", "selectedSources");
    }

    private Map<String, Object> toMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() != null) {
                    result.put(String.valueOf(entry.getKey()), entry.getValue());
                }
            }
            return result;
        }
        if (value instanceof String str && !str.isBlank()) {
            try {
                Map<String, Object> parsed = MAPPER.readValue(str, STRING_OBJECT_MAP_TYPE);
                return parsed == null ? Map.of() : parsed;
            } catch (Exception e) {
                return Map.of();
            }
        }
        return Map.of();
    }
}
