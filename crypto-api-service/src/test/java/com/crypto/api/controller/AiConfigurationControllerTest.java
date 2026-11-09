package com.crypto.api.controller;

import com.crypto.api.config.AuditLogPersistService;
import com.crypto.api.config.SecurityConfig;
import com.crypto.api.security.CustomUserDetailsService;
import com.crypto.api.security.JwtAuthenticationFilter;
import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(AiConfigurationController.class)
@Import({SecurityConfig.class, com.crypto.api.config.ClientIpResolver.class})
class AiConfigurationControllerTest {
    @Autowired MockMvc mvc;
    @MockitoBean CognitionSidecarGateway gateway;
    @MockitoBean JwtAuthenticationFilter jwtAuthenticationFilter;
    @MockitoBean CustomUserDetailsService customUserDetailsService;
    @MockitoBean AuditLogPersistService auditLogPersistService;
    @MockitoBean StringRedisTemplate redisTemplate;
    private ObjectNode snapshot;

    @BeforeEach
    void setup() throws Exception {
        doAnswer(invocation -> {
            ((FilterChain) invocation.getArgument(2)).doFilter(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(jwtAuthenticationFilter).doFilter(any(ServletRequest.class), any(ServletResponse.class), any(FilterChain.class));
        snapshot = (ObjectNode) new ObjectMapper().readTree("""
                {"configurationSource":"PROCESS_SETTINGS","forcedOff":true,"canAttemptLlm":false,
                 "connectivity":"NOT_TESTED","evidenceValidation":"NOT_TESTED","timeoutSeconds":30,"maxRetries":2,
                 "providers":[{"slot":"primary","hasEndpoint":true,"hasModel":true,"hasKey":true,"configured":true},
                              {"slot":"secondary","hasEndpoint":false,"hasModel":false,"hasKey":false,"configured":false}]}
                """);
        when(gateway.isEnabled()).thenReturn(true);
        when(gateway.get("/internal/configuration/llm")).thenReturn(snapshot);
    }

    @Test void rejectsAnonymous() throws Exception {
        mvc.perform(get("/api/admin/settings/ai")).andExpect(status().isUnauthorized());
        verifyNoInteractions(gateway);
    }

    @Test @WithMockUser void rejectsUser() throws Exception {
        mvc.perform(get("/api/admin/settings/ai")).andExpect(status().isForbidden());
        verifyNoInteractions(gateway);
    }

    @Test @WithMockUser(roles = "OPS") void rejectsOps() throws Exception {
        mvc.perform(get("/api/admin/settings/ai")).andExpect(status().isForbidden());
        verifyNoInteractions(gateway);
    }

    @Test @WithMockUser(roles = "ADMIN") void stripsUnexpectedSensitiveFields() throws Exception {
        snapshot.put("apiKey", "secret");
        ((ObjectNode) snapshot.path("providers").get(0)).put("baseUrl", "private-address");
        mvc.perform(get("/api/admin/settings/ai")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.apiKey").doesNotExist())
                .andExpect(jsonPath("$.providers[0].baseUrl").doesNotExist())
                .andExpect(jsonPath("$.forcedOff").value(true))
                .andExpect(jsonPath("$.providers[0].configured").value(true));
    }

    @Test @WithMockUser(roles = "ADMIN") void rejectsInconsistentSnapshot() throws Exception {
        snapshot.put("canAttemptLlm", true);
        mvc.perform(get("/api/admin/settings/ai")).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.reason").value("CONFIGURATION_UNAVAILABLE"));
    }

    @Test @WithMockUser(roles = "ADMIN") void rejectsMissingBooleanInsteadOfDefaultingFalse() throws Exception {
        snapshot.remove("forcedOff");
        mvc.perform(get("/api/admin/settings/ai")).andExpect(status().isBadGateway());
    }

    @Test @WithMockUser(roles = "ADMIN") void hidesUpstreamErrors() throws Exception {
        when(gateway.get(any())).thenThrow(new IllegalStateException("private-key"));
        mvc.perform(get("/api/admin/settings/ai")).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.reason").value("CONFIGURATION_UNAVAILABLE"));
    }

    @Test @WithMockUser(roles = "ADMIN") void disabledGatewayDoesNotPerformRequest() throws Exception {
        when(gateway.isEnabled()).thenReturn(false);
        mvc.perform(get("/api/admin/settings/ai")).andExpect(status().isServiceUnavailable());
        verify(gateway, never()).get(any());
    }

    @Autowired AiConfigurationController controller;

    @Test @WithMockUser void methodSecurityRejectsCallsThatBypassTheUrlRules() {
        // C-04：没有 @EnableMethodSecurity 时 @PreAuthorize 不生效，只靠 URL 规则；直接调用方法应被拒
        org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.security.access.AccessDeniedException.class, controller::read);
        verifyNoInteractions(gateway);
    }

    @Test @WithMockUser(roles = "ADMIN") void methodSecurityAllowsAdmin() {
        org.junit.jupiter.api.Assertions.assertEquals(200, controller.read().getStatusCode().value());
    }
}
