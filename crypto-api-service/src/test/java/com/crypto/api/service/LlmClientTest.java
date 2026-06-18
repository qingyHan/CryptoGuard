package com.crypto.api.service;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LlmClientTest {

    @Test
    void isEnabledShouldRequireExplicitLegacyJavaFlagEvenWhenCredentialsExist() {
        LlmClient client = new LlmClient();
        ReflectionTestUtils.setField(client, "baseUrl", "https://llm.example.test");
        ReflectionTestUtils.setField(client, "apiKey", "test-key");

        assertFalse(client.isEnabled());
    }

    @Test
    void isEnabledShouldAllowExplicitLegacyJavaFlagWhenCredentialsExist() {
        LlmClient client = new LlmClient();
        ReflectionTestUtils.setField(client, "legacyJavaEnabled", true);
        ReflectionTestUtils.setField(client, "baseUrl", "https://llm.example.test");
        ReflectionTestUtils.setField(client, "apiKey", "test-key");

        assertTrue(client.isEnabled());
    }

    @Test
    void chatCompletionShouldReturnNullWhenLegacyJavaFlagIsDisabled() {
        LlmClient client = new LlmClient();
        ReflectionTestUtils.setField(client, "baseUrl", "https://llm.example.test");
        ReflectionTestUtils.setField(client, "apiKey", "test-key");

        assertNull(client.chatCompletion("system", "user"));
    }
}
