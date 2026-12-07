package com.crypto.api.cognition.outbound;

import com.crypto.api.cognition.routing.CognitionPrincipalScope;
import com.crypto.cognition.port.outbound.CognitionRequestBudget;
import com.crypto.cognition.port.outbound.CognitionSidecarGateway;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.Flushable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.crypto.Mac;

/**
 * Python Sidecar 的唯一 Java 出站适配器。
 * <p>
 * Java 端通过此客户端把 AI 推理请求转发到 Python AI Sidecar（crypto-cognition-py）。
 * 通讯采用 HTTP/JSON；失败时由应用服务决定是否进入确定性降级路径。
 * </p>
 * <p>
 * 设计原则：
 * <ul>
 *   <li>本类是透明代理，不拥有业务规则或响应修复逻辑；</li>
 *   <li>不缓存，缓存策略由 Python LLM Gateway 统一管理；</li>
 *   <li>不重试，避免对非幂等请求产生重复副作用；</li>
 *   <li>使用低基数路由标签记录成功、失败和禁用结果。</li>
 * </ul>
 * </p>
 *
 */
@Slf4j
@Component
public class CognitionPyClient implements CognitionSidecarGateway {

    private static final TypeReference<Map<String, Object>> STRING_OBJECT_MAP_TYPE = new TypeReference<>() {
    };
    private static final String STREAM_LIFECYCLE_METRIC =
            "cognition.sidecar.stream.lifecycle";
    private static final long DEFAULT_CHAT_TURN_TIMEOUT_MS = 105_000;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final boolean enabled;
    private final Duration timeout;
    private final Duration chatTurnTimeout;
    private final Duration streamHandshakeTimeout;
    private final Duration streamIdleTimeout;
    private final String internalToken;
    private final String principalSigningSecret;
    private final MeterRegistry meterRegistry;

    @SuppressFBWarnings(
            value = "EI_EXPOSE_REP2",
            justification = "ObjectMapper 与 MeterRegistry 是由 Spring 管理并按设计共享的线程安全基础设施")
    @Autowired
    public CognitionPyClient(
            ObjectMapper objectMapper,
            @Value("${cognition.py.base-url:http://crypto-cognition-py:8090}") String baseUrl,
            @Value("${cognition.py.enabled:true}") boolean enabled,
            @Value("${cognition.py.timeout-ms:60000}") long timeoutMs,
            @Value("${cognition.py.chat-turn-timeout-ms:" + DEFAULT_CHAT_TURN_TIMEOUT_MS + "}") long chatTurnTimeoutMs,
            @Value("${cognition.py.stream-handshake-timeout-ms:${cognition.py.timeout-ms:60000}}") long streamHandshakeTimeoutMs,
            @Value("${cognition.py.stream-idle-timeout-ms:180000}") long streamIdleTimeoutMs,
            @Value("${cognition.py.outbound-token:}") String internalToken,
            @Value("${cognition.py.principal-signing-secret:}") String principalSigningSecret,
            MeterRegistry meterRegistry) {
        this.objectMapper = sidecarWireMapper(objectMapper);
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.enabled = enabled;
        this.timeout = CognitionRequestBudget.configuredTimeout(timeoutMs);
        this.chatTurnTimeout = CognitionRequestBudget.configuredTimeout(chatTurnTimeoutMs);
        this.streamHandshakeTimeout = CognitionRequestBudget.configuredTimeout(streamHandshakeTimeoutMs);
        this.streamIdleTimeout = CognitionRequestBudget.configuredTimeout(streamIdleTimeoutMs);
        this.internalToken = internalToken == null ? "" : internalToken;
        this.principalSigningSecret = principalSigningSecret == null ? "" : principalSigningSecret;
        this.meterRegistry = meterRegistry;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    public CognitionPyClient(ObjectMapper objectMapper, String baseUrl, boolean enabled, long timeoutMs,
            long streamHandshakeTimeoutMs, long streamIdleTimeoutMs, String internalToken,
            String principalSigningSecret, MeterRegistry meterRegistry) {
        this(objectMapper, baseUrl, enabled, timeoutMs, DEFAULT_CHAT_TURN_TIMEOUT_MS, streamHandshakeTimeoutMs,
                streamIdleTimeoutMs, internalToken, principalSigningSecret, meterRegistry);
    }

    CognitionPyClient(ObjectMapper objectMapper, String baseUrl, boolean enabled, long timeoutMs,
            String internalToken, MeterRegistry meterRegistry) {
        this(objectMapper, baseUrl, enabled, timeoutMs, timeoutMs, 180_000L, internalToken, "", meterRegistry);
    }

    CognitionPyClient(ObjectMapper objectMapper, String baseUrl, boolean enabled, long timeoutMs,
            long streamIdleTimeoutMs, String internalToken, MeterRegistry meterRegistry) {
        this(objectMapper, baseUrl, enabled, timeoutMs, timeoutMs, streamIdleTimeoutMs, internalToken, "", meterRegistry);
    }

    CognitionPyClient(ObjectMapper objectMapper, String baseUrl, boolean enabled, long timeoutMs,
            String internalToken, String principalSigningSecret, MeterRegistry meterRegistry) {
        this(objectMapper, baseUrl, enabled, timeoutMs, timeoutMs, 180_000L, internalToken,
                principalSigningSecret, meterRegistry);
    }

    public CognitionPyClient(ObjectMapper objectMapper, String baseUrl, boolean enabled, long timeoutMs,
            long streamIdleTimeoutMs, String internalToken, String principalSigningSecret, MeterRegistry meterRegistry) {
        this(objectMapper, baseUrl, enabled, timeoutMs, timeoutMs, streamIdleTimeoutMs, internalToken,
                principalSigningSecret, meterRegistry);
    }

    /**
     * 侧车线上格式：Java 端的 {@code LocalDateTime} 一律表示 UTC 时刻，发出时必须带 {@code Z}。
     *
     * <p>侧车的 Pydantic 契约拒绝不带时区的时间（{@code contracts.py normalize_utc}），Spring 默认的
     * {@code LocalDateTime} 序列化不带偏移量，曾导致 Why 主路径恒为 422 并降级为模板。
     * 只在本客户端的副本上注册，避免改变 REST 响应的全局格式。</p>
     */
    private static ObjectMapper sidecarWireMapper(ObjectMapper base) {
        SimpleModule utc = new SimpleModule("cognition-sidecar-utc");
        utc.addSerializer(LocalDateTime.class, new JsonSerializer<>() {
            @Override
            public void serialize(LocalDateTime value, JsonGenerator gen, SerializerProvider serializers)
                    throws IOException {
                gen.writeString(value.atOffset(ZoneOffset.UTC).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
            }
        });
        return base.copy().registerModule(utc);
    }

    /** 发往侧车的请求体所用的 ObjectMapper（包内可见，供线上格式契约测试使用）。 */
    ObjectMapper wireObjectMapper() {
        return objectMapper;
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** 是否已配置独立的主体上下文签名密钥。生产环境必须为 true。 */
    public boolean isPrincipalSigningConfigured() {
        return !principalSigningSecret.isBlank();
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    /** 健康检查；不抛异常。 */
    public boolean isAlive() {
        if (!enabled) return false;
        try {
            HttpResponse<String> resp = doGet("/health", Duration.ofSeconds(3));
            return resp.statusCode() == 200;
        } catch (Exception e) {
            log.debug("Python Sidecar 健康检查失败: reason={}", e.getClass().getSimpleName());
            return false;
        }
    }

    /** GET 调用；返回原始 JsonNode。 */
    public JsonNode get(String path) throws CognitionPyException {
        return get(path, null);
    }

    /** GET 调用，并可附带经过签名的终端用户上下文。 */
    public JsonNode get(String path, PrincipalContext principalContext) throws CognitionPyException {
        return jsonRequest(path, "GET", null, principalContext);
    }

    /** POST 调用；body 为任意 Java 对象（用 Jackson 序列化）。 */
    public JsonNode post(String path, Object body) throws CognitionPyException {
        return post(path, body, (PrincipalContext) null);
    }

    /** POST 调用，并可附带经过签名的终端用户上下文。 */
    public JsonNode post(String path, Object body, PrincipalContext principalContext)
            throws CognitionPyException {
        return jsonRequest(path, "POST", body, principalContext);
    }

    /**
     * 打开 Sidecar SSE 流。调用方必须把返回流交给 {@link #transferStream};
     * transferStream 在终态统一关闭上游并记录完整生命周期。
     */
    public HttpResponse<InputStream> postStream(String path, Object body) throws CognitionPyException {
        return postStream(path, body, null);
    }

    /** 打开 Sidecar SSE 流，并可附带经过签名的终端用户上下文。 */
    public HttpResponse<InputStream> postStream(String path, Object body, PrincipalContext principalContext)
            throws CognitionPyException {
        ensureEnabled(path, "POST_STREAM");
        try {
            CognitionRequestBudget budget = CognitionRequestBudget.forInvocation(chatTurnTimeout);
            String json = body == null ? "{}" : objectMapper.writeValueAsString(body);
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .header("Content-Type", "application/json")
                    .header("Accept", "text/event-stream")
                    .header("X-Internal-Caller", "crypto-api")
                    .POST(HttpRequest.BodyPublishers.ofString(json));
            if (!internalToken.isBlank()) {
                reqBuilder.header(CognitionRequestBudget.HEADER, budget.wireValue());
            }
            applyAuthenticationHeaders(reqBuilder, principalContext);
            Duration remainingWork = Duration.ofNanos(budget.remainingNanos());
            boolean workLimitsHandshake = remainingWork.compareTo(streamHandshakeTimeout) <= 0;
            HttpResponse<InputStream> response;
            try {
                response = httpClient.send(reqBuilder
                        .timeout(workLimitsHandshake ? remainingWork : streamHandshakeTimeout).build(),
                        HttpResponse.BodyHandlers.ofInputStream());
            } catch (HttpTimeoutException handshakeTimeout) {
                if (workLimitsHandshake && (!(handshakeTimeout instanceof HttpConnectTimeoutException)
                        || remainingWork.compareTo(CONNECT_TIMEOUT) <= 0)) {
                    throw new CognitionRequestBudget.Expired(handshakeTimeout);
                }
                budget.requireTime();
                throw handshakeTimeout;
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                try (InputStream bodyStream = response.body()) {
                    String responseBody = readErrorBodyBounded(bodyStream, 65_536, budget);
                    throw upstreamException(path, response.statusCode(), responseBody,
                            response.headers().firstValue("Retry-After").orElse(null));
                }
            }
            record(path, "POST_STREAM", "accepted");
            return response;
        } catch (CognitionRequestBudget.Expired expired) {
            record(path, "POST_STREAM", "failure");
            throw new CognitionPyException(path, 504, CognitionRequestBudget.DEADLINE_EXCEEDED_CODE, expired);
        } catch (CognitionPyException e) {
            record(path, "POST_STREAM", "failure");
            throw e;
        } catch (Exception e) {
            record(path, "POST_STREAM", "failure");
            throw new CognitionPyException(path, -1, e.getMessage(), e);
        }
    }

    /**
     * 透明复制 Sidecar SSE 字节，并对每次上游读取施加空闲超时。
     * HttpRequest.timeout 只覆盖响应建立，不能约束已经返回的 InputStream。
     */
    public void transferStream(InputStream inputStream, OutputStream outputStream,
                               Flushable downstreamResponse) throws IOException {
        long startedNanos = System.nanoTime();
        String lifecycleOutcome = "failure";
        byte[] buffer = new byte[8192];
        ExecutorService reads = Executors.newVirtualThreadPerTaskExecutor();
        try (inputStream) {
            while (true) {
                Future<Integer> read = reads.submit(() -> inputStream.read(buffer));
                final int count;
                try {
                    count = read.get(streamIdleTimeout.toMillis(), TimeUnit.MILLISECONDS);
                } catch (TimeoutException exception) {
                    lifecycleOutcome = "timeout";
                    read.cancel(true);
                    closeAfterStreamFailure(inputStream, exception);
                    SocketTimeoutException timeoutException =
                            new SocketTimeoutException("Python Sidecar stream idle timeout");
                    timeoutException.initCause(exception);
                    throw timeoutException;
                } catch (InterruptedException exception) {
                    lifecycleOutcome = "interrupted";
                    read.cancel(true);
                    closeAfterStreamFailure(inputStream, exception);
                    Thread.currentThread().interrupt();
                    throw new IOException("Python Sidecar stream interrupted", exception);
                } catch (ExecutionException exception) {
                    lifecycleOutcome = "read_failure";
                    Throwable cause = exception.getCause();
                    if (cause instanceof IOException ioException) {
                        throw ioException;
                    }
                    throw new IOException("Python Sidecar stream read failed", cause);
                }
                if (count < 0) {
                    lifecycleOutcome = "completed";
                    return;
                }
                if (count > 0) {
                    try {
                        outputStream.write(buffer, 0, count);
                        downstreamResponse.flush();
                    } catch (IOException exception) {
                        lifecycleOutcome = "downstream_cancelled";
                        closeAfterStreamFailure(inputStream, exception);
                        throw exception;
                    }
                }
            }
        } catch (IOException exception) {
            if ("completed".equals(lifecycleOutcome)) {
                lifecycleOutcome = "close_failure";
            }
            throw exception;
        } finally {
            reads.shutdownNow();
            recordStreamLifecycle(lifecycleOutcome, startedNanos);
        }
    }

    private String readErrorBodyBounded(InputStream inputStream, int maximumBytes, CognitionRequestBudget budget)
            throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(Math.min(maximumBytes, 8192));
        byte[] buffer = new byte[4096];
        long remainingWorkNanos = budget.remainingNanos();
        boolean workLimitsRead = remainingWorkNanos <= timeout.toNanos();
        long deadlineNanos = System.nanoTime() + Math.min(remainingWorkNanos, timeout.toNanos());
        try (ExecutorService reads = Executors.newVirtualThreadPerTaskExecutor()) {
            while (output.size() < maximumBytes) {
                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0L) {
                    throw errorBodyTimeout(inputStream, workLimitsRead, null);
                }
                Future<Integer> read = reads.submit(() -> inputStream.read(buffer));
                final int count;
                try {
                    count = read.get(remainingNanos, TimeUnit.NANOSECONDS);
                } catch (TimeoutException exception) {
                    read.cancel(true);
                    throw errorBodyTimeout(inputStream, workLimitsRead, exception);
                } catch (InterruptedException exception) {
                    read.cancel(true);
                    closeAfterStreamFailure(inputStream, exception);
                    Thread.currentThread().interrupt();
                    throw new IOException("Python Sidecar error body interrupted", exception);
                } catch (ExecutionException exception) {
                    Throwable cause = exception.getCause();
                    if (cause instanceof IOException ioException) {
                        throw ioException;
                    }
                    throw new IOException("Python Sidecar error body read failed", cause);
                }
                if (count < 0) {
                    break;
                }
                output.write(buffer, 0, Math.min(count, maximumBytes - output.size()));
            }
        }
        return output.toString(StandardCharsets.UTF_8);
    }

    private static SocketTimeoutException errorBodyTimeout(
            InputStream inputStream, boolean workLimitsRead, TimeoutException cause) {
        if (workLimitsRead) {
            var expired = new CognitionRequestBudget.Expired(cause);
            closeAfterStreamFailure(inputStream, expired);
            throw expired;
        }
        var timeoutException = new SocketTimeoutException("Python Sidecar error body total timeout");
        timeoutException.initCause(cause);
        closeAfterStreamFailure(inputStream, timeoutException);
        return timeoutException;
    }

    private static void closeAfterStreamFailure(InputStream inputStream, Exception original) {
        try {
            inputStream.close();
        } catch (IOException closeFailure) {
            original.addSuppressed(closeFailure);
        }
    }

    public <T> T post(String path, Object body, Class<T> responseType) throws CognitionPyException {
        JsonNode node = post(path, body);
        try {
            return objectMapper.treeToValue(node, responseType);
        } catch (Exception e) {
            throw new CognitionPyException(path, -2,
                    "Deserialize failed to " + responseType.getSimpleName() + ": " + e.getMessage(), e);
        }
    }

    public Map<String, Object> generateBrief(Map<String, Object> request) throws CognitionPyException {
        String path = "/api/cognition/brief/generate";
        JsonNode node = post(path, request);
        try {
            return objectMapper.convertValue(node, STRING_OBJECT_MAP_TYPE);
        } catch (IllegalArgumentException e) {
            throw new CognitionPyException(path, -2, "Deserialize failed to Map: " + e.getMessage(), e);
        }
    }

    /** DELETE 调用；返回原始 JsonNode。 */
    public JsonNode delete(String path) throws CognitionPyException {
        return delete(path, null);
    }

    /** DELETE 调用，并可附带经过签名的终端用户上下文。 */
    public JsonNode delete(String path, PrincipalContext principalContext) throws CognitionPyException {
        return jsonRequest(path, "DELETE", null, principalContext);
    }

    private JsonNode jsonRequest(String path, String method, Object body, PrincipalContext principalContext) {
        ensureEnabled(path, method);
        try {
            CognitionRequestBudget budget = CognitionRequestBudget.forInvocation(timeout);
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .header("Accept", "application/json")
                    .header("X-Internal-Caller", "crypto-api");
            if (!internalToken.isBlank()) {
                request.header(CognitionRequestBudget.HEADER, budget.wireValue());
            }
            if ("POST".equals(method)) {
                String json = body == null ? "{}" : objectMapper.writeValueAsString(body);
                request.header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json));
            } else {
                request.method(method, HttpRequest.BodyPublishers.noBody());
            }
            applyAuthenticationHeaders(request, principalContext);
            HttpResponse<String> response = sendJson(path, request, budget);
            assertOk(path, response);
            JsonNode result = objectMapper.readTree(response.body());
            budget.requireTime();
            record(path, method, "success");
            return result;
        } catch (CognitionRequestBudget.Expired expired) {
            record(path, method, "failure");
            throw new CognitionPyException(path, 504, CognitionRequestBudget.DEADLINE_EXCEEDED_CODE, expired);
        } catch (CognitionPyException failure) {
            record(path, method, "failure");
            throw failure;
        } catch (Exception failure) {
            record(path, method, "failure");
            throw new CognitionPyException(path, -1, failure.getMessage(), failure);
        }
    }

    private HttpResponse<String> sendJson(
            String path, HttpRequest.Builder request, CognitionRequestBudget budget)
            throws IOException, ExecutionException {
        HttpRequest bounded = request.timeout(Duration.ofNanos(budget.remainingNanos())).build();
        budget.requireTime();
        var response = httpClient.sendAsync(bounded, HttpResponse.BodyHandlers.ofString());
        try {
            return response.get(budget.remainingNanos(), TimeUnit.NANOSECONDS);
        } catch (CognitionRequestBudget.Expired | TimeoutException timeoutFailure) {
            response.cancel(true);
            throw new CognitionPyException(path, 504, CognitionRequestBudget.DEADLINE_EXCEEDED_CODE, timeoutFailure);
        } catch (InterruptedException interrupted) {
            response.cancel(true);
            Thread.currentThread().interrupt();
            throw new CognitionPyException(path, -1, "cognition_request_interrupted", interrupted);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof HttpTimeoutException timeoutFailure) {
                throw new CognitionPyException(path, 504, CognitionRequestBudget.DEADLINE_EXCEEDED_CODE, timeoutFailure);
            }
            if (failure.getCause() instanceof IOException ioFailure) {
                throw ioFailure;
            }
            throw failure;
        }
    }

    private void ensureEnabled(String path, String method) {
        if (enabled) {
            return;
        }
        record(path, method, "disabled");
        throw new CognitionPyException(path, -1, "Python Sidecar 已禁用", null);
    }

    private void recordStreamLifecycle(String outcome, long startedNanos) {
        try {
            Timer.builder(STREAM_LIFECYCLE_METRIC)
                    .tag("outcome", outcome)
                    .register(meterRegistry)
                    .record(System.nanoTime() - startedNanos, TimeUnit.NANOSECONDS);
        } catch (RuntimeException exception) {
            log.warn("Sidecar 流生命周期指标记录失败: outcome={}, failureType={}",
                    outcome, exception.getClass().getSimpleName());
        }
    }

    private void record(String path, String method, String outcome) {
        meterRegistry.counter(
                "cognition.sidecar.http.requests",
                "method", method,
                "route", normalizedRoute(path),
                "outcome", outcome).increment();
    }

    private static String normalizedRoute(String path) {
        if (path == null || path.isBlank()) {
            return "unknown";
        }
        int queryStart = path.indexOf('?');
        String route = queryStart >= 0 ? path.substring(0, queryStart) : path;
        return route
                .replaceAll("/sessions/[^/]+/messages$", "/sessions/{sessionId}/messages")
                .replaceAll("/sessions/[^/]+$", "/sessions/{sessionId}")
                .replaceAll("/cases/[^/]+$", "/cases/{caseId}");
    }

    private HttpResponse<String> doGet(String path, Duration to) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .header("Accept", "application/json")
                .header("X-Internal-Caller", "crypto-api")
                .GET();
        applyAuthenticationHeaders(request, null);
        return sendJson(path, request, CognitionRequestBudget.start(to));
    }

    private void applyAuthenticationHeaders(HttpRequest.Builder request, PrincipalContext principalContext) {
        if (!internalToken.isEmpty()) {
            request.header("X-Internal-Token", internalToken);
        }
        if (principalContext != null && !principalSigningSecret.isBlank()) {
            request.header("X-Cognition-Principal", signPrincipalContext(principalContext));
        }
    }

    private String signPrincipalContext(PrincipalContext context) {
        if (context.requestId() == null || context.requestId().isBlank()
                || context.principalType() == null || context.principalType().isBlank()
                || context.scope() == null
                || context.expiresAt() <= context.issuedAt()) {
            throw new IllegalArgumentException("invalid cognition principal context");
        }
        Map<String, Object> payload = new TreeMap<>();
        payload.put("expiresAt", context.expiresAt());
        payload.put("issuedAt", context.issuedAt());
        payload.put("principalType", context.principalType());
        payload.put("requestId", context.requestId());
        payload.put("scope", context.scope().wireValue());
        payload.put("tenantId", context.tenantId());
        payload.put("userId", context.userId());
        try {
            byte[] canonical = objectMapper.writeValueAsBytes(payload);
            String encodedPayload = Base64.getUrlEncoder().withoutPadding().encodeToString(canonical);
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(
                    principalSigningSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String signature = Base64.getUrlEncoder().withoutPadding().encodeToString(
                    mac.doFinal(encodedPayload.getBytes(StandardCharsets.US_ASCII)));
            return encodedPayload + "." + signature;
        } catch (GeneralSecurityException | IOException exception) {
            throw new IllegalStateException("cognition principal context signing failed", exception);
        }
    }

    /** Java 网关向 Python 传递的不可伪造主体上下文。时间字段使用 epoch seconds。 */
    public record PrincipalContext(
            String requestId,
            String principalType,
            long userId,
            long tenantId,
            CognitionPrincipalScope scope,
            long issuedAt,
            long expiresAt
    ) {
        public static PrincipalContext user(long userId, long tenantId, String requestId, CognitionPrincipalScope scope) {
            long issuedAt = Instant.now().getEpochSecond();
            return new PrincipalContext(requestId, "USER", userId, tenantId, scope, issuedAt, issuedAt + 90);
        }
    }

    private CognitionPyException upstreamException(
            String path,
            int statusCode,
            String responseBody,
            String retryAfter) {
        String reason = null;
        if (responseBody != null && !responseBody.isBlank()) {
            try {
                JsonNode detail = objectMapper.readTree(responseBody).path("detail");
                if (detail.isTextual() && detail.textValue().matches("[a-z0-9_]{1,64}")) {
                    reason = detail.textValue();
                }
            } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
                // 任意上游文本不得穿透公共网关边界。
            }
        }
        String safeRetryAfter = retryAfter != null && retryAfter.matches("[0-9]{1,6}")
                ? retryAfter
                : null;
        return new CognitionPyException(path, statusCode, reason, safeRetryAfter, null);
    }

    private void assertOk(String path, HttpResponse<String> resp) throws CognitionPyException {
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw upstreamException(path, resp.statusCode(), resp.body(),
                    resp.headers().firstValue("Retry-After").orElse(null));
        }
    }

    /** Sidecar 调用异常 */
    public static class CognitionPyException extends CognitionSidecarGateway.SidecarCallException {
        private final String reason;
        private final String retryAfter;

        public CognitionPyException(String path, int statusCode, String message, Throwable cause) {
            this(path, statusCode, message, null, cause);
        }

        public CognitionPyException(
                String path,
                int statusCode,
                String reason,
                String retryAfter,
                Throwable cause) {
            super(path, statusCode, reason, cause);
            this.reason = reason;
            this.retryAfter = retryAfter;
        }

        public String getReason() {
            return reason;
        }

        public String getRetryAfter() {
            return retryAfter;
        }
    }
}
