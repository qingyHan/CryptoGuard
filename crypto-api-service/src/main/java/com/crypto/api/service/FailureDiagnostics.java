package com.crypto.api.service;

final class FailureDiagnostics {

    private FailureDiagnostics() {
    }

    static String exceptionType(Throwable failure) {
        return failure == null ? "UnknownFailure" : failure.getClass().getSimpleName();
    }
}
