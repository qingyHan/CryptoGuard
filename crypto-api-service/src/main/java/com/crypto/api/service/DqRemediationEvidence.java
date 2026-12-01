package com.crypto.api.service;

import java.util.Objects;

/** 证据资格决定措施是否可更新；描述文字不参与控制分支。 */
public record DqRemediationEvidence(Pressure pressure, Targets targets, String exchange) {
    public enum Pressure { ACTIVE, INACTIVE, UNKNOWN, DISABLED }
    public enum Targets { OBSERVED, EMPTY, UNAVAILABLE, NOT_REQUIRED }

    public DqRemediationEvidence {
        Objects.requireNonNull(pressure, "Pressure qualification is required");
        Objects.requireNonNull(targets, "Target qualification is required");
        Objects.requireNonNull(exchange, "Evidence exchange is required");
        if (targets == Targets.OBSERVED && exchange.isBlank()) {
            throw new IllegalArgumentException("Observed automatic targets require an exchange");
        }
    }

    public boolean pending() {
        return pressure == Pressure.UNKNOWN
                || (pressure == Pressure.ACTIVE && (targets == Targets.EMPTY || targets == Targets.UNAVAILABLE));
    }
}
