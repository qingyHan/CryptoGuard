package com.crypto.collector.service;

import com.crypto.common.utils.JsonUtil;
import com.crypto.common.control.DqRemediationControl;
import com.crypto.common.control.DqRemediationMeasure;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 合格控制的合成输入；畸形输入回归直接构造载荷，不经过本夹具。 */
final class DqRemediationFixtures {
    private DqRemediationFixtures() {}

    static Map<String, Object> complete(Map<String, Object> fields) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("active", true);
        payload.put("action", "SUPPRESS_SYMBOLS");
        payload.put("scope", "SYMBOL");
        payload.put("exchange", "BINANCE");
        payload.put("suppressedSymbols", List.of("BTC-USDT"));
        payload.put("forceLoadShedding", false);
        payload.put("pauseExchange", false);
        payload.put("reason", "synthetic containment");
        payload.put("incidentStatus", "WATCH");
        payload.put("expireAt", 60_000L);
        payload.put("updatedAt", 1_000L);
        payload.putAll(fields);
        long issuedAt = ((Number) payload.get("updatedAt")).longValue();
        long expireAt = ((Number) payload.get("expireAt")).longValue();
        List<DqRemediationMeasure> measures = new ArrayList<>();
        if (Boolean.TRUE.equals(payload.get("active"))) {
            Object targets = payload.get("suppressedSymbols");
            if (!(targets instanceof List<?> values) || values.stream().anyMatch(value -> !(value instanceof String))) {
                throw new IllegalArgumentException("Synthetic targets require strings");
            }
            List<String> symbols = values.stream().map(String.class::cast).toList();
            if (!symbols.isEmpty()) measures.add(new DqRemediationMeasure(DqRemediationMeasure.Kind.SUPPRESS_SYMBOLS,
                    (String) payload.get("exchange"), symbols, issuedAt, expireAt));
            if (Boolean.TRUE.equals(payload.get("forceLoadShedding"))) measures.add(new DqRemediationMeasure(
                    DqRemediationMeasure.Kind.REDUCE_LOAD, "", List.of(), issuedAt, expireAt));
            if (Boolean.TRUE.equals(payload.get("pauseExchange"))) measures.add(new DqRemediationMeasure(
                    DqRemediationMeasure.Kind.PAUSE_EXCHANGE, (String) payload.get("exchange"), List.of(), issuedAt, expireAt));
        }
        Map<String, Object> result = new LinkedHashMap<>(new DqRemediationControl(2, measures,
                (String) payload.get("reason"), (String) payload.get("incidentStatus"), issuedAt, issuedAt, expireAt).toMap());
        if (payload.containsKey("incidentLifecycleStatus")) result.put("incidentLifecycleStatus", payload.get("incidentLifecycleStatus"));
        return result;
    }

    static String json(Map<String, Object> fields) {
        return JsonUtil.toJson(complete(fields));
    }
}
