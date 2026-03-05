package com.crypto.api.controller;

import com.crypto.api.config.SecurityConfig;
import com.crypto.api.config.AuditLogPersistService;
import com.crypto.api.security.AuthContext;
import com.crypto.api.security.CustomUserDetailsService;
import com.crypto.api.security.JwtAuthenticationFilter;
import com.crypto.api.service.SymbolConfigService;
import com.crypto.api.service.UserSymbolPreferenceService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = { UserPreferenceController.class, SymbolConfigController.class })
@Import(SecurityConfig.class)
@SuppressWarnings("null")
class UserPreferenceAndSymbolConfigIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private UserSymbolPreferenceService userSymbolPreferenceService;

    @MockitoBean
    private SymbolConfigService symbolConfigService;

    @MockitoBean
    private JwtAuthenticationFilter jwtAuthenticationFilter;

    @MockitoBean
    private CustomUserDetailsService customUserDetailsService;

    @MockitoBean
    private AuditLogPersistService auditLogPersistService;

    @MockitoBean
    private org.springframework.data.redis.core.StringRedisTemplate stringRedisTemplate;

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
    void getUserPreferenceShouldRequireAuthentication() throws Exception {
        mockMvc.perform(get("/api/v2/user/preferences/symbols"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void getUserPreferenceShouldReturnCurrentUserData() throws Exception {
        when(userSymbolPreferenceService.getUserSymbolPreferenceView(1L, 2001L)).thenReturn(Map.of(
                "selectedSymbols", List.of("BTC-USDT", "ETH-USDT"),
                "availableSymbols", List.of(),
                "maxSelectable", 20));

        mockMvc.perform(get("/api/v2/user/preferences/symbols")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.selectedSymbols[0]").value("BTC-USDT"));

        verify(userSymbolPreferenceService).getUserSymbolPreferenceView(1L, 2001L);
    }

    @Test
    void updateUserPreferenceShouldPersistSymbols() throws Exception {
        when(userSymbolPreferenceService.replaceUserSymbols(anyLong(), anyLong(), anyList()))
                .thenReturn(List.of("BTC-USDT", "SOL-USDT"));

        mockMvc.perform(put("/api/v2/user/preferences/symbols")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"symbols\":[\"BTC-USDT\",\"SOL-USDT\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.selectedSymbols[1]").value("SOL-USDT"));

        verify(userSymbolPreferenceService).replaceUserSymbols(anyLong(), anyLong(), anyList());
    }

    @Test
    void addCustomSymbolShouldRequireAuthentication() throws Exception {
        mockMvc.perform(post("/api/v2/user/preferences/symbols/custom")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"symbol\":\"DOGEUSDT\",\"quoteCurrency\":\"USDT\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void addCustomSymbolShouldPersistForAuthenticatedUser() throws Exception {
        when(userSymbolPreferenceService.addCustomSymbol(anyLong(), anyLong(), any(), any()))
                .thenReturn(Map.of(
                        "addedSymbol", "DOGE-USDT",
                        "selectedSymbols", List.of("BTC-USDT", "DOGE-USDT"),
                        "maxSelectable", 20));

        mockMvc.perform(post("/api/v2/user/preferences/symbols/custom")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"symbol\":\"DOGEUSDT\",\"quoteCurrency\":\"USDT\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.addedSymbol").value("DOGE-USDT"));

        verify(userSymbolPreferenceService).addCustomSymbol(anyLong(), anyLong(), any(), any());
    }

    @Test
    void symbolCandidatesShouldRejectNonAdmin() throws Exception {
        mockMvc.perform(get("/api/symbol-config/candidates")
                        .param("onlyMissing", "true")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER")))
                .andExpect(status().isForbidden());
    }

    @Test
    void symbolCandidatesShouldAllowAdmin() throws Exception {
        when(symbolConfigService.getCandidateSymbols(anyBoolean(), any(), any(), any(), any()))
                .thenReturn(List.of(Map.of(
                        "symbol", "BTC-USDT",
                        "exchangeCount", 3)));

        mockMvc.perform(get("/api/symbol-config/candidates")
                        .param("onlyMissing", "true")
                        .with(authenticatedContext(1001L, 1L, "ROLE_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[0].symbol").value("BTC-USDT"));

        verify(symbolConfigService).getCandidateSymbols(true, null, null, 1, true);
    }

    private RequestPostProcessor authenticatedContext(
            Long userId,
            Long tenantId,
            String... roles) {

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
