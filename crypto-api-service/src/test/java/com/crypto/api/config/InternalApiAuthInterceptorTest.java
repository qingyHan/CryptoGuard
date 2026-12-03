package com.crypto.api.config;

import com.crypto.api.entity.Role;
import com.crypto.cognition.port.outbound.CognitionRequestBudget;
import com.crypto.api.entity.User;
import com.crypto.api.repository.RoleMapper;
import com.crypto.api.repository.UserMapper;
import com.crypto.api.security.CurrentUserContext;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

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
    void signedCallbacksUseTheSameLocaleIndependentRolesAsHttpAuthentication() throws Exception {
        var users = mock(UserMapper.class);
        var roles = mock(RoleMapper.class);
        when(users.selectById(7L)).thenReturn(User.builder().id(7L).tenantId(2L).username("audit-user").status(1).build());
        when(roles.selectRolesByUserId(7L)).thenReturn(List.of(Role.builder().roleCode("admin").build()));
        var providers = new StaticListableBeanFactory(Map.of("users", users, "roles", roles));
        var callback = new InternalApiAuthInterceptor("active-java-api-token", "", new ObjectMapper(), null,
                "principal-secret", "", providers.getBeanProvider(UserMapper.class), providers.getBeanProvider(RoleMapper.class));
        var request = new MockHttpServletRequest("POST", "/api/internal/cases/recall");
        request.addHeader("X-Internal-Token", "active-java-api-token");
        request.addHeader("X-Cognition-Principal", signedPrincipal("agent.chat", 2L));
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            assertTrue(callback.preHandle(request, new MockHttpServletResponse(), new Object()));
            assertEquals(List.of("ROLE_ADMIN"), CurrentUserContext.get().getRoles());
            assertTrue(CurrentUserContext.isAdmin());
            assertEquals("ROLE_ADMIN", SecurityContextHolder.getContext().getAuthentication().getAuthorities().iterator().next().getAuthority());
        } finally {
            callback.afterCompletion(request, new MockHttpServletResponse(), new Object(), null);
            Locale.setDefault(previous);
            SecurityContextHolder.clearContext();
        }
    }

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
        interceptor.afterCompletion(request, response, new Object(), null);
    }

    @Test
    void acceptsServiceTokenForSymbolMappingEndpoint() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(null, "/api/internal/symbol-mappings");
        request.addHeader("X-Internal-Token", "active-java-api-token");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(interceptor.preHandle(request, response, new Object()));
        interceptor.afterCompletion(request, response, new Object(), null);
    }

    @Test
    void deadlineIsTrustedOnlyAfterTokenAndClearedAfterDispatch() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/internal/kline");
        var response = new MockHttpServletResponse();
        request.addHeader(CognitionRequestBudget.HEADER, "bad");
        assertFalse(interceptor.preHandle(request, response, new Object()));
        assertEquals(401, response.getStatus());
        request.addHeader("X-Internal-Token", "active-java-api-token");
        response = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(request, response, new Object()));
        assertEquals(400, response.getStatus());
        request.removeHeader(CognitionRequestBudget.HEADER);
        request.addHeader(CognitionRequestBudget.HEADER, "1");
        response = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(request, response, new Object()));
        assertEquals(504, response.getStatus());

        request.removeHeader(CognitionRequestBudget.HEADER);
        String deadline = Long.toString(System.currentTimeMillis() + 10_000);
        request.addHeader(CognitionRequestBudget.HEADER, deadline);
        response = new MockHttpServletResponse();
        try {
            assertTrue(interceptor.preHandle(request, response, new Object()));
            assertEquals(deadline, CognitionRequestBudget.current().wireValue());
        } finally {
            interceptor.afterCompletion(request, response, new Object(), null);
        }
        assertNull(CognitionRequestBudget.current());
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

    @ParameterizedTest
    @ValueSource(strings = {"/api/internal/alerts", "/api/internal/cases/recall"})
    void userEvidenceCallbacksRequireSignedChatScopeInAdditionToServiceToken(String path) throws Exception {
        UserMapper users = mock(UserMapper.class);
        when(users.selectById(7L)).thenReturn(User.builder()
                .id(7L).tenantId(2L).username("audit-user").status(1).build());
        var providers = new StaticListableBeanFactory(Map.of("users", users));
        InternalApiAuthInterceptor userInterceptor = new InternalApiAuthInterceptor(
                "active-java-api-token", "", new ObjectMapper(), null,
                "principal-secret", "", providers.getBeanProvider(UserMapper.class), null);
        MockHttpServletRequest request = new MockHttpServletRequest(null, path);
        request.addHeader("X-Internal-Token", "active-java-api-token");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertFalse(userInterceptor.preHandle(request, response, new Object()));
        assertEquals(401, response.getStatus());
        assertEquals("{\"error\":\"principal_context_required\"}", response.getContentAsString());

        request.addHeader("X-Cognition-Principal", signedPrincipal("agent.sessions", 2L));
        response = new MockHttpServletResponse();
        assertFalse(userInterceptor.preHandle(request, response, new Object()));
        assertEquals(401, response.getStatus());
        assertEquals("{\"error\":\"principal_scope_invalid\"}", response.getContentAsString());

        MockHttpServletRequest authenticated = new MockHttpServletRequest("POST", path);
        authenticated.addHeader("X-Internal-Token", "active-java-api-token");
        authenticated.addHeader("X-Cognition-Principal", signedPrincipal("agent.chat", 2L));
        try {
            assertTrue(userInterceptor.preHandle(authenticated, new MockHttpServletResponse(), new Object()));
            assertEquals("audit-user", SecurityContextHolder.getContext().getAuthentication().getName());
        } finally {
            userInterceptor.afterCompletion(authenticated, new MockHttpServletResponse(), new Object(), null);
            SecurityContextHolder.clearContext();
        }

        MockHttpServletRequest detail = new MockHttpServletRequest("GET", "/api/internal/alert/17");
        detail.addHeader("X-Internal-Token", "active-java-api-token");
        detail.addHeader("X-Cognition-Principal", signedPrincipal("agent.chat", 2L));
        try {
            assertTrue(userInterceptor.preHandle(detail, new MockHttpServletResponse(), new Object()));
            assertEquals("audit-user", SecurityContextHolder.getContext().getAuthentication().getName());
        } finally {
            userInterceptor.afterCompletion(detail, new MockHttpServletResponse(), new Object(), null);
            SecurityContextHolder.clearContext();
        }

        when(users.selectById(7L)).thenReturn(User.builder()
                .id(7L).tenantId(3L).username("audit-user").status(1).build());
        response = new MockHttpServletResponse();
        assertFalse(userInterceptor.preHandle(detail, response, new Object()));
        assertEquals(401, response.getStatus());
        assertEquals(null, SecurityContextHolder.getContext().getAuthentication());

        when(users.selectById(7L)).thenReturn(User.builder()
                .id(7L).tenantId(2L).username("audit-user").status(1).build());
        MockHttpServletRequest serviceWithSessionsScope = new MockHttpServletRequest("GET", "/api/internal/kline");
        serviceWithSessionsScope.addHeader("X-Internal-Token", "active-java-api-token");
        serviceWithSessionsScope.addHeader("X-Cognition-Principal", signedPrincipal("agent.sessions", 2L));
        response = new MockHttpServletResponse();
        assertFalse(userInterceptor.preHandle(serviceWithSessionsScope, response, new Object()));
        assertEquals(401, response.getStatus());
        assertEquals("{\"error\":\"principal_scope_invalid\"}", response.getContentAsString());

        MockHttpServletRequest serviceWithTamperedPrincipal = new MockHttpServletRequest("GET", "/api/internal/kline");
        serviceWithTamperedPrincipal.addHeader("X-Internal-Token", "active-java-api-token");
        serviceWithTamperedPrincipal.addHeader("X-Cognition-Principal", "invalid.signature");
        response = new MockHttpServletResponse();
        assertFalse(userInterceptor.preHandle(serviceWithTamperedPrincipal, response, new Object()));
        assertEquals(401, response.getStatus());
        assertEquals("{\"error\":\"principal_context_invalid\"}", response.getContentAsString());
    }

    private String signedPrincipal(String scope, long tenantId) throws Exception {
        long issuedAt = Instant.now().getEpochSecond();
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        String payload = encoder.encodeToString(new ObjectMapper().writeValueAsBytes(Map.of(
                "principalType", "USER", "userId", 7, "tenantId", tenantId, "scope", scope,
                "requestId", "audit-request", "issuedAt", issuedAt, "expiresAt", issuedAt + 90)));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("principal-secret".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return payload + "." + encoder.encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.US_ASCII)));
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
        Object handler = new Object();

        try {
            assertTrue(productionInterceptor.preHandle(request, response, handler));
        } finally {
            productionInterceptor.afterCompletion(request, response, handler, null);
        }
        assertNull(CognitionRequestBudget.current());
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
        interceptor.afterCompletion(request, response, new Object(), null);
        return new AuthorizationResult(allowed, response);
    }

    private record AuthorizationResult(boolean allowed, MockHttpServletResponse response) {
    }
}
