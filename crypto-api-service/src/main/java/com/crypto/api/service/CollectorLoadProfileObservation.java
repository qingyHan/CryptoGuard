package com.crypto.api.service;

import com.crypto.common.control.DqControlStateJson;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Locale;
import java.util.Objects;

/** 采集订阅的应用回执：回滚后一致，不代表新目标已执行。 */
record CollectorLoadProfileObservation(Outcome outcome, boolean runtimeConsistent, boolean desiredApplied,
        String originalFailureStage, String rollbackFailureStage, long observedAt) {
    enum Outcome {
        @JsonProperty("never_applied") NEVER_APPLIED,
        @JsonProperty("applying") APPLYING,
        @JsonProperty("unchanged") UNCHANGED,
        @JsonProperty("applied") APPLIED,
        @JsonProperty("rolled_back") ROLLED_BACK,
        @JsonProperty("rollback_failed") ROLLBACK_FAILED,
        @JsonProperty("failed") FAILED,
        @JsonProperty("unknown") UNKNOWN;

        String wireValue() { return name().toLowerCase(Locale.ROOT); }
    }

    CollectorLoadProfileObservation {
        Objects.requireNonNull(outcome, "Application outcome is required");
        Objects.requireNonNull(originalFailureStage, "Original failure stage is required");
        Objects.requireNonNull(rollbackFailureStage, "Rollback failure stage is required");
        if (observedAt < 0L) throw new IllegalArgumentException("Application time cannot be negative");
    }

    static CollectorLoadProfileObservation read(Object value) {
        try {
            return DqControlStateJson.read(DqControlStateJson.write(value), CollectorLoadProfileObservation.class);
        } catch (IllegalArgumentException exception) {
            return new CollectorLoadProfileObservation(Outcome.UNKNOWN, false, false, "", "", 0L);
        }
    }

    boolean confirms(long now, long commandObservedAt) {
        return (outcome == Outcome.APPLIED || outcome == Outcome.UNCHANGED)
                && runtimeConsistent && desiredApplied && observedAt > 0L
                && observedAt <= now && observedAt >= commandObservedAt;
    }
}
