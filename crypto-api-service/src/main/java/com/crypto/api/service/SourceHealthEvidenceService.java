package com.crypto.api.service;

import com.crypto.api.config.SourceHealthProperties;
import com.crypto.common.constants.RedisKeys;
import com.crypto.common.utils.MonitoringUtils;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

/** 源健康测量、观察时间和资格的唯一读取边界；公开视图与归档复用同一快照。 */
@Service
public final class SourceHealthEvidenceService {
    private static final TypeReference<Map<String, Object>> STRING_OBJECT_MAP_TYPE = new TypeReference<>() {};
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final List<String> SUPPORTED_SOURCES = List.of("okx", "binance", "bybit");
    private final StringRedisTemplate redisTemplate;
    private final long staleMs;
    private final double minorDegradedRatio;
    private final Map<Quality, Counter> readOutcomes;
    private final Map<ConnectivityCounter, Counter> connectivityOutcomes;

    public SourceHealthEvidenceService(StringRedisTemplate redisTemplate, SourceHealthProperties properties, MeterRegistry meterRegistry) {
        this.redisTemplate = redisTemplate;
        this.staleMs = properties.getStaleMs();
        this.minorDegradedRatio = properties.getMinorDegradedRatio();
        if (staleMs <= 0 || !Double.isFinite(minorDegradedRatio)
                || minorDegradedRatio < 0 || minorDegradedRatio > 1) {
            throw new IllegalArgumentException("Invalid source health observation policy");
        }
        Map<Quality, Counter> outcomes = new EnumMap<>(Quality.class);
        for (Quality quality : Quality.values()) {
            outcomes.put(quality, Counter.builder("crypto.source.health.snapshot.reads")
                    .description("Global snapshot read outcomes; repeated reads are counted separately")
                    .tag("quality", quality.name()).register(meterRegistry));
        }
        this.readOutcomes = Map.copyOf(outcomes);
        Map<ConnectivityCounter, Counter> sourceOutcomes = new LinkedHashMap<>();
        // 固定组合预注册零值，避免运行中首次注册直接从 1 开始。
        for (String source : SUPPORTED_SOURCES) {
            for (ConnectivityQuality quality : ConnectivityQuality.values()) {
                for (Expectation expected : Expectation.values()) {
                    sourceOutcomes.put(new ConnectivityCounter(source, quality, expected),
                            Counter.builder("crypto.source.health.connectivity.reads")
                                    .description("Per-source connectivity evidence read outcomes")
                                    .tag("source", source).tag("quality", quality.name())
                                    .tag("expected", expected.name().toLowerCase(Locale.ROOT)).register(meterRegistry));
                }
            }
        }
        this.connectivityOutcomes = Map.copyOf(sourceOutcomes);
    }

    Snapshot currentSnapshot() {
        Map<String, Object> facts;
        try {
            facts = toMap(redisTemplate.opsForValue().get(RedisKeys.SOURCE_HEALTH_GLOBAL));
        } catch (RuntimeException failure) {
            readOutcomes.get(Quality.READ_FAILED).increment();
            throw failure;
        }
        Optional<Measurements> measurements = measurementsOf(facts);
        Object rawTime = facts.get("updatedAt");
        Long observedAt = rawTime instanceof Long || rawTime instanceof Integer ? ((Number) rawTime).longValue() : null;
        long now = System.currentTimeMillis();
        Quality quality = observedAt == null || observedAt <= 0 ? Quality.MISSING_TIMESTAMP
                : observedAt > now ? Quality.FUTURE_TIMESTAMP
                : now - observedAt > staleMs ? Quality.STALE
                : measurements.isEmpty() ? Quality.INVALID_MEASUREMENTS : Quality.CURRENT;
        Status status = Status.UNKNOWN;
        if (quality == Quality.CURRENT) {
            Measurements value = measurements.orElseThrow();
            status = value.activeSymbols() == 0 ? Status.STARTING
                    : value.degradedSymbols() == 0 || (value.degradedRatio() <= minorDegradedRatio
                            && value.globalCoverage() >= value.minHealthyCoverage()) ? Status.HEALTHY : Status.DEGRADED;
        }
        OptionalLong time = observedAt == null || observedAt <= 0 ? OptionalLong.empty() : OptionalLong.of(observedAt);
        readOutcomes.get(quality).increment();
        return new Snapshot(facts, measurements, time, quality, status, now);
    }

    /** DQ 与源健康使用同一份合格的全局覆盖观测，不读取独立且无时效的旧比率键。 */
    public Double currentMissingRate() {
        Snapshot snapshot = currentSnapshot();
        if (!snapshot.available()) return null;
        Double coverage = snapshot.measurements().orElseThrow().globalCoverage();
        return coverage == null ? null : 1.0d - coverage;
    }

    public Map<String, Object> getSourceHealth(String sources) {
        Snapshot snapshot = currentSnapshot();
        Map<String, Object> payload = new LinkedHashMap<>(snapshot.facts());
        if (snapshot.measurements().isPresent()) {
            Measurements value = snapshot.measurements().orElseThrow();
            payload.put("globalCoverage", value.globalCoverage());
            payload.put("minHealthyCoverage", value.minHealthyCoverage());
            payload.put("activeSymbols", value.activeSymbols());
            payload.put("trackedSymbols", value.trackedSymbols());
            payload.put("healthySymbols", value.healthySymbols());
            payload.put("degradedSymbols", value.degradedSymbols());
            payload.put("degradedRatio", Math.round(value.degradedRatio() * 10000.0d) / 10000.0d);
            payload.put("sourceActiveSymbols", Map.of("okx", value.okxActive(), "binance", value.binanceActive(), "bybit", value.bybitActive()));
        } else {
            for (String field : List.of("globalCoverage", "minHealthyCoverage", "activeSymbols", "trackedSymbols",
                    "healthySymbols", "degradedSymbols", "expectedSources", "degradedRatio")) payload.put(field, null);
            payload.put("sourceActiveSymbols", Map.of());
        }
        payload.put("updatedAt", snapshot.observedAt().isPresent() ? snapshot.observedAt().getAsLong() : null);
        payload.put("available", snapshot.available());
        payload.put("qualityStatus", snapshot.quality().name());
        payload.put("retrievedAt", snapshot.retrievedAt());
        payload.put("missingReason", snapshot.available() ? null : snapshot.quality().name());
        payload.put("status", snapshot.status().name());
        payload.put("statusReason", switch (snapshot.status()) {
            case UNKNOWN -> "source-snapshot-unavailable";
            case STARTING -> "no-active-symbols";
            case DEGRADED -> "coverage-or-ratio-threshold-exceeded";
            case HEALTHY -> snapshot.measurements().orElseThrow().degradedSymbols() == 0
                    ? "all-symbols-healthy" : "minor-degraded-ratio";
        });
        Optional<Set<String>> expectedSources = snapshot.available() ? expectedSourcesOf(payload) : Optional.empty();
        payload.put("sourceConfigurationAvailable", expectedSources.isPresent());
        enrichSelectedSourceHealth(payload, parseSources(sources, expectedSources), expectedSources,
                snapshot.status() == Status.STARTING);
        return payload;
    }

    private static Optional<Measurements> measurementsOf(Map<String, Object> facts) {
        Double coverage = MonitoringUtils.toNullableDouble(facts.get("globalCoverage"));
        Double minimum = MonitoringUtils.toNullableDouble(facts.get("minHealthyCoverage"));
        Integer active = countOf(facts.get("activeSymbols"));
        Integer tracked = countOf(facts.get("trackedSymbols"));
        Integer healthy = countOf(facts.get("healthySymbols"));
        Integer degraded = countOf(facts.get("degradedSymbols"));
        if ((coverage != null && (coverage < 0 || coverage > 1)) || minimum == null || minimum < 0 || minimum > 1
                || active == null || tracked == null || healthy == null || degraded == null
                || (active > 0 && coverage == null)
                || (long) healthy + degraded != active
                || !(facts.get("sourceActiveSymbols") instanceof Map<?, ?> sources)) return Optional.empty();
        Integer okx = countOf(sources.get("okx"));
        Integer binance = countOf(sources.get("binance"));
        Integer bybit = countOf(sources.get("bybit"));
        if (okx == null || binance == null || bybit == null || okx > active || binance > active || bybit > active) return Optional.empty();
        return Optional.of(new Measurements(active == 0 ? null : coverage, minimum, active, tracked, healthy, degraded, okx, binance, bybit));
    }

    private static Integer countOf(Object value) {
        Long parsed = MonitoringUtils.toNullableLong(value);
        return parsed == null || parsed < 0 || parsed > Integer.MAX_VALUE ? null : parsed.intValue();
    }

    private static Optional<Set<String>> expectedSourcesOf(Map<String, Object> facts) {
        if (!(facts.get("expectedSourceList") instanceof List<?> values)) return Optional.empty();
        Set<String> expected = new LinkedHashSet<>();
        for (Object value : values) {
            if (!(value instanceof String name) || !SUPPORTED_SOURCES.contains(name) || !expected.add(name)) {
                return Optional.empty();
            }
        }
        return Optional.of(Collections.unmodifiableSet(expected));
    }

    private Set<String> parseSources(String sources, Optional<Set<String>> expectedSources) {
        Set<String> selected = new LinkedHashSet<>();
        if (sources != null && !sources.isBlank()) {
            for (String part : sources.split(",")) {
                String normalized = part.trim().toLowerCase(Locale.ROOT);
                if (SUPPORTED_SOURCES.contains(normalized)) selected.add(normalized);
            }
        }
        if (selected.isEmpty()) selected.addAll(expectedSources.orElseGet(() -> new LinkedHashSet<>(SUPPORTED_SOURCES)));
        return selected;
    }

    private void enrichSelectedSourceHealth(Map<String, Object> payload, Set<String> selectedSources,
                                           Optional<Set<String>> expectedSources, boolean awaitingMeasurements) {
        Map<String, Object> activeSymbols = toMap(payload.get("sourceActiveSymbols"));
        Map<String, Object> connectivity = new LinkedHashMap<>();
        Set<String> connectedSources = new LinkedHashSet<>();
        boolean allObserved = !selectedSources.isEmpty();
        long now = System.currentTimeMillis();
        for (String source : selectedSources) {
            Integer active = countOf(activeSymbols.get(source));
            Long lastSeen;
            try {
                lastSeen = MonitoringUtils.toNullableLong(redisTemplate.opsForValue().get(RedisKeys.buildSourceLastSeenKey(source)));
            } catch (RuntimeException failure) {
                recordConnectivityOutcome(source, ConnectivityQuality.READ_FAILED, expectedSources);
                throw failure;
            }
            Long ageMs = lastSeen != null && lastSeen > 0 && lastSeen <= now ? now - lastSeen : null;
            ConnectivityQuality quality = !Boolean.TRUE.equals(payload.get("available")) || active == null
                    ? ConnectivityQuality.SNAPSHOT_UNAVAILABLE
                    : lastSeen == null || lastSeen <= 0 ? ConnectivityQuality.MISSING_HEARTBEAT
                    : lastSeen > now ? ConnectivityQuality.FUTURE_HEARTBEAT
                    : ageMs > staleMs ? ConnectivityQuality.STALE_HEARTBEAT
                    : awaitingMeasurements ? ConnectivityQuality.AWAITING_MEASUREMENTS : ConnectivityQuality.CURRENT;
            boolean observed = quality == ConnectivityQuality.CURRENT || quality == ConnectivityQuality.STALE_HEARTBEAT;
            Boolean stale = observed ? quality == ConnectivityQuality.STALE_HEARTBEAT : null;
            Boolean connected = observed ? active > 0 && !Boolean.TRUE.equals(stale) : null;
            allObserved &= observed;
            recordConnectivityOutcome(source, quality, expectedSources);
            if (Boolean.TRUE.equals(connected)) connectedSources.add(source);
            Map<String, Object> observation = new LinkedHashMap<>();
            observation.put("connected", connected);
            observation.put("activeSymbols", active);
            observation.put("lastSeenMs", lastSeen);
            observation.put("lastSeenAgeMs", ageMs);
            observation.put("stale", stale);
            observation.put("qualityStatus", quality.name());
            connectivity.put(source, observation);
        }
        Double selectedCoverage = allObserved
                ? Math.round((double) connectedSources.size() / selectedSources.size() * 10000.0d) / 10000.0d : null;
        payload.put("selectedSources", List.copyOf(selectedSources));
        payload.put("connectedSources", List.copyOf(connectedSources));
        payload.put("selectedSourceConnectivity", connectivity);
        payload.put("selectedSourceCount", selectedSources.size());
        payload.put("connectivityAvailable", allObserved);
        payload.put("connectedSourceCount", allObserved ? connectedSources.size() : null);
        payload.put("selectedSourceCoverage", selectedCoverage);
        payload.put("qualityMode", "selectedSources");
    }

    private void recordConnectivityOutcome(String source, ConnectivityQuality quality, Optional<Set<String>> expectedSources) {
        Expectation expected = expectedSources.map(sources -> sources.contains(source) ? Expectation.TRUE : Expectation.FALSE)
                .orElse(Expectation.UNKNOWN);
        connectivityOutcomes.get(new ConnectivityCounter(source, quality, expected)).increment();
    }

    private Map<String, Object> toMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, item) -> { if (key != null) result.put(String.valueOf(key), item); });
            return result;
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                Map<String, Object> parsed = MAPPER.readValue(text, STRING_OBJECT_MAP_TYPE);
                return parsed == null ? Map.of() : parsed;
            } catch (JsonProcessingException failure) {
                throw new DataRetrievalFailureException("Source health snapshot cannot be decoded", failure);
            }
        }
        return Map.of();
    }

    enum Quality { CURRENT, MISSING_TIMESTAMP, FUTURE_TIMESTAMP, STALE, INVALID_MEASUREMENTS, READ_FAILED }
    enum Status { UNKNOWN, STARTING, HEALTHY, DEGRADED }
    enum ConnectivityQuality { CURRENT, MISSING_HEARTBEAT, FUTURE_HEARTBEAT, STALE_HEARTBEAT, SNAPSHOT_UNAVAILABLE, AWAITING_MEASUREMENTS, READ_FAILED }
    private enum Expectation { TRUE, FALSE, UNKNOWN }
    private record ConnectivityCounter(String source, ConnectivityQuality quality, Expectation expected) {}

    record Measurements(Double globalCoverage, double minHealthyCoverage, int activeSymbols, int trackedSymbols,
                        int healthySymbols, int degradedSymbols, int okxActive, int binanceActive, int bybitActive) {
        double degradedRatio() { return activeSymbols > 0 ? (double) degradedSymbols / activeSymbols : 0.0d; }
    }

    record Snapshot(Map<String, Object> facts, Optional<Measurements> measurements, OptionalLong observedAt,
                    Quality quality, Status status, long retrievedAt) {
        Snapshot {
            facts = Collections.unmodifiableMap(new LinkedHashMap<>(facts));
            if (quality == Quality.CURRENT && (measurements.isEmpty() || observedAt.isEmpty() || status == Status.UNKNOWN)) {
                throw new IllegalArgumentException("Current source snapshot requires measurements and observation time");
            }
        }
        boolean available() { return quality == Quality.CURRENT; }
    }
}
