package com.crypto.api.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;

/**
 * 极简 LLM 客户端 — 支持 OpenAI / Gemini / Ollama 兼容 API。
 *
 * <p>P3 后该客户端仅保留为 Java 侧非 Agent legacy 告警归因路径。
 * Agent 推理所有权必须在 Python sidecar；Java 侧即使配置了 base-url/api-key，
 * 也必须额外显式设置 {@code crypto.llm.legacy-java-enabled=true} 才会启用。
 * 默认所有调用返回 null，上层服务安全降级。</p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Service
public class LlmClient {

    private static final ParameterizedTypeReference<Map<String, Object>> MAP_RESPONSE_TYPE =
            new ParameterizedTypeReference<>() {
            };

    @Value("${crypto.llm.base-url:}")
    private String baseUrl;

    @Value("${crypto.llm.api-key:}")
    private String apiKey;

    @Value("${crypto.llm.legacy-java-enabled:false}")
    private boolean legacyJavaEnabled;

    @Value("${crypto.llm.model:gpt-4o-mini}")
    private String model;

    @Value("${crypto.llm.max-tokens:512}")
    private int maxTokens;

    /** LLM 接口连接超时（毫秒）。 */
    @Value("${crypto.llm.connect-timeout-ms:5000}")
    private int connectTimeoutMs;

    /** LLM 接口读取超时（毫秒）。LLM 响应较慢，默认给足；但必须有界，避免无限阻塞调用线程。 */
    @Value("${crypto.llm.read-timeout-ms:30000}")
    private int readTimeoutMs;

    private RestTemplate restTemplate;

    /**
     * 构造带超时的 RestTemplate。
     * <p>[可靠性修复] 原 {@code new RestTemplate()} 无任何超时，LLM 接口慢/挂会
     * 无限阻塞调用线程，可能引发级联故障。此处显式设置连接/读取超时。</p>
     */
    @jakarta.annotation.PostConstruct
    void initRestTemplate() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeoutMs);
        factory.setReadTimeout(readTimeoutMs);
        this.restTemplate = new RestTemplate(factory);
    }

    /**
     * 判断 Java legacy LLM 是否已显式允许且配置可用。
     */
    public boolean isEnabled() {
        return legacyJavaEnabled
                && baseUrl != null && !baseUrl.isBlank()
                && apiKey != null && !apiKey.isBlank();
    }

    /**
     * 发送 chat completion 请求，返回模型回复文本。
     *
     * @param systemPrompt 系统提示词
     * @param userPrompt   用户消息
     * @return 模型回复文本，失败或未启用时返回 null
     */
    public String chatCompletion(String systemPrompt, String userPrompt) {
        if (!isEnabled()) {
            log.debug("Java legacy LLM 未显式启用或未配置，跳过非 Agent 归因推理");
            return null;
        }
        try {
            String url = baseUrl.endsWith("/") ? baseUrl + "chat/completions"
                    : baseUrl + "/chat/completions";

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.setBearerAuth(apiKey);

            Map<String, Object> body = Map.of(
                    "model", model,
                    "max_tokens", maxTokens,
                    "messages", List.of(
                            Map.of("role", "system", "content", systemPrompt),
                            Map.of("role", "user", "content", userPrompt)
                    )
            );

            ResponseEntity<Map<String, Object>> response = restTemplate.exchange(
                    url, HttpMethod.POST, new HttpEntity<>(body, headers), MAP_RESPONSE_TYPE);

            if (response.getStatusCode().is2xxSuccessful() && response.getBody() != null) {
                Object choicesValue = response.getBody().get("choices");
                if (choicesValue instanceof List<?> choices
                        && !choices.isEmpty()
                        && choices.getFirst() instanceof Map<?, ?> choice) {
                    Object messageValue = choice.get("message");
                    if (messageValue instanceof Map<?, ?> message) {
                        return String.valueOf(message.get("content"));
                    }
                }
            }
            return null;
        } catch (Exception e) {
            log.warn("LLM 调用失败: {}", e.getMessage());
            return null;
        }
    }
}
