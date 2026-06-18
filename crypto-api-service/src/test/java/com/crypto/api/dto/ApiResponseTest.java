package com.crypto.api.dto;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("ApiResponse")
class ApiResponseTest {

    private final ObjectMapper objectMapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    @Test
    @DisplayName("success timestamp serializes as explicit UTC instant")
    void successTimestamp_serializesAsUtcInstant() throws Exception {
        ApiResponse<String> response = ApiResponse.success("ok");

        String json = objectMapper.writeValueAsString(response);

        assertEquals(200, response.getCode());
        assertTrue(json.contains("\"timestamp\":\""));
        assertTrue(json.matches(".*\\\"timestamp\\\":\\\"[^\\\"]+Z\\\".*"));
    }

    @Test
    @DisplayName("fallback metadata serializes without changing data shape")
    void fallbackMetadata_serializesAtTopLevel() throws Exception {
        ApiResponse<String> response = ApiResponse.success("compiled-json")
                .withFallbackMetadata("java-fallback", "deterministic Java CEP parser fallback remains available");

        String json = objectMapper.writeValueAsString(response);

        assertEquals("compiled-json", response.getData());
        assertEquals("java-fallback", response.getSource());
        assertEquals("deterministic Java CEP parser fallback remains available", response.getFallbackReason());
        assertTrue(json.contains("\"source\":\"java-fallback\""));
        assertTrue(json.contains("\"fallbackReason\":\"deterministic Java CEP parser fallback remains available\""));
    }
}
