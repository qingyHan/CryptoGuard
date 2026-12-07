package com.crypto.api.service;

import com.crypto.common.control.DqControlStateJson;
import com.crypto.common.control.DqRemediationControl;
import com.crypto.common.control.DqRemediationMeasure;
import com.crypto.common.utils.SymbolUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Verifies that DQ remediation commands emitted by the API are observed by the collector.
 */
@Service
@RequiredArgsConstructor
public class DqAutonomyMonitorService {

    private static final ParameterizedTypeReference<Map<String, Object>> STRING_OBJECT_MAP_TYPE =
            new ParameterizedTypeReference<>() {
            };

    private final DqIncidentMonitorService dqIncidentMonitorService;
    private final RestTemplate restTemplate;

    @Value("${release-gate.collector-status-url:http://crypto-collector:8081/collector/status}")
    private String collectorStatusUrl;

    public DqAutonomySnapshot evaluate() {
        DqIncidentMonitorService.DqRemediationPlan plan = dqIncidentMonitorService.getCurrentRemediationPlan();
        var manualOverride = dqIncidentMonitorService.getCurrentManualOverride();
        long now = System.currentTimeMillis();
        try {
            ResponseEntity<Map<String, Object>> response =
                    restTemplate.exchange(collectorStatusUrl, HttpMethod.GET, null, STRING_OBJECT_MAP_TYPE);
            Map<String, Object> body = response.getBody();
            if (!response.getStatusCode().is2xxSuccessful() || body == null) {
                return unavailable(plan, now, "collectorHttpStatus=" + response.getStatusCode().value());
            }
            return evaluateCollectorStatus(plan, manualOverride, body, System.currentTimeMillis());
        } catch (Exception ex) {
            return unavailable(plan, now, FailureDiagnostics.exceptionType(ex));
        }
    }

    private DqAutonomySnapshot evaluateCollectorStatus(
            DqIncidentMonitorService.DqRemediationPlan plan,
            DqIncidentMonitorService.DqManualOverrideSnapshot manualOverride,
            Map<String, Object> collectorStatus,
            long evaluatedAt) {
        plan = plan == null ? null : plan.effectiveAt(evaluatedAt);
        Map<String, Object> observedCommand = toMap(collectorStatus.get("dqRemediation"));
        boolean expectedActive = plan != null && plan.active();
        String expectedAction = plan == null ? "NONE" : stringValue(plan.action(), "NONE");
        String expectedExchange = plan == null ? "" : stringValue(plan.exchange(), "").toUpperCase(Locale.ROOT);
        List<String> expectedSuppressedSymbols = plan == null ? List.of() : normalizeSymbols(plan.suppressedSymbols());
        List<String> observedActiveSymbols = activeSymbolsForExchange(collectorStatus, expectedExchange);
        boolean loadSheddingActive = toBoolean(collectorStatus.get("loadSheddingActive"));

        List<String> reasons = new ArrayList<>();
        if (plan == null || !DqIncidentRemediationPlans.matchesManualIntent(plan, manualOverride, evaluatedAt)) {
            reasons.add("manualIntentMismatch");
        }
        DqRemediationControl observed = null;
        try {
            DqRemediationControl parsed = DqControlStateJson.read(
                    DqControlStateJson.write(observedCommand), DqRemediationControl.class);
            if (parsed.evaluatedAt() > evaluatedAt) throw new IllegalArgumentException("Future collector observation");
            observed = parsed;
        } catch (IllegalArgumentException exception) {
            reasons.add("invalidObservedControl");
        }
        if (observed != null && plan != null) {
            var expected = plan.effectiveAt(evaluatedAt).control();
            if (expected.active() != observed.active()) {
                reasons.add("activeMismatch expected=" + expected.active() + ",observed=" + observed.active());
            }
            if (!new java.util.HashSet<>(expected.measures()).equals(new java.util.HashSet<>(observed.measures()))) {
                reasons.add("measureMismatch");
            }
            if (expected.forceLoadShedding() && !loadSheddingActive) reasons.add("loadSheddingNotActive");
            for (DqRemediationMeasure measure : expected.measures()) {
                if (measure.kind() == DqRemediationMeasure.Kind.REDUCE_LOAD) continue;
                List<String> exchanges = measure.exchange().isBlank() ? List.of("OKX", "BINANCE", "BYBIT") : List.of(measure.exchange());
                for (String exchange : exchanges) {
                    String field = activeSymbolsField(exchange);
                    if (field == null || !(collectorStatus.get(field) instanceof List<?> symbols)
                            || symbols.stream().anyMatch(value -> !(value instanceof String))) {
                        reasons.add("activeSymbolsUnavailable exchange=" + exchange);
                        continue;
                    }
                    List<String> activeSymbols = activeSymbolsForExchange(collectorStatus, exchange);
                    if (measure.kind() == DqRemediationMeasure.Kind.PAUSE_EXCHANGE && !activeSymbols.isEmpty()) {
                        reasons.add("exchangeStillActive exchange=" + exchange + ",activeSymbols=" + activeSymbols);
                    }
                    for (String symbol : measure.suppressedSymbols()) {
                        if (activeSymbols.contains(symbol)) reasons.add("suppressedSymbolStillActive=" + symbol + ",exchange=" + exchange);
                    }
                }
            }
        }
        String readStatus = stringValue(observedCommand.get("readStatus"), "");
        if (!"CURRENT".equals(readStatus) && !"DISABLED".equals(readStatus)) reasons.add("collectorControlReadUnavailable");
        if (!Boolean.TRUE.equals(collectorStatus.get("collectorRuntimeActive"))) reasons.add("collectorRuntimeNotActive");
        if (!Boolean.TRUE.equals(collectorStatus.get("loadProfileObservationCurrent"))) reasons.add("collectorExecutionObservationUnavailable");
        var application = CollectorLoadProfileObservation.read(collectorStatus.get("loadProfileApply"));
        if (!application.confirms(evaluatedAt, observed == null ? 0L : observed.evaluatedAt())) {
            reasons.add("collectorDesiredProfileNotApplied");
        }

        boolean ready = reasons.isEmpty();
        return new DqAutonomySnapshot(
                ready,
                ready ? "PASS" : "FAIL",
                expectedActive,
                true,
                !observedCommand.isEmpty(),
                ready,
                stringValue(collectorStatus.get("collectorRole"), stringValue(collectorStatus.get("leadershipStatus"), "UNKNOWN")),
                expectedAction,
                expectedExchange,
                expectedSuppressedSymbols,
                observedActiveSymbols,
                sanitizeObservedCommand(observedCommand, observed),
                reasons,
                evaluatedAt);
    }

    private DqAutonomySnapshot unavailable(
            DqIncidentMonitorService.DqRemediationPlan plan,
            long evaluatedAt,
            String reason) {
        return new DqAutonomySnapshot(
                false,
                "FAIL",
                plan != null && plan.active(),
                false,
                false,
                false,
                "UNKNOWN",
                plan == null ? "NONE" : stringValue(plan.action(), "NONE"),
                plan == null ? "" : stringValue(plan.exchange(), "").toUpperCase(Locale.ROOT),
                plan == null ? List.of() : normalizeSymbols(plan.suppressedSymbols()),
                List.of(),
                Map.of(),
                List.of("collectorUnavailable=" + stringValue(reason, "unknown")),
                evaluatedAt);
    }

    private List<String> activeSymbolsForExchange(Map<String, Object> collectorStatus, String exchange) {
        if (exchange == null || exchange.isBlank()) {
            return java.util.stream.Stream.of("OKX", "BINANCE", "BYBIT")
                    .flatMap(source -> activeSymbolsForExchange(collectorStatus, source).stream()).distinct().toList();
        }
        String field = activeSymbolsField(exchange);
        return field == null ? List.of() : normalizeSymbols(toStringList(collectorStatus.get(field)));
    }

    private static String activeSymbolsField(String exchange) {
        return switch (exchange.toUpperCase(java.util.Locale.ROOT)) {
            case "BINANCE" -> "activeBinanceSymbols";
            case "OKX" -> "activeOkxSymbols";
            case "BYBIT" -> "activeBybitSymbols";
            default -> null;
        };
    }

    private List<String> normalizeSymbols(List<String> symbols) {
        if (symbols == null || symbols.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String symbol : symbols) {
            String normalizedSymbol = SymbolUtils.normalizeSymbol(symbol);
            if (normalizedSymbol != null && !normalizedSymbol.isBlank()) {
                normalized.add(normalizedSymbol);
            }
        }
        return List.copyOf(normalized);
    }

    private Map<String, Object> sanitizeObservedCommand(Map<String, Object> command, DqRemediationControl observed) {
        if (command.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("protocolVersion", command.get("protocolVersion"));
        payload.put("measures", command.get("measures"));
        payload.put("evaluatedAt", observed == null ? null : observed.evaluatedAt());
        payload.put("readStatus", command.get("readStatus"));
        payload.put("active", toBoolean(command.get("active")));
        payload.put("action", stringValue(command.get("action"), "NONE"));
        payload.put("scope", stringValue(command.get("scope"), "NONE"));
        payload.put("exchange", stringValue(command.get("exchange"), "").toUpperCase(Locale.ROOT));
        payload.put("suppressedSymbols", normalizeSymbols(toStringList(command.get("suppressedSymbols"))));
        payload.put("forceLoadShedding", toBoolean(command.get("forceLoadShedding")));
        payload.put("pauseExchange", toBoolean(command.get("pauseExchange")));
        payload.put("reason", stringValue(command.get("reason"), ""));
        payload.put("incidentStatus", stringValue(command.get("incidentStatus"), ""));
        payload.put("incidentLifecycleStatus", stringValue(command.get("incidentLifecycleStatus"), ""));
        payload.put("expireAt", observed == null ? null : observed.expireAt());
        payload.put("updatedAt", observed == null ? null : observed.updatedAt());
        return payload;
    }

    private Map<String, Object> toMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> payload = new LinkedHashMap<>();
            map.forEach((key, entryValue) -> payload.put(String.valueOf(key), entryValue));
            return payload;
        }
        return Map.of();
    }

    private List<String> toStringList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream()
                    .map(item -> item == null ? "" : String.valueOf(item))
                    .filter(item -> !item.isBlank())
                    .toList();
        }
        return List.of();
    }

    private boolean toBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        return value != null && Boolean.parseBoolean(String.valueOf(value));
    }

    private String stringValue(Object value, String fallback) {
        if (value == null || String.valueOf(value).isBlank()) {
            return fallback;
        }
        return String.valueOf(value).trim();
    }

    public record DqAutonomySnapshot(
            boolean ready,
            String status,
            boolean remediationActive,
            boolean collectorReachable,
            boolean collectorCommandObserved,
            boolean collectorCompliant,
            String collectorRole,
            String expectedAction,
            String expectedExchange,
            List<String> expectedSuppressedSymbols,
            List<String> observedActiveSymbols,
            Map<String, Object> observedDqRemediation,
            List<String> reasons,
            long evaluatedAt
    ) {
    }
}
