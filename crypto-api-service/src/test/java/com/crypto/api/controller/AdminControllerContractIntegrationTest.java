package com.crypto.api.controller;

import com.crypto.api.config.AuditLogPersistService;
import com.crypto.api.config.SecurityConfig;
import com.crypto.api.security.AuthContext;
import com.crypto.api.security.CustomUserDetailsService;
import com.crypto.api.security.JwtAuthenticationFilter;
import com.crypto.api.service.ExchangeSymbolSyncService;
import com.crypto.api.service.StorageGovernanceService;
import com.crypto.api.service.SymbolConfigService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

@WebMvcTest(controllers = { AdminSymbolController.class, AdminStorageController.class })
@Import({ SecurityConfig.class, com.crypto.api.config.ClientIpResolver.class })
class AdminControllerContractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private SymbolConfigService symbolConfigService;

    @MockitoBean
    private ExchangeSymbolSyncService exchangeSymbolSyncService;

    @MockitoBean
    private StorageGovernanceService storageGovernanceService;

    @MockitoBean
    private JwtAuthenticationFilter jwtAuthenticationFilter;

    @MockitoBean
    private CustomUserDetailsService customUserDetailsService;

    @MockitoBean
    private AuditLogPersistService auditLogPersistService;

    @MockitoBean
    private StringRedisTemplate stringRedisTemplate;

    @BeforeEach
    void passThroughJwtFilter() throws Exception {
        doAnswer(invocation -> {
            ServletRequest request = invocation.getArgument(0);
            ServletResponse response = invocation.getArgument(1);
            FilterChain chain = invocation.getArgument(2);
            chain.doFilter(request, response);
            return null;
        }).when(jwtAuthenticationFilter).doFilter(any(ServletRequest.class), any(ServletResponse.class), any(FilterChain.class));
    }

    @Test
    void adminSymbolValidateShouldReturnHttp400WhenServiceRejectsCandidate() throws Exception {
        when(symbolConfigService.validateCandidateSymbol("BAD-USDT", "USDT"))
                .thenReturn(new SymbolConfigService.SymbolValidationResult(
                        false,
                        "BAD-USDT",
                        null,
                        "USDT",
                        List.of(),
                        0,
                        false,
                        "symbol 不存在"));

        mockMvc.perform(post("/api/admin/symbols/validate")
                        .with(authenticatedContext(1001L, 1L, "ROLE_ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "symbol":"BAD-USDT",
                                  "quoteCurrency":"USDT"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10001))
                .andExpect(jsonPath("$.message").value("symbol 不存在"));
    }

    @Test
    void lifecyclePolicyUpdateShouldReturnHttp404WhenPolicyIsMissing() throws Exception {
        when(storageGovernanceService.updatePolicy(anyLong(), any(), any(), any(), any(), any(), any()))
                .thenReturn(null);

        mockMvc.perform(put("/api/admin/lifecycle/policies/7")
                        .with(authenticatedContext(1001L, 1L, "ROLE_OPS"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "ttlDays":30,
                                  "enabled":true
                                }
                                """))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(10002))
                .andExpect(jsonPath("$.message").value("生命周期策略 不存在"));
    }

    @Test
    void lifecycleJobDetailShouldReturnHttp404WhenJobIsMissing() throws Exception {
        when(storageGovernanceService.getJob("job-404")).thenReturn(null);

        mockMvc.perform(get("/api/admin/lifecycle/jobs/job-404")
                        .with(authenticatedContext(1001L, 1L, "ROLE_ADMIN")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(10002))
                .andExpect(jsonPath("$.message").value("生命周期作业 不存在"));
    }

    @ParameterizedTest
    @ValueSource(longs = { 1L, 2L })
    void tenantAdminCannotMutateGlobalLifecyclePolicyOrRunGlobalCleanup(Long tenantId) throws Exception {
        mockMvc.perform(put("/api/admin/lifecycle/policies/7")
                        .with(authenticatedContext(2002L, tenantId, "ROLE_ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "ttlDays":30,
                                  "enabled":true
                                }
                                """))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/admin/lifecycle/jobs/run")
                        .with(authenticatedContext(2002L, tenantId, "ROLE_ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "jobType":"RETENTION_CYCLE",
                                  "force":true,
                                  "dryRun":true
                                }
                                """))
                .andExpect(status().isForbidden());
    }

    private RequestPostProcessor authenticatedContext(Long userId, Long tenantId, String... roles) {
        List<String> roleList = List.of(roles);
        AuthContext authContext = AuthContext.builder()
                .userId(userId)
                .tenantId(tenantId)
                .username("tester")
                .roles(roleList)
                .build();

        UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                "tester",
                "N/A",
                roleList.stream().map(SimpleGrantedAuthority::new).toList());
        authentication.setDetails(authContext);
        return SecurityMockMvcRequestPostProcessors.authentication(authentication);
    }
}
