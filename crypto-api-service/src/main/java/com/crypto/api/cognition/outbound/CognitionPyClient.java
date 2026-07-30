package com.crypto.api.cognition.outbound;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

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
 * @author Qingyang Han
 */
@Slf4j
@Component
public class CognitionPyClient implements CognitionSidecarGateway {

    private static final TypeReference<Map<String, Object>> STRING_OBJECT_MAP_TYPE = new TypeReference<>() {
    };

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final boolean enabled;
    private final Duration timeout;
    private final String internalToken;
    private final MeterRegistry meterRegistry;

    @SuppressFBWarnings(
            value = "EI_EXPOSE_REP2",
            justification = "ObjectMapper 与 MeterRegistry 是由 Spring 管理并按设计共享的线程安全基础设施")
    public CognitionPyClient(
            ObjectMapper objectMapper,
            @Value("${cognition.py.base-url:http://crypto-cognition-py:8090}") String baseUrl,
            @Value("${cognition.py.enabled:true}") boolean enabled,
            @Value("${cognition.py.timeout-ms:30000}") long timeoutMs,
            @Value("${cognition.py.outbound-token:}") String internalToken,
            MeterRegistry meterRegistry) {
        this.objectMapper = objectMapper;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.enabled = enabled;
        this.timeout = Duration.ofMillis(Math.max(1000, timeoutMs));
        this.internalToken = internalToken == null ? "" : internalToken;
        this.meterRegistry = meterRegistry;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    public boolean isEnabled() {
        return enabled;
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
        ensureEnabled(path, "GET");
        try {
            HttpResponse<String> resp = doGet(path, timeout);
            assertOk(path, resp);
            JsonNode result = objectMapper.readTree(resp.body());
            record(path, "GET", "success");
            return result;
        } catch (CognitionPyException e) {
            record(path, "GET", "failure");
            throw e;
        } catch (Exception e) {
            record(path, "GET", "failure");
            throw new CognitionPyException(path, -1, e.getMessage(), e);
        }
    }

    /** POST 调用；body 为任意 Java 对象（用 Jackson 序列化）。 */
    public JsonNode post(String path, Object body) throws CognitionPyException {
        ensureEnabled(path, "POST");
        try {
            String json = body == null ? "{}" : objectMapper.writeValueAsString(body);
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .header("X-Internal-Caller", "crypto-api/1.0")
                    .timeout(timeout)
                    .POST(HttpRequest.BodyPublishers.ofString(json));
            if (!internalToken.isEmpty()) {
                reqBuilder.header("X-Internal-Token", internalToken);
            }
            HttpResponse<String> resp = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
            assertOk(path, resp);
            JsonNode result = objectMapper.readTree(resp.body());
            record(path, "POST", "success");
            return result;
        } catch (CognitionPyException e) {
            record(path, "POST", "failure");
            throw e;
        } catch (Exception e) {
            record(path, "POST", "failure");
            throw new CognitionPyException(path, -1, e.getMessage(), e);
        }
    }

    /** 把 Python 响应反序列化为指定 DTO。 */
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
        ensureEnabled(path, "DELETE");
        try {
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .header("Accept", "application/json")
                    .header("X-Internal-Caller", "crypto-api/1.0")
                    .timeout(timeout)
                    .DELETE();
            if (!internalToken.isEmpty()) {
                reqBuilder.header("X-Internal-Token", internalToken);
            }
            HttpResponse<String> resp = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
            assertOk(path, resp);
            JsonNode result = objectMapper.readTree(resp.body());
            record(path, "DELETE", "success");
            return result;
        } catch (CognitionPyException e) {
            record(path, "DELETE", "failure");
            throw e;
        } catch (Exception e) {
            record(path, "DELETE", "failure");
            throw new CognitionPyException(path, -1, e.getMessage(), e);
        }
    }

    private void ensureEnabled(String path, String method) {
        if (enabled) {
            return;
        }
        record(path, method, "disabled");
        throw new CognitionPyException(path, -1, "Python Sidecar 已禁用", null);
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
        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .header("Accept", "application/json")
                .header("X-Internal-Caller", "crypto-api/1.0")
                .timeout(to)
                .GET();
        if (!internalToken.isEmpty()) {
            reqBuilder.header("X-Internal-Token", internalToken);
        }
        return httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void assertOk(String path, HttpResponse<String> resp) throws CognitionPyException {
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            String body = resp.body();
            throw new CognitionPyException(
                    path,
                    resp.statusCode(),
                    body != null && body.length() > 500 ? body.substring(0, 500) : body,
                    null);
        }
    }

    /** Sidecar 调用异常 */
    public static class CognitionPyException extends CognitionSidecarGateway.SidecarCallException {
        public CognitionPyException(String path, int statusCode, String message, Throwable cause) {
            super(path, statusCode, message, cause);
        }
    }
}
