package com.crypto.collector.service;

import com.crypto.common.utils.MonitoringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Locale;

/**
 * Redis command contract consumed by the collector for DQ incident remediation.
 */
record DqRemediationCommand(
        boolean active,
        String action,
        String scope,
        String exchange,
        List<String> suppressedSymbols,
        boolean forceLoadShedding,
        boolean pauseExchange,
        String reason,
        String incidentStatus,
        String incidentLifecycleStatus,
        long expireAt,
        long updatedAt,
        ReadStatus readStatus) {

    enum ReadStatus { UNOBSERVED, CURRENT, UNAVAILABLE, DISABLED }

    static DqRemediationCommand inactive(String reason) {
        return inactive(reason, ReadStatus.UNOBSERVED);
    }

    static DqRemediationCommand inactive(String reason, ReadStatus readStatus) {
        return new DqRemediationCommand(
                false,
                "NONE",
                "NONE",
                "",
                List.of(),
                false,
                false,
                reason,
                "PASS",
                "CLOSED",
                0L,
                System.currentTimeMillis(),
                readStatus);
    }

    static DqRemediationCommand fromPayload(Map<String, Object> payload, long nowMs) {
        if (payload == null || payload.isEmpty()) {
            return inactive("missing-plan", ReadStatus.CURRENT);
        }
        if (!(payload.get("active") instanceof Boolean requestedActive)) {
            throw new IllegalArgumentException("DQ remediation requires a boolean active flag");
        }
        Long deadline = MonitoringUtils.toNullableLong(payload.get("expireAt"));
        if (requestedActive && (deadline == null || deadline <= 0L)) {
            throw new IllegalArgumentException("Active DQ remediation requires an absolute expiry");
        }
        long expireAt = deadline == null ? 0L : deadline;
        boolean active = requestedActive && expireAt > nowMs;
        return new DqRemediationCommand(
                active,
                stringValue(payload.get("action")),
                stringValue(payload.get("scope")),
                stringValue(payload.get("exchange")).toUpperCase(Locale.ROOT),
                normalizeStdSymbols(toStringList(payload.get("suppressedSymbols"))),
                toBoolean(payload.get("forceLoadShedding")) && active,
                toBoolean(payload.get("pauseExchange")) && active,
                stringValue(payload.get("reason")),
                stringValue(payload.get("incidentStatus")),
                stringValue(payload.get("incidentLifecycleStatus")),
                expireAt,
                MonitoringUtils.toLong(payload.get("updatedAt")),
                ReadStatus.CURRENT);
    }

    DqRemediationCommand afterReadFailure(long nowMs) {
        if (!active || expireAt <= nowMs) return inactive("read-error", ReadStatus.UNAVAILABLE);
        return new DqRemediationCommand(true, action, scope, exchange, suppressedSymbols, forceLoadShedding,
                pauseExchange, reason, incidentStatus, incidentLifecycleStatus, expireAt, updatedAt, ReadStatus.UNAVAILABLE);
    }

    Map<String, Object> toMap() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("active", active);
        payload.put("action", action);
        payload.put("scope", scope);
        payload.put("exchange", exchange);
        payload.put("suppressedSymbols", suppressedSymbols);
        payload.put("suppressedSymbolCount", suppressedSymbols == null ? 0 : suppressedSymbols.size());
        payload.put("forceLoadShedding", forceLoadShedding);
        payload.put("pauseExchange", pauseExchange);
        payload.put("reason", reason);
        payload.put("incidentStatus", incidentStatus);
        payload.put("incidentLifecycleStatus", incidentLifecycleStatus);
        payload.put("expireAt", expireAt);
        payload.put("updatedAt", updatedAt);
        payload.put("readStatus", readStatus.name());
        return payload;
    }

    private static List<String> normalizeStdSymbols(List<String> symbols) {
        if (symbols == null || symbols.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String symbol : symbols) {
            String value = BinanceEndpointManager.normalizeToStdSymbol(symbol);
            if (value != null && !value.isBlank()) {
                normalized.add(value);
            }
        }
        return List.copyOf(normalized);
    }

    private static boolean toBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        return value != null && Boolean.parseBoolean(String.valueOf(value));
    }

    private static String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static List<String> toStringList(Object value) {
        if (value instanceof List<?> list) {
            List<String> values = new ArrayList<>();
            for (Object item : list) {
                String str = stringValue(item);
                if (!str.isBlank()) {
                    values.add(str);
                }
            }
            return values;
        }
        return List.of();
    }
}
