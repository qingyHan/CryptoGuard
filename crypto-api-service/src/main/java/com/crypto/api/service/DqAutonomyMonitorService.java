package com.crypto.api.service;

import com.crypto.common.utils.MonitoringUtils;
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
import java.util.Map;
import java.util.Objects;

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
        long now = System.currentTimeMillis();
        try {
            ResponseEntity<Map<String, Object>> response =
                    restTemplate.exchange(collectorStatusUrl, HttpMethod.GET, null, STRING_OBJECT_MAP_TYPE);
            Map<String, Object> body = response.getBody();
            if (!response.getStatusCode().is2xxSuccessful() || body == null) {
                return unavailable(plan, now, "collectorHttpStatus=" + response.getStatusCode().value());
            }
            return evaluateCollectorStatus(plan, body, now);
        } catch (Exception ex) {
            return unavailable(plan, now, ex.getMessage());
        }
    }

    private DqAutonomySnapshot evaluateCollectorStatus(
            DqIncidentMonitorService.DqRemediationPlan plan,
            Map<String, Object> collectorStatus,
            long evaluatedAt) {
        Map<String, Object> observedCommand = toMap(collectorStatus.get("dqRemediation"));
        boolean expectedActive = plan != null && plan.active();
        boolean observedActive = toBoolean(observedCommand.get("active"));
        String expectedAction = plan == null ? "NONE" : stringValue(plan.action(), "NONE");
        String expectedExchange = plan == null ? "" : stringValue(plan.exchange(), "").toUpperCase();
        List<String> expectedSuppressedSymbols = plan == null ? List.of() : normalizeSymbols(plan.suppressedSymbols());
        List<String> observedActiveSymbols = activeSymbolsForExchange(collectorStatus, expectedExchange);
        boolean loadSheddingActive = toBoolean(collectorStatus.get("loadSheddingActive"));
        boolean ingressLoadSheddingActive = toBoolean(collectorStatus.get("ingressLoadSheddingActive"));

        List<String> reasons = new ArrayList<>();
        if (expectedActive != observedActive) {
            reasons.add("activeMismatch expected=" + expectedActive + ",observed=" + observedActive);
        }
        if (expectedActive && plan != null) {
            String observedAction = stringValue(observedCommand.get("action"), "NONE");
            String observedExchange = stringValue(observedCommand.get("exchange"), "").toUpperCase();
            if (!Objects.equals(expectedAction, observedAction)) {
                reasons.add("actionMismatch expected=" + expectedAction + ",observed=" + observedAction);
            }
            if (!Objects.equals(expectedExchange, observedExchange)) {
                reasons.add("exchangeMismatch expected=" + expectedExchange + ",observed=" + observedExchange);
            }
            if (plan.forceLoadShedding() && !(loadSheddingActive || ingressLoadSheddingActive)) {
                reasons.add("loadSheddingNotActive");
            }
            if (plan.pauseExchange() && !observedActiveSymbols.isEmpty()) {
                reasons.add("exchangeStillActive activeSymbols=" + observedActiveSymbols);
            }
            for (String symbol : expectedSuppressedSymbols) {
                if (observedActiveSymbols.contains(symbol)) {
                    reasons.add("suppressedSymbolStillActive=" + symbol);
                }
            }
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
                sanitizeObservedCommand(observedCommand),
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
                plan == null ? "" : stringValue(plan.exchange(), "").toUpperCase(),
                plan == null ? List.of() : normalizeSymbols(plan.suppressedSymbols()),
                List.of(),
                Map.of(),
                List.of("collectorUnavailable=" + stringValue(reason, "unknown")),
                evaluatedAt);
    }

    private List<String> activeSymbolsForExchange(Map<String, Object> collectorStatus, String exchange) {
        if (exchange == null || exchange.isBlank()) {
            return List.of();
        }
        Object value = switch (exchange.toUpperCase()) {
            case "BINANCE" -> collectorStatus.get("activeBinanceSymbols");
            case "OKX" -> collectorStatus.get("activeOkxSymbols");
            case "BYBIT" -> collectorStatus.get("activeBybitSymbols");
            default -> List.of();
        };
        return normalizeSymbols(toStringList(value));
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

    private Map<String, Object> sanitizeObservedCommand(Map<String, Object> command) {
        if (command.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("active", toBoolean(command.get("active")));
        payload.put("action", stringValue(command.get("action"), "NONE"));
        payload.put("scope", stringValue(command.get("scope"), "NONE"));
        payload.put("exchange", stringValue(command.get("exchange"), "").toUpperCase());
        payload.put("suppressedSymbols", normalizeSymbols(toStringList(command.get("suppressedSymbols"))));
        payload.put("forceLoadShedding", toBoolean(command.get("forceLoadShedding")));
        payload.put("pauseExchange", toBoolean(command.get("pauseExchange")));
        payload.put("reason", stringValue(command.get("reason"), ""));
        payload.put("incidentStatus", stringValue(command.get("incidentStatus"), ""));
        payload.put("incidentLifecycleStatus", stringValue(command.get("incidentLifecycleStatus"), ""));
        payload.put("expireAt", MonitoringUtils.toLong(command.get("expireAt")));
        payload.put("updatedAt", MonitoringUtils.toLong(command.get("updatedAt")));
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
