package com.crypto.api.dto;

import java.util.List;

/** Qualification for a bounded read of an audit history. */
public record AuditHistory<T>(Status status, List<T> items) {
    public AuditHistory {
        items = List.copyOf(items);
    }

    public enum Status {
        AVAILABLE,
        PARTIAL,
        EMPTY,
        UNAVAILABLE,
        NOT_APPLICABLE
    }

    public static <T> AuditHistory<T> observed(List<T> items) {
        return new AuditHistory<>(items.isEmpty() ? Status.EMPTY : Status.AVAILABLE, items);
    }

    public static <T> AuditHistory<T> incomplete(List<T> items) {
        return items.isEmpty() ? unavailable() : new AuditHistory<>(Status.PARTIAL, items);
    }

    public static <T> AuditHistory<T> unavailable() {
        return new AuditHistory<>(Status.UNAVAILABLE, List.of());
    }
}
