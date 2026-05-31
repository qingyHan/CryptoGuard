package com.crypto.api.cognition.sidecar;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
 * Cognition Python Sidecar 客户端
 * <p>
 * Java 端通过此客户端把 AI 推理请求转发到 Python AI Sidecar（crypto-cognition-py）。
 * 通讯：HTTP/JSON；超时 30s；失败时由调用方决定降级路径（保留原 Java 实现作 Fallback）。
 * </p>
 * <p>
 * 设计原则：
 * <ul>
 *   <li>本类是"透明代理" — 不做 schema 转换，原样转发 JSON</li>
 *   <li>不缓存 — 缓存由 Python 端 LlmGateway 统一管理</li>
 *   <li>不重试 — 单次失败立刻返回，由 Java 业务层决定走降级 or 抛错</li>
 * </ul>
 * </p>
 *
 * @author Qingyang Han
 * @since 3.0.0 (Python sidecar migration)
 */
@Slf4j
@Component
public class CognitionPyClient {

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final boolean enabled;
    private final Duration timeout;
    private final String internalToken;

    public CognitionPyClient(
            ObjectMapper objectMapper,
            @Value("${cognition.py.base-url:http://crypto-cognition-py:8090}") String baseUrl,
            @Value("${cognition.py.enabled:true}") boolean enabled,
            @Value("${cognition.py.timeout-ms:30000}") long timeoutMs,
            @Value("${cognition.py.internal-token:}") String internalToken) {
        this.objectMapper = objectMapper;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.enabled = enabled;
        this.timeout = Duration.ofMillis(Math.max(1000, timeoutMs));
        this.internalToken = internalToken == null ? "" : internalToken;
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
            log.debug("cognition-py health check failed: {}", e.getMessage());
            return false;
        }
    }

    /** GET 调用；返回原始 JsonNode。 */
    public JsonNode get(String path) throws CognitionPyException {
        try {
            HttpResponse<String> resp = doGet(path, timeout);
            assertOk(path, resp);
            return objectMapper.readTree(resp.body());
        } catch (CognitionPyException e) {
            throw e;
        } catch (Exception e) {
            throw new CognitionPyException(path, -1, e.getMessage(), e);
        }
    }

    /** POST 调用；body 为任意 Java 对象（用 Jackson 序列化）。 */
    public JsonNode post(String path, Object body) throws CognitionPyException {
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
            return objectMapper.readTree(resp.body());
        } catch (CognitionPyException e) {
            throw e;
        } catch (Exception e) {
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

    /** DELETE 调用；返回原始 JsonNode。 */
    public JsonNode delete(String path) throws CognitionPyException {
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
            return objectMapper.readTree(resp.body());
        } catch (CognitionPyException e) {
            throw e;
        } catch (Exception e) {
            throw new CognitionPyException(path, -1, e.getMessage(), e);
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // Convenience methods for key endpoints
    // ─────────────────────────────────────────────────────────────────

    /** Why-Engine 分析 */
    public JsonNode analyzeWhy(Object whyRequest) throws CognitionPyException {
        return post("/api/v1/cognition/why/analyze", whyRequest);
    }

    /** Agent ReAct 推理 */
    public JsonNode runAgent(Object agentRequest) throws CognitionPyException {
        return post("/api/v1/cognition/agent/run", agentRequest);
    }

    /** Multi-Agent 协作（旧 v1 兼容路径） */
    public JsonNode federateAgents(Object federatedRequest) throws CognitionPyException {
        return post("/api/v1/cognition/agent/federate", federatedRequest);
    }

    /** NL → CEP IR 编译 */
    public JsonNode compileCep(Object cepCompileRequest) throws CognitionPyException {
        return post("/api/v1/cognition/cep/compile", cepCompileRequest);
    }

    /** 月度个人决策复盘 */
    public JsonNode generateMonthlyReview(Object monthlyRequest) throws CognitionPyException {
        return post("/api/v1/cognition/review/monthly", monthlyRequest);
    }

    /** 运维故障归因 */
    public JsonNode opsDiagnose(Object opsRequest) throws CognitionPyException {
        return post("/api/v1/cognition/ops/diagnose", opsRequest);
    }

    /** Counterfactual Replay */
    public JsonNode replayCounterfactual(Object replayRequest) throws CognitionPyException {
        return post("/api/v1/cognition/sandbox/replay", replayRequest);
    }

    /** Case Library 召回 */
    public JsonNode recallCases(Object recallRequest) throws CognitionPyException {
        return post("/api/v1/cognition/caselib/recall", recallRequest);
    }

    /** Case Library 索引 */
    public JsonNode indexCase(Object indexRequest) throws CognitionPyException {
        return post("/api/v1/cognition/caselib/index", indexRequest);
    }

    /** 列出所有 Agent 工具签名（调试用） */
    public JsonNode listAgentTools() throws CognitionPyException {
        return get("/api/v1/cognition/agent/tools");
    }

    // ─────────────────────────────────────────────────────────────────
    // Internals
    // ─────────────────────────────────────────────────────────────────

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
    public static class CognitionPyException extends Exception {
        private final String path;
        private final int statusCode;

        public CognitionPyException(String path, int statusCode, String message, Throwable cause) {
            super(String.format("cognition-py %s failed (status=%d): %s", path, statusCode, message), cause);
            this.path = path;
            this.statusCode = statusCode;
        }

        public String getPath() {
            return path;
        }

        public int getStatusCode() {
            return statusCode;
        }
    }
}
