package com.crypto.api.controller;

import com.crypto.api.exception.BusinessException;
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
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = { UserPreferenceController.class, UserSymbolController.class, SymbolConfigController.class })
@Import({ SecurityConfig.class, com.crypto.api.config.ClientIpResolver.class })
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
        mockMvc.perform(get("/api/user/preferences/symbols"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/user/preferences/symbols")
                        .with(authenticatedContext(2001L, null, "ROLE_USER")))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(userSymbolPreferenceService);
    }

    @Test
    void getUserPreferenceShouldReturnCurrentUserData() throws Exception {
        when(userSymbolPreferenceService.getUserSymbolPreferenceView(1L, 2001L)).thenReturn(Map.of(
                "selectedSymbols", List.of("BTC-USDT", "ETH-USDT"),
                "availableSymbols", List.of(),
                "maxSelectable", 20));

        mockMvc.perform(get("/api/user/preferences/symbols")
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

        mockMvc.perform(put("/api/user/preferences/symbols")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"symbols\":[\"BTC-USDT\",\"SOL-USDT\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.selectedSymbols[1]").value("SOL-USDT"));

        verify(userSymbolPreferenceService).replaceUserSymbols(anyLong(), anyLong(), anyList());
    }

    @Test
    void updateUserPreferenceDistinguishesInvalidInputFromAnInternalFailure() throws Exception {
        when(userSymbolPreferenceService.replaceUserSymbols(anyLong(), anyLong(), anyList()))
                .thenThrow(BusinessException.badRequest("交易对列表包含无效 symbol"))
                .thenThrow(new IllegalArgumentException("internal storage identifier"));

        mockMvc.perform(put("/api/user/preferences/symbols")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"symbols\":[\"BAD-SYMBOL\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10001))
                .andExpect(jsonPath("$.message").value("交易对列表包含无效 symbol"));

        mockMvc.perform(put("/api/user/preferences/symbols")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"symbols\":[\"BTC-USDT\"]}"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.message").value("服务器内部错误，请稍后重试"));
    }

    @Test
    void addCustomSymbolShouldRequireAuthentication() throws Exception {
        mockMvc.perform(post("/api/user/preferences/symbols/custom")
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

        mockMvc.perform(post("/api/user/preferences/symbols/custom")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"symbol\":\"DOGEUSDT\",\"quoteCurrency\":\"USDT\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.addedSymbol").value("DOGE-USDT"));

        verify(userSymbolPreferenceService).addCustomSymbol(anyLong(), anyLong(), any(), any());
    }

    @Test
    void userSymbolListShouldReturnCurrentUserData() throws Exception {
        when(userSymbolPreferenceService.getUserSymbolPreferenceView(1L, 2001L)).thenReturn(Map.of(
                "selectedSymbols", List.of("BTC-USDT"),
                "availableSymbols", List.of(),
                "maxSelectable", 20));

        mockMvc.perform(get("/api/user/symbols")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.selectedSymbols[0]").value("BTC-USDT"));
    }

    @Test
    void updateUserSymbolsShouldReturnHttp400WhenServiceRejectsInput() throws Exception {
        when(userSymbolPreferenceService.replaceUserSymbols(anyLong(), anyLong(), anyList()))
                .thenThrow(BusinessException.badRequest("最多只能选择 20 个交易对"));

        mockMvc.perform(put("/api/user/symbols")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"symbols\":[\"BTC-USDT\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10001))
                .andExpect(jsonPath("$.message").value("最多只能选择 20 个交易对"));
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

    @Test
    void addSymbolConfigShouldUseWriteDtoContract() throws Exception {
        when(symbolConfigService.addSymbolConfig(any())).thenReturn(true);

        mockMvc.perform(post("/api/symbol-config")
                        .with(authenticatedContext(1001L, 1L, "ROLE_ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "symbol":"btcusdt",
                                  "baseCurrency":"btc",
                                  "quoteCurrency":"usdt",
                                  "displayName":"BTC Spot",
                                  "isActive":true,
                                  "collectEnabled":true,
                                  "pricePrecision":4,
                                  "createdAt":"2026-01-01T00:00:00Z",
                                  "updatedAt":"2026-01-02T00:00:00Z"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value("添加成功"));

        ArgumentCaptor<com.crypto.api.dto.SymbolConfigWriteRequest> captor =
                ArgumentCaptor.forClass(com.crypto.api.dto.SymbolConfigWriteRequest.class);
        verify(symbolConfigService).addSymbolConfig(captor.capture());
        assertEquals("btcusdt", captor.getValue().getSymbol());
        assertEquals("btc", captor.getValue().getBaseCurrency());
        assertEquals("usdt", captor.getValue().getQuoteCurrency());
        assertEquals("BTC Spot", captor.getValue().getDisplayName());
        assertEquals(4, captor.getValue().getPricePrecision());
    }

    @Test
    void updateSymbolConfigShouldPassPathIdAndWriteDto() throws Exception {
        when(symbolConfigService.updateSymbolConfig(eq(7L), any())).thenReturn(true);

        mockMvc.perform(put("/api/symbol-config/7")
                        .with(authenticatedContext(1001L, 1L, "ROLE_ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "symbol":"eth-usdt",
                                  "baseCurrency":"eth",
                                  "quoteCurrency":"usdt",
                                  "displayName":"ETH Spot",
                                  "isActive":false,
                                  "collectEnabled":false,
                                  "id":999,
                                  "createdAt":"2026-01-01T00:00:00Z"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value("更新成功"));

        ArgumentCaptor<com.crypto.api.dto.SymbolConfigWriteRequest> captor =
                ArgumentCaptor.forClass(com.crypto.api.dto.SymbolConfigWriteRequest.class);
        verify(symbolConfigService).updateSymbolConfig(eq(7L), captor.capture());
        assertEquals("eth-usdt", captor.getValue().getSymbol());
        assertEquals("eth", captor.getValue().getBaseCurrency());
        assertEquals("usdt", captor.getValue().getQuoteCurrency());
        assertEquals("ETH Spot", captor.getValue().getDisplayName());
        assertEquals(Boolean.FALSE, captor.getValue().getIsActive());
        assertEquals(Boolean.FALSE, captor.getValue().getCollectEnabled());
    }

    @Test
    void getSymbolConfigByIdShouldReturnUtcViewContract() throws Exception {
        when(symbolConfigService.getById(7L)).thenReturn(com.crypto.api.entity.SymbolConfig.builder()
                .id(7L)
                .symbol("BTC-USDT")
                .baseCurrency("BTC")
                .quoteCurrency("USDT")
                .displayName("BTC Spot")
                .isActive(true)
                .collectEnabled(true)
                .pricePrecision(4)
                .createdAt(LocalDateTime.of(2026, 4, 23, 1, 2, 3))
                .updatedAt(LocalDateTime.of(2026, 4, 23, 1, 4, 5))
                .build());

        mockMvc.perform(get("/api/symbol-config/7")
                        .with(authenticatedContext(1001L, 1L, "ROLE_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.createdAt").value("2026-04-23T01:02:03Z"))
                .andExpect(jsonPath("$.data.updatedAt").value("2026-04-23T01:04:05Z"));
    }

    @Test
    void deleteSymbolConfigShouldReturn404WhenMissing() throws Exception {
        when(symbolConfigService.deleteSymbolConfig(9L)).thenReturn(false);

        mockMvc.perform(delete("/api/symbol-config/9")
                        .with(authenticatedContext(1001L, 1L, "ROLE_ADMIN")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(10002))
                .andExpect(jsonPath("$.message").value("交易对配置 不存在"));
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
