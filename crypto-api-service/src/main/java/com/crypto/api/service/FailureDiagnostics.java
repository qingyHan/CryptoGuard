package com.crypto.api.service;

final class FailureDiagnostics {

    private FailureDiagnostics() {
    }

    static String exceptionType(Throwable failure) {
        return failure == null ? "UnknownFailure" : failure.getClass().getSimpleName();
    }

    static String exceptionMessage(Throwable failure) {
        if (failure == null) {
            return "";
        }
        Throwable root = failure;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String message = root.getMessage();
        if (message == null || message.isBlank()) {
            return "";
        }
        String normalized = message.replaceAll("\\s+", " ").trim();
        // 异常消息可能包含 SQL、序列化载荷或密钥；保留必要运维上下文，但不回显这些值。
        if (normalized.length() > 240
                || normalized.matches("(?is).*\\b(select|insert|update|delete)\\s+.*")
                || normalized.matches("(?is).*\\b(password|token|secret|api[-_]?key)\\b.*")
                || normalized.matches("(?s).*\\{.*\\}.*")) {
            return "[redacted]";
        }
        return normalized;
    }
}
