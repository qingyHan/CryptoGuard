package com.crypto.api.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InternalApiAuthInterceptorTest {

    private static final String GENERATED_ACTIVE =
            "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-ABcdefgh";
    private static final String GENERATED_ROTATION =
            "ZyXwVuTsRqPoNmLkJiHgFeDcBa9876543210_-ZYXwvuts";

    private final InternalApiAuthInterceptor interceptor = new InternalApiAuthInterceptor(
            "active-java-api-token",
            "rotation-java-api-token",
            new ObjectMapper());

    @Test
    void acceptsActiveAndRotationTokens() throws Exception {
        assertTrue(authorize("active-java-api-token").allowed());
        assertTrue(authorize("rotation-java-api-token").allowed());
    }

    @Test
    void acceptsServiceTokenForDqDiagnosisEndpoint() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(null, "/api/internal/dq/diagnose");
        request.addHeader("X-Internal-Token", "active-java-api-token");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(interceptor.preHandle(request, response, new Object()));
    }

    @Test
    void acceptsServiceTokenForSymbolMappingEndpoint() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(null, "/api/internal/symbol-mappings");
        request.addHeader("X-Internal-Token", "active-java-api-token");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(interceptor.preHandle(request, response, new Object()));
    }

    @Test
    void rejectsUnclassifiedInternalEndpointEvenWithValidToken() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(null, "/api/internal/new-endpoint");
        request.addHeader("X-Internal-Token", "active-java-api-token");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertFalse(interceptor.preHandle(request, response, new Object()));
        assertEquals(401, response.getStatus());
        assertEquals("{\"error\":\"internal_endpoint_not_classified\"}", response.getContentAsString());
    }

    @Test
    void rejectsUnknownToken() throws Exception {
        AuthorizationResult result = authorize("unknown-token");

        assertFalse(result.allowed());
        assertEquals(401, result.response().getStatus());
        assertEquals("{\"error\":\"internal_token_invalid\"}", result.response().getContentAsString());
    }

    @Test
    void userScopedEndpointRequiresSignedPrincipalInAdditionToServiceToken() throws Exception {
        InternalApiAuthInterceptor userInterceptor = new InternalApiAuthInterceptor(
                "active-java-api-token", "", new ObjectMapper(), null,
                "principal-secret", "", null, null);
        MockHttpServletRequest request = new MockHttpServletRequest(null, "/api/internal/alerts");
        request.addHeader("X-Internal-Token", "active-java-api-token");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertFalse(userInterceptor.preHandle(request, response, new Object()));
        assertEquals(401, response.getStatus());
        assertEquals("{\"error\":\"principal_context_required\"}", response.getContentAsString());
    }

    @Test
    void rejectsRotationWithoutActiveToken() {
        assertThrows(IllegalStateException.class, () -> new InternalApiAuthInterceptor(
                "", GENERATED_ROTATION, new ObjectMapper(), productionEnvironment()));
    }

    @Test
    void rejectsDuplicateActiveAndRotationTokens() {
        assertThrows(IllegalStateException.class, () -> new InternalApiAuthInterceptor(
                GENERATED_ACTIVE, GENERATED_ACTIVE, new ObjectMapper(), productionEnvironment()));
    }

    @Test
    void rejectsMissingActiveTokenInProduction() {
        assertThrows(IllegalStateException.class, () -> new InternalApiAuthInterceptor(
                "", "", new ObjectMapper(), productionEnvironment()));
    }

    @Test
    void rejectsMalformedProductionTokens() {
        assertThrows(IllegalStateException.class, () -> new InternalApiAuthInterceptor(
                "short", "", new ObjectMapper(), productionEnvironment()));
        assertThrows(IllegalStateException.class, () -> new InternalApiAuthInterceptor(
                "replace_with_a_generated_token_0123456789ABCDEFG", "",
                new ObjectMapper(), productionEnvironment()));
        assertThrows(IllegalStateException.class, () -> new InternalApiAuthInterceptor(
                GENERATED_ACTIVE, "invalid+base64/value-that-is-long-enough-0123456789",
                new ObjectMapper(), productionEnvironment()));
        assertThrows(IllegalStateException.class, () -> new InternalApiAuthInterceptor(
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "",
                new ObjectMapper(), productionEnvironment()));
    }

    @Test
    void acceptsDistinctGeneratedTokensInProduction() throws Exception {
        InternalApiAuthInterceptor productionInterceptor = new InternalApiAuthInterceptor(
                GENERATED_ACTIVE, GENERATED_ROTATION, new ObjectMapper(), productionEnvironment());
        MockHttpServletRequest request = new MockHttpServletRequest(null, "/api/internal/ops/runtime");
        request.addHeader("X-Internal-Token", GENERATED_ROTATION);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(productionInterceptor.preHandle(request, response, new Object()));
    }

    private MockEnvironment productionEnvironment() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("prod");
        return environment;
    }

    private AuthorizationResult authorize(String token) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(null, "/api/internal/ops/runtime");
        request.addHeader("X-Internal-Token", token);
        MockHttpServletResponse response = new MockHttpServletResponse();
        boolean allowed = interceptor.preHandle(request, response, new Object());
        return new AuthorizationResult(allowed, response);
    }

    private record AuthorizationResult(boolean allowed, MockHttpServletResponse response) {
    }
}
