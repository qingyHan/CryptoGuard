package com.crypto.api.cognition.sidecar;

import com.crypto.api.cognition.sidecar.CognitionPyClient.CognitionPyException;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Cognition 路由器 — Python Sidecar First / Java Fallback
 * <p>
 * 所有 cognition 类请求统一经此入口路由。逻辑：
 * <ol>
 *   <li>若 {@code cognition.py.enabled=true} 且 Python 端健康，转发到 Python sidecar</li>
 *   <li>Python 失败（超时/5xx）→ 走 Java fallback（如果调用方提供了 fallback）</li>
 *   <li>circuit breaker：连续 5 次 Python 失败 → 1min 内全部走 Java fallback</li>
 * </ol>
 * </p>
 *
 * @author Qingyang Han
 * @since 3.0.0
 */
@Slf4j
@Component
public class CognitionRouter {

    private final CognitionPyClient pyClient;
    private final boolean primaryEnabled;

    /** 简易熔断器状态 */
    private final AtomicLong consecutiveFailures = new AtomicLong(0);
    private final AtomicLong openedAtMs = new AtomicLong(0);
    private final AtomicBoolean breakerOpen = new AtomicBoolean(false);
    private static final long FAILURE_THRESHOLD = 5;
    private static final long OPEN_DURATION_MS = 60_000L;

    public CognitionRouter(
            CognitionPyClient pyClient,
            @Value("${cognition.py.enabled:true}") boolean primaryEnabled) {
        this.pyClient = pyClient;
        this.primaryEnabled = primaryEnabled;
    }

    /**
     * 转发到 Python sidecar；失败时使用 javaFallback。
     *
     * @param path       Python 端 URL path
     * @param body       请求体（Jackson 序列化）
     * @param responseType Python 响应反序列化目标类型
     * @param javaFallback 当 Python 不可用时的 Java 实现路径；返回与 responseType 同型对象
     * @return 路由结果
     */
    public <T> RouteResult<T> routePost(
            String path,
            Object body,
            Class<T> responseType,
            Supplier<T> javaFallback) {
        // 1) 检查路由策略
        if (!primaryEnabled) {
            return runJavaFallback(path, javaFallback, "py_disabled");
        }
        if (isBreakerOpen()) {
            return runJavaFallback(path, javaFallback, "circuit_breaker_open");
        }

        // 2) 尝试 Python
        try {
            T result = pyClient.post(path, body, responseType);
            onSuccess();
            return RouteResult.<T>builder().value(result).source("py").build();
        } catch (CognitionPyException e) {
            onFailure();
            log.warn("Cognition-py call {} failed (status={}), falling back to Java: {}",
                    e.getPath(), e.getStatusCode(), e.getMessage());
            return runJavaFallback(path, javaFallback, "py_error:" + e.getStatusCode());
        }
    }

    /** 只回 JsonNode 的转发（不要求 DTO 类型） */
    public RouteResult<JsonNode> routePostJson(
            String path,
            Object body,
            Supplier<JsonNode> javaFallback) {
        if (!primaryEnabled) {
            return runJavaFallbackJson(path, javaFallback, "py_disabled");
        }
        if (isBreakerOpen()) {
            return runJavaFallbackJson(path, javaFallback, "circuit_breaker_open");
        }
        try {
            JsonNode node = pyClient.post(path, body);
            onSuccess();
            return RouteResult.<JsonNode>builder().value(node).source("py").build();
        } catch (CognitionPyException e) {
            onFailure();
            log.warn("Cognition-py JSON call {} failed: {}", e.getPath(), e.getMessage());
            return runJavaFallbackJson(path, javaFallback, "py_error:" + e.getStatusCode());
        }
    }

    public boolean isPrimaryEnabled() {
        return primaryEnabled;
    }

    public boolean isBreakerOpen() {
        if (!breakerOpen.get()) return false;
        long openedAt = openedAtMs.get();
        if (System.currentTimeMillis() - openedAt > OPEN_DURATION_MS) {
            // half-open: 允许下一次尝试
            breakerOpen.set(false);
            consecutiveFailures.set(0);
            log.info("Cognition-py circuit breaker half-open");
            return false;
        }
        return true;
    }

    private void onSuccess() {
        consecutiveFailures.set(0);
        if (breakerOpen.get()) {
            breakerOpen.set(false);
            log.info("Cognition-py circuit breaker closed (success after open)");
        }
    }

    private void onFailure() {
        long n = consecutiveFailures.incrementAndGet();
        if (n >= FAILURE_THRESHOLD && breakerOpen.compareAndSet(false, true)) {
            openedAtMs.set(System.currentTimeMillis());
            log.warn("Cognition-py circuit breaker OPEN (consecutive failures = {})", n);
        }
    }

    private <T> RouteResult<T> runJavaFallback(String path, Supplier<T> javaFallback, String reason) {
        if (javaFallback == null) {
            return RouteResult.<T>builder().value(null).source("py").error(reason).build();
        }
        try {
            T r = javaFallback.get();
            return RouteResult.<T>builder().value(r).source("java").fallbackReason(reason).build();
        } catch (Exception e) {
            log.error("Java fallback for {} also failed: {}", path, e.getMessage(), e);
            return RouteResult.<T>builder().value(null).source("java").error("java_also_failed:" + e.getMessage()).build();
        }
    }

    private RouteResult<JsonNode> runJavaFallbackJson(String path, Supplier<JsonNode> javaFallback, String reason) {
        if (javaFallback == null) {
            return RouteResult.<JsonNode>builder().value(null).source("py").error(reason).build();
        }
        try {
            JsonNode r = javaFallback.get();
            return RouteResult.<JsonNode>builder().value(r).source("java").fallbackReason(reason).build();
        } catch (Exception e) {
            log.error("Java JSON fallback for {} also failed: {}", path, e.getMessage(), e);
            return RouteResult.<JsonNode>builder().value(null).source("java").error("java_also_failed:" + e.getMessage()).build();
        }
    }

    /** 路由结果包装 */
    public static class RouteResult<T> {
        private final T value;
        private final String source;          // "py" | "java"
        private final String fallbackReason;  // 走 java fallback 时的原因
        private final String error;           // 全失败时的错误

        private RouteResult(Builder<T> b) {
            this.value = b.value;
            this.source = b.source;
            this.fallbackReason = b.fallbackReason;
            this.error = b.error;
        }

        public T getValue() { return value; }
        public String getSource() { return source; }
        public String getFallbackReason() { return fallbackReason; }
        public String getError() { return error; }
        public boolean isPyServed() { return "py".equals(source) && error == null; }
        public boolean isJavaFallback() { return "java".equals(source); }
        public boolean isFailed() { return value == null && error != null; }

        public static <T> Builder<T> builder() {
            return new Builder<>();
        }

        public static class Builder<T> {
            private T value;
            private String source = "py";
            private String fallbackReason;
            private String error;

            public Builder<T> value(T v) { this.value = v; return this; }
            public Builder<T> source(String s) { this.source = s; return this; }
            public Builder<T> fallbackReason(String r) { this.fallbackReason = r; return this; }
            public Builder<T> error(String e) { this.error = e; return this; }

            public RouteResult<T> build() { return new RouteResult<>(this); }
        }
    }
}
