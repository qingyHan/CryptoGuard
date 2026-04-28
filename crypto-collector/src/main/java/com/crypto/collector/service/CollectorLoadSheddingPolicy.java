package com.crypto.collector.service;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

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
}
