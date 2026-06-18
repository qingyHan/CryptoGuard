package com.crypto.cognition.llm.impl;

import com.crypto.cognition.llm.LlmPurpose;
import com.crypto.cognition.llm.LlmRequest;
import com.crypto.cognition.llm.LlmResponse;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SuppressWarnings("deprecation") // Test intentionally covers the legacy Java LLM HTTP client.
class HttpLlmClientTest {

    @Test
    void shouldCallOpenAiCompatibleChatCompletions() throws Exception {
        AtomicReference<String> authHeader = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            authHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = """
                    {"choices":[{"message":{"content":"ok"}}],"usage":{"prompt_tokens":11,"completion_tokens":7}}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            String baseUrl = "http://localhost:" + server.getAddress().getPort() + "/v1";
            HttpLlmClient client = new HttpLlmClient("primary-test-model", "secret", baseUrl, 5, 0);
            LlmResponse response = client.call(LlmRequest.builder()
                    .purpose(LlmPurpose.WHY_ENGINE)
                    .systemPrompt("system")
                    .userMessage("hello")
                    .budgetTokens(123)
                    .temperature(0.2)
                    .correlationId("corr")
                    .build());

            assertEquals("Bearer secret", authHeader.get());
            assertTrue(requestBody.get().contains("\"model\":\"primary-test-model\""));
            assertTrue(requestBody.get().contains("\"role\":\"system\""));
            assertTrue(requestBody.get().contains("\"role\":\"user\""));
            assertEquals("ok", response.getContent());
            assertEquals(11, response.getTokensIn());
            assertEquals(7, response.getTokensOut());
        } finally {
            server.stop(0);
        }
    }
}
