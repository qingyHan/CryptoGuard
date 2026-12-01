package com.crypto.common.control;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** 执行仅依据逐项措施；汇总字段是显示投影，不决定作用范围或期限。 */
public record DqRemediationControl(
        int protocolVersion,
        List<DqRemediationMeasure> measures,
        String reason,
        String incidentStatus,
        long updatedAt,
        long evaluatedAt,
        long expireAt) {
    public static final int PROTOCOL_VERSION = 2;

    public enum Action {
        NONE, SUPPRESS_SYMBOLS, REDUCE_LOAD, REDUCE_LOAD_AND_SUPPRESS_SYMBOLS,
        PAUSE_EXCHANGE, PAUSE_EXCHANGE_AND_REDUCE_LOAD
    }
    public enum Scope { NONE, SYMBOL, EXCHANGE, GLOBAL, MULTIPLE }

    public DqRemediationControl {
        if (protocolVersion != PROTOCOL_VERSION || measures == null || reason == null || incidentStatus == null
                || updatedAt < 0L || evaluatedAt < updatedAt || expireAt < 0L
                || measures.stream().anyMatch(measure -> measure == null || measure.issuedAt() > evaluatedAt
                        || !measure.isLive(evaluatedAt))) {
            throw new IllegalArgumentException("DQ control requires a supported complete measure snapshot");
        }
        measures = List.copyOf(measures);
        if (measures.stream().map(DqRemediationMeasure::key).distinct().count() != measures.size()) {
            throw new IllegalArgumentException("DQ control requires one measure per kind and scope");
        }
        if (!measures.isEmpty()) {
            requireLifetime(true, updatedAt, expireAt);
            if (measures.stream().mapToLong(DqRemediationMeasure::expireAt).max().orElseThrow() != expireAt) {
                throw new IllegalArgumentException("DQ control expiry must equal the latest measure expiry");
            }
        }
    }

    public DqRemediationControl effectiveAt(long now) {
        if (evaluatedAt > now) throw new IllegalArgumentException("DQ control observation cannot come from the future");
        return new DqRemediationControl(protocolVersion, measures.stream().filter(measure -> measure.isLive(now)).toList(),
                reason, incidentStatus, updatedAt, now, expireAt);
    }

    public boolean active() {
        return !measures.isEmpty();
    }

    public boolean forceLoadShedding() {
        return measures.stream().anyMatch(measure -> measure.kind() == DqRemediationMeasure.Kind.REDUCE_LOAD);
    }

    public boolean pauseExchange() {
        return measures.stream().anyMatch(measure -> measure.kind() == DqRemediationMeasure.Kind.PAUSE_EXCHANGE);
    }

    public boolean pauses(String exchange) {
        return measures.stream().anyMatch(measure -> measure.kind() == DqRemediationMeasure.Kind.PAUSE_EXCHANGE
                && measure.appliesTo(exchange));
    }

    public List<String> suppressedSymbolsFor(String exchange) {
        return measures.stream().filter(measure -> measure.kind() == DqRemediationMeasure.Kind.SUPPRESS_SYMBOLS
                        && measure.appliesTo(exchange))
                .flatMap(measure -> measure.suppressedSymbols().stream()).distinct().toList();
    }

    public List<String> suppressedSymbols() {
        return measures.stream().flatMap(measure -> measure.suppressedSymbols().stream()).distinct().toList();
    }

    public Action action() {
        if (pauseExchange()) return forceLoadShedding() ? Action.PAUSE_EXCHANGE_AND_REDUCE_LOAD : Action.PAUSE_EXCHANGE;
        if (forceLoadShedding()) return suppressedSymbols().isEmpty() ? Action.REDUCE_LOAD : Action.REDUCE_LOAD_AND_SUPPRESS_SYMBOLS;
        return active() ? Action.SUPPRESS_SYMBOLS : Action.NONE;
    }

    public Scope scope() {
        if (!active()) return Scope.NONE;
        if (forceLoadShedding()) return measures.size() == 1 ? Scope.GLOBAL : Scope.MULTIPLE;
        if (targetExchanges().size() > 1) return Scope.MULTIPLE;
        return pauseExchange() ? Scope.EXCHANGE : Scope.SYMBOL;
    }

    public String exchange() {
        List<String> exchanges = targetExchanges();
        return exchanges.size() == 1 && scope() != Scope.MULTIPLE ? exchanges.getFirst() : "";
    }

    private List<String> targetExchanges() {
        return measures.stream().filter(measure -> measure.kind() != DqRemediationMeasure.Kind.REDUCE_LOAD)
                .map(DqRemediationMeasure::exchange).distinct().toList();
    }

    public long ttlMs() {
        return active() ? Math.max(0L, expireAt - evaluatedAt) : 0L;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("protocolVersion", protocolVersion);
        payload.put("measures", measures);
        payload.put("active", active());
        payload.put("action", action().name());
        payload.put("scope", scope().name());
        payload.put("exchange", exchange());
        payload.put("suppressedSymbols", suppressedSymbols());
        payload.put("suppressedSymbolCount", new LinkedHashSet<>(suppressedSymbols()).size());
        payload.put("forceLoadShedding", forceLoadShedding());
        payload.put("pauseExchange", pauseExchange());
        payload.put("reason", reason);
        payload.put("incidentStatus", incidentStatus);
        payload.put("updatedAt", updatedAt);
        payload.put("evaluatedAt", evaluatedAt);
        payload.put("expireAt", expireAt);
        payload.put("ttlMs", ttlMs());
        return payload;
    }

    public static void requireLifetime(boolean active, long updatedAt, long expireAt) {
        if (updatedAt < 0L || expireAt < 0L || (active && (expireAt <= 0L || expireAt <= updatedAt))) {
            throw new IllegalArgumentException("DQ control requires a finite ordered lifetime");
        }
    }

    public static boolean matchesAction(Action action, boolean forceLoadShedding, boolean pauseExchange) {
        return switch (action) {
            case NONE -> false;
            case SUPPRESS_SYMBOLS -> !forceLoadShedding && !pauseExchange;
            case REDUCE_LOAD, REDUCE_LOAD_AND_SUPPRESS_SYMBOLS -> forceLoadShedding && !pauseExchange;
            case PAUSE_EXCHANGE -> !forceLoadShedding && pauseExchange;
            case PAUSE_EXCHANGE_AND_REDUCE_LOAD -> forceLoadShedding && pauseExchange;
        };
    }
}
