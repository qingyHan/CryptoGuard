package com.crypto.api.controller;

import com.crypto.api.config.AuditLogPersistService;
import com.crypto.api.config.ClientIpResolver;
import com.crypto.api.config.SecurityConfig;
import com.crypto.api.security.CustomUserDetailsService;
import com.crypto.api.security.JwtAuthenticationFilter;
import com.crypto.api.service.FlinkMonitorService;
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
import java.util.Map;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(SystemConsoleController.class)
@Import({SecurityConfig.class, ClientIpResolver.class})
class SystemConsoleSecurityTest {
    @Autowired MockMvc mvc;
    @MockitoBean FlinkMonitorService monitor;
    @MockitoBean JwtAuthenticationFilter jwtAuthenticationFilter;
    @MockitoBean CustomUserDetailsService customUserDetailsService;
    @MockitoBean AuditLogPersistService auditLogPersistService;
    @MockitoBean StringRedisTemplate redisTemplate;

    @BeforeEach void setup() throws Exception {
        doAnswer(invocation -> {
            ((FilterChain) invocation.getArgument(2)).doFilter(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(jwtAuthenticationFilter).doFilter(any(ServletRequest.class), any(ServletResponse.class), any(FilterChain.class));
        when(monitor.getJobStats()).thenReturn(Map.of("status", "RUNNING"));
    }

    @Test void rejectsAnonymousBeforeProbe() throws Exception {
        mvc.perform(get("/api/admin/system/consoles")).andExpect(status().isUnauthorized());
        verifyNoInteractions(monitor);
    }

    @Test @WithMockUser void rejectsRegularUserBeforeProbe() throws Exception {
        mvc.perform(get("/api/admin/system/consoles")).andExpect(status().isForbidden());
        verifyNoInteractions(monitor);
    }

    @Test @WithMockUser(roles = "ADMIN") void administratorCanRead() throws Exception {
        assertReadable();
    }

    @Test @WithMockUser(roles = "OPS") void operatorCanReadWithoutAiConfigurationPrivilege() throws Exception {
        assertReadable();
        mvc.perform(get("/api/admin/settings/ai")).andExpect(status().isForbidden());
    }

    private void assertReadable() throws Exception {
        mvc.perform(get("/api/admin/system/consoles")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$[0].id").value("flink"))
                .andExpect(jsonPath("$[1].status").value("UNKNOWN"));
    }
}
