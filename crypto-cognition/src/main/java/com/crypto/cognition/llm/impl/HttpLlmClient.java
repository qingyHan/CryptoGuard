package com.crypto.cognition.llm.impl;

import com.crypto.cognition.llm.LlmRequest;
import com.crypto.cognition.llm.LlmResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * 底层 HTTP LLM 客户端。
 * <p>
 * 使用 Java 21 内置 {@link HttpClient} 调用 OpenAI-compatible Chat Completions API。
 * 内置指数退避重试（最多 2 次）和超时控制。
 * </p>
 * <p>
 * 本类不是 Spring Bean，由 {@link FallbackChainGateway} 按模型配置实例化。
 * </p>
 */
@Slf4j
@Deprecated(since = "3.0.0") // Python sidecar migration — see plandoc/ADR-002
public class HttpLlmClient {

    private final String modelId;
    private final String apiKey;
    private final String apiUrl;
    private final int timeoutSeconds;
    private final int maxRetries;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    /**
     * 构造一个 HTTP LLM 客户端。
     *
     * @param modelId        模型标识
     * @param apiKey         API 密钥
     * @param apiUrl         API 端点 URL
     * @param timeoutSeconds 请求超时秒数
     * @param maxRetries     最大重试次数
     */
    @Deprecated(since = "3.0.0")
    public HttpLlmClient(String modelId, String apiKey, String apiUrl,
                         int timeoutSeconds, int maxRetries) {
        this.modelId = modelId;
        this.apiKey = apiKey;
        this.apiUrl = apiUrl;
        this.timeoutSeconds = timeoutSeconds;
        this.maxRetries = maxRetries;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        this.objectMapper = new ObjectMapper();
    }

    /**
     * 执行一次 LLM API 调用。
     *
     * @param request 调用请求
     * @return 调用响应
     * @throws LlmCallException 当所有重试均失败时抛出
     */
    @Deprecated(since = "3.0.0")
    public LlmResponse call(LlmRequest request) {
        if (!isConfigured()) {
            throw new LlmCallException("LLM base_url, model and api_key are required", null);
        }

        Exception lastException = null;

        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            if (attempt > 0) {
                long backoffMs = (long) (Math.pow(2, attempt - 1) * 1000);
                log.info("LLM 调用重试 [{}/{}]，退避等待 {}ms，模型: {}",
                        attempt, maxRetries, backoffMs, modelId);
                sleep(backoffMs);
            }

            try {
                long startMs = System.currentTimeMillis();
                String responseBody = doHttpCall(request);
                long latencyMs = System.currentTimeMillis() - startMs;

                return parseResponse(responseBody, latencyMs, request.getCorrelationId());
            } catch (RateLimitException e) {
                log.warn("LLM 调用被限流 (429)，模型: {}，关联ID: {}", modelId, request.getCorrelationId());
                lastException = e;
            } catch (ServerErrorException e) {
                log.warn("LLM 服务端错误 (5xx)，模型: {}，状态码: {}，关联ID: {}",
                        modelId, e.getStatusCode(), request.getCorrelationId());
                lastException = e;
            } catch (Exception e) {
                log.warn("LLM 调用异常，模型: {}，关联ID: {}: {}",
                        modelId, request.getCorrelationId(), e.getMessage());
                lastException = e;
            }
        }

        throw new LlmCallException("LLM 调用失败（已重试 " + maxRetries + " 次），模型: " + modelId, lastException);
    }

    /**
     * 获取此客户端绑定的模型 ID。
     */
    @Deprecated(since = "3.0.0")
    public String getModelId() {
        return hasText(modelId) ? modelId : "unconfigured";
    }

    @Deprecated(since = "3.0.0")
    public boolean isConfigured() {
        return hasText(modelId) && hasText(apiKey) && hasText(apiUrl);
    }

    private String doHttpCall(LlmRequest request) throws Exception {
        String jsonBody = buildRequestBody(request);

        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(chatCompletionsUrl()))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                .build();

        HttpResponse<String> response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());

        int statusCode = response.statusCode();
        if (statusCode == 429) {
            throw new RateLimitException("Rate limited by " + modelId);
        }
        if (statusCode >= 500) {
            throw new ServerErrorException("Server error from " + modelId, statusCode);
        }
        if (statusCode >= 400) {
            throw new LlmCallException("Client error from " + modelId + ": " + response.body(), null);
        }

        return response.body();
    }

    private String buildRequestBody(LlmRequest request) throws Exception {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("model", modelId);
        root.put("max_tokens", request.getEffectiveBudget());
        root.put("temperature", request.getTemperature());

        ArrayNode messages = objectMapper.createArrayNode();
        if (request.getSystemPrompt() != null && !request.getSystemPrompt().isEmpty()) {
            ObjectNode systemMsg = objectMapper.createObjectNode();
            systemMsg.put("role", "system");
            systemMsg.put("content", request.getSystemPrompt());
            messages.add(systemMsg);
        }
        ObjectNode userMsg = objectMapper.createObjectNode();
        userMsg.put("role", "user");
        userMsg.put("content", request.getUserMessage());
        messages.add(userMsg);
        root.set("messages", messages);

        return objectMapper.writeValueAsString(root);
    }

    private LlmResponse parseResponse(String responseBody, long latencyMs, String correlationId) throws Exception {
        JsonNode root = objectMapper.readTree(responseBody);

        String content = root.path("choices").path(0).path("message").path("content").asText("");

        JsonNode usage = root.get("usage");
        int tokensIn = usage != null ? usage.path("prompt_tokens").asInt(0) : 0;
        int tokensOut = usage != null ? usage.path("completion_tokens").asInt(0) : 0;

        return LlmResponse.builder()
                .content(content)
                .model(modelId)
                .tokensIn(tokensIn)
                .tokensOut(tokensOut)
                .latencyMs(latencyMs)
                .correlationId(correlationId)
                .fromCache(false)
                .fallbackUsed(false)
                .build();
    }

    private void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private String chatCompletionsUrl() {
        if (apiUrl == null || apiUrl.isBlank()) {
            throw new LlmCallException("LLM api-url is required", null);
        }
        String normalized = apiUrl.strip().replaceAll("/+$", "");
        if (normalized.endsWith("/chat/completions")) {
            return normalized;
        }
        return normalized + "/chat/completions";
    }

    /** LLM 调用通用异常 */
    @Deprecated(since = "3.0.0")
    public static class LlmCallException extends RuntimeException {
        @Deprecated(since = "3.0.0")
        public LlmCallException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** 速率限制异常 (HTTP 429) */
    @Deprecated(since = "3.0.0")
    public static class RateLimitException extends LlmCallException {
        @Deprecated(since = "3.0.0")
        public RateLimitException(String message) {
            super(message, null);
        }
    }

    /** 服务端错误异常 (HTTP 5xx) */
    @Deprecated(since = "3.0.0")
    public static class ServerErrorException extends LlmCallException {
        private final int statusCode;

        @Deprecated(since = "3.0.0")
        public ServerErrorException(String message, int statusCode) {
            super(message, null);
            this.statusCode = statusCode;
        }

        @Deprecated(since = "3.0.0")
        public int getStatusCode() {
            return statusCode;
        }
    }
}
