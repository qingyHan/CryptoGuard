package com.crypto.collector.service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * Collector load-shedding decisions kept outside the WebSocket orchestrator so
 * pressure-window rules can be tested and changed without touching connection lifecycle code.
 */
final class CollectorLoadSheddingPolicy {

    private CollectorLoadSheddingPolicy() {
    }

    static List<String> selectSymbols(List<String> configuredSymbols, List<String> coreSymbols) {
        if (configuredSymbols == null || configuredSymbols.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> selected = new LinkedHashSet<>();
        Set<String> configured = new LinkedHashSet<>(configuredSymbols);
        if (coreSymbols != null) {
            for (String coreSymbol : coreSymbols) {
                if (configured.contains(coreSymbol)) {
                    selected.add(coreSymbol);
                }
            }
        }
        if (selected.isEmpty()) {
            selected.add(configuredSymbols.get(0));
        }
        return List.copyOf(selected);
    }

    static List<String> applyDqSuppression(
            List<String> configuredSymbols,
            DqRemediationCommand remediationPlan,
            String exchange,
            Function<String, String> stdResolver) {
        List<String> configured = configuredSymbols == null ? List.of() : configuredSymbols;
        if (remediationPlan == null
                || !remediationPlan.active()
                || exchange == null
                || !exchange.equalsIgnoreCase(remediationPlan.exchange())) {
            return List.copyOf(configured);
        }
        if (remediationPlan.pauseExchange()) {
            return List.of();
        }
        if (remediationPlan.suppressedSymbols().isEmpty()) {
            return List.copyOf(configured);
        }

        LinkedHashSet<String> suppressed = new LinkedHashSet<>();
        for (String symbol : remediationPlan.suppressedSymbols()) {
            String normalized = BinanceEndpointManager.normalizeToStdSymbol(symbol);
            if (normalized != null && !normalized.isBlank()) {
                suppressed.add(normalized);
            }
        }

        List<String> filtered = new ArrayList<>();
        for (String symbol : configured) {
            String resolved = stdResolver == null ? null : stdResolver.apply(symbol);
            String normalizedStd = BinanceEndpointManager.normalizeToStdSymbol(resolved);
            if (normalizedStd == null || !suppressed.contains(normalizedStd)) {
                filtered.add(symbol);
            }
        }
        return List.copyOf(filtered);
    }

    static LoadProfilePlan planLoadProfile(
            List<String> configuredOkxSymbols,
            List<String> configuredBinanceSymbols,
            List<String> configuredBybitSymbols,
            DqRemediationCommand remediationPlan,
            LoadSheddingDecision decision,
            boolean currentIngressLoadSheddingActive,
            List<String> okxCoreSymbols,
            List<String> binanceCoreSymbols,
            List<String> bybitCoreSymbols,
            Function<String, String> binanceStdResolver) {
        DqRemediationCommand remediation = remediationPlan == null
                ? DqRemediationCommand.inactive("missing-plan")
                : remediationPlan;
        boolean nextIngressLoadSheddingActive = currentIngressLoadSheddingActive;
        if (decision != null && decision.action() == LoadSheddingAction.ACTIVATE_REDUCED) {
            nextIngressLoadSheddingActive = true;
        } else if (decision != null && decision.action() == LoadSheddingAction.RESTORE_FULL) {
            nextIngressLoadSheddingActive = false;
        }

        List<String> nextOkxSymbols = applyDqSuppression(
                configuredOkxSymbols,
                remediation,
                "OKX",
                Function.identity());
        List<String> nextBinanceSymbols = applyDqSuppression(
                configuredBinanceSymbols,
                remediation,
                "BINANCE",
                binanceStdResolver);
        List<String> nextBybitSymbols = applyDqSuppression(
                configuredBybitSymbols,
                remediation,
                "BYBIT",
                BinanceEndpointManager::normalizeToStdSymbol);

        boolean effectiveLoadShedding = nextIngressLoadSheddingActive || remediation.forceLoadShedding();
        if (effectiveLoadShedding) {
            nextOkxSymbols = selectSymbols(nextOkxSymbols, okxCoreSymbols);
            nextBinanceSymbols = selectSymbols(nextBinanceSymbols, binanceCoreSymbols);
            nextBybitSymbols = selectSymbols(nextBybitSymbols, bybitCoreSymbols);
        }

        return new LoadProfilePlan(
                nextOkxSymbols,
                nextBinanceSymbols,
                nextBybitSymbols,
                effectiveLoadShedding,
                nextIngressLoadSheddingActive,
                buildLoadProfileReason(decision, remediation, nextIngressLoadSheddingActive, effectiveLoadShedding));
    }

    private static String buildLoadProfileReason(
            LoadSheddingDecision decision,
            DqRemediationCommand remediationPlan,
            boolean ingressLoadShedding,
            boolean effectiveLoadShedding) {
        List<String> reasons = new ArrayList<>();
        if (remediationPlan != null && remediationPlan.active()) {
            reasons.add("dq_remediation:" + remediationPlan.action().toLowerCase());
            if (!remediationPlan.exchange().isBlank()) {
                reasons.add("exchange=" + remediationPlan.exchange());
            }
            if (!remediationPlan.reason().isBlank()) {
                reasons.add(remediationPlan.reason());
            }
        }
        if (ingressLoadShedding && decision != null) {
            reasons.add("ingress:" + decision.reason());
        } else if (!effectiveLoadShedding && decision != null) {
            reasons.add(decision.reason());
        }
        return reasons.isEmpty() ? "steady" : String.join(",", reasons);
    }

    static LoadSheddingDecision evaluateTransition(
            boolean enabled,
            boolean currentlyActive,
            boolean pressureMode,
            long nowMs,
            long pressureSinceMs,
            long recoverySinceMs,
            long activationMs,
            long recoveryMs) {
        if (!enabled) {
            return new LoadSheddingDecision(
                    0L,
                    nowMs,
                    currentlyActive ? LoadSheddingAction.RESTORE_FULL : LoadSheddingAction.NOOP,
                    "disabled");
        }

        if (pressureMode) {
            long nextPressureSince = pressureSinceMs <= 0L ? nowMs : pressureSinceMs;
            boolean shouldActivate = !currentlyActive && (nowMs - nextPressureSince) >= Math.max(1_000L, activationMs);
            return new LoadSheddingDecision(
                    nextPressureSince,
                    0L,
                    shouldActivate ? LoadSheddingAction.ACTIVATE_REDUCED : LoadSheddingAction.NOOP,
                    "ingress_pressure");
        }

        long nextRecoverySince = recoverySinceMs <= 0L ? nowMs : recoverySinceMs;
        boolean shouldRecover = currentlyActive && (nowMs - nextRecoverySince) >= Math.max(5_000L, recoveryMs);
        return new LoadSheddingDecision(
                0L,
                nextRecoverySince,
                shouldRecover ? LoadSheddingAction.RESTORE_FULL : LoadSheddingAction.NOOP,
                "pressure_recovered");
    }

    enum LoadSheddingAction {
        NOOP,
        ACTIVATE_REDUCED,
        RESTORE_FULL
    }

    record LoadSheddingDecision(
            long nextPressureSinceMs,
            long nextRecoverySinceMs,
            LoadSheddingAction action,
            String reason) {
    }

    record LoadProfilePlan(
            List<String> okxSymbols,
            List<String> binanceSymbols,
            List<String> bybitSymbols,
            boolean loadSheddingActive,
            boolean ingressLoadSheddingActive,
            String reason) {
    }
}
