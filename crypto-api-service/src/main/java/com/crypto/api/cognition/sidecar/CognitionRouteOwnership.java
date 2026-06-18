package com.crypto.api.cognition.sidecar;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Cognition public route ownership registry.
 * <p>
 * This is a small contract guard for P3: every public {@code /api/cognition/**}
 * route must say whether the behavior is owned by Python, Java fallback, or
 * Java-only control plane code. It keeps Agent reasoning ownership explicit and
 * prevents conversation routes from drifting back into Java implementations.
 * </p>
 */
public final class CognitionRouteOwnership {

    private static final Map<String, Policy> POLICIES = buildPolicies();

    private CognitionRouteOwnership() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated");
    }

    public static Optional<Policy> find(String javaPath) {
        return Optional.ofNullable(POLICIES.get(javaPath));
    }

    public static Policy require(String javaPath) {
        return find(javaPath)
                .orElseThrow(() -> new IllegalArgumentException("Missing cognition route ownership: " + javaPath));
    }

    public enum Owner {
        PYTHON_PRIMARY,
        JAVA_FALLBACK,
        JAVA_ONLY
    }

    public record Policy(
            String javaPath,
            Owner owner,
            String pythonPath,
            boolean javaFallbackAllowed,
            String fallbackReason
    ) {
        public Policy {
            if (javaPath == null || javaPath.isBlank()) {
                throw new IllegalArgumentException("javaPath is required");
            }
            if (owner == Owner.PYTHON_PRIMARY && (pythonPath == null || pythonPath.isBlank())) {
                throw new IllegalArgumentException("pythonPath is required for Python-owned routes");
            }
            if (owner == Owner.JAVA_ONLY && pythonPath != null) {
                throw new IllegalArgumentException("Java-only routes must not declare a Python path");
            }
            if (javaFallbackAllowed && (fallbackReason == null || fallbackReason.isBlank())) {
                throw new IllegalArgumentException("fallbackReason is required when Java fallback is allowed");
            }
        }

        public String pythonPath(Map<String, String> pathVariables) {
            if (pythonPath == null) {
                throw new IllegalStateException("Route has no Python sidecar path: " + javaPath);
            }
            String resolved = pythonPath;
            if (pathVariables != null) {
                for (Map.Entry<String, String> entry : pathVariables.entrySet()) {
                    resolved = resolved.replace("{" + entry.getKey() + "}", entry.getValue());
                }
            }
            if (resolved.matches(".*\\{[^/]+}.*")) {
                throw new IllegalArgumentException("Missing Python path variable for route: " + javaPath);
            }
            return resolved;
        }
    }

    private static Map<String, Policy> buildPolicies() {
        Map<String, Policy> policies = new LinkedHashMap<>();

        pythonPrimary(policies, "/api/cognition/chat", "/api/cognition/agent/chat");
        pythonPrimary(policies, "/api/cognition/chat/sessions", "/api/cognition/agent/sessions");
        pythonPrimary(policies,
                "/api/cognition/chat/sessions/{sessionId}/messages",
                "/api/cognition/agent/sessions/{sessionId}/messages");
        pythonPrimary(policies,
                "/api/cognition/chat/sessions/{sessionId}",
                "/api/cognition/agent/sessions/{sessionId}");

        javaFallback(policies,
                "/api/cognition/why/{alertId}",
                "/api/cognition/why/analyze",
                "legacy Java WhyEngine template fallback remains available when Python is unavailable");
        javaFallback(policies,
                "/api/cognition/cep/compile",
                "/api/cognition/cep/compile",
                "deterministic Java CEP parser fallback remains available when Python is unavailable");
        javaFallback(policies,
                "/api/cognition/ops/diagnose",
                "/api/cognition/ops/diagnose",
                "Java rule fallback remains available for ops diagnosis");
        javaFallback(policies,
                "/api/cognition/report/monthly",
                "/api/cognition/review/monthly",
                "Java template report fallback remains available when Python is unavailable");

        javaOnly(policies, "/api/cognition/feedback");
        javaOnly(policies, "/api/cognition/kpi");
        javaOnly(policies, "/api/cognition/kpi/event");
        javaOnly(policies, "/api/cognition/cep/dryrun");
        javaOnly(policies, "/api/cognition/sandbox/replay");
        javaOnly(policies, "/api/cognition/sandbox/share");
        javaOnly(policies, "/api/cognition/sandbox/gallery");
        javaOnly(policies, "/api/cognition/sandbox/gallery/{id}/like");
        javaOnly(policies, "/api/cognition/diagnose");
        javaOnly(policies, "/api/cognition/model/drift-check");
        javaOnly(policies, "/api/cognition/model/retrain");
        javaOnly(policies, "/api/cognition/scaling/suggestions");
        javaOnly(policies, "/api/cognition/dashboard/save");
        javaOnly(policies, "/api/cognition/dashboard/load/{id}");
        javaOnly(policies, "/api/cognition/dashboard/share");
        javaOnly(policies, "/api/cognition/dashboard/share/{shareCode}");
        javaOnly(policies, "/api/cognition/dashboard/gallery");

        return Map.copyOf(policies);
    }

    private static void pythonPrimary(Map<String, Policy> policies, String javaPath, String pythonPath) {
        put(policies, new Policy(javaPath, Owner.PYTHON_PRIMARY, pythonPath, false, ""));
    }

    private static void javaFallback(
            Map<String, Policy> policies,
            String javaPath,
            String pythonPath,
            String reason) {
        put(policies, new Policy(javaPath, Owner.JAVA_FALLBACK, pythonPath, true, reason));
    }

    private static void javaOnly(Map<String, Policy> policies, String javaPath) {
        put(policies, new Policy(javaPath, Owner.JAVA_ONLY, null, false, ""));
    }

    private static void put(Map<String, Policy> policies, Policy policy) {
        if (policies.put(policy.javaPath(), policy) != null) {
            throw new IllegalStateException("Duplicate cognition route ownership: " + policy.javaPath());
        }
    }
}
