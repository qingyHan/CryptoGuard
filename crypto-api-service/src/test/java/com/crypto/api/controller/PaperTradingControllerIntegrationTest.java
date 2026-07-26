package com.crypto.api.controller;

import com.crypto.api.config.AuditLogPersistService;
import com.crypto.api.config.SecurityConfig;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.PaperTradingStartRequest;
import com.crypto.api.security.AuthContext;
import com.crypto.api.security.CustomUserDetailsService;
import com.crypto.api.security.JwtAuthenticationFilter;
import com.crypto.api.service.PaperTradingService;
import com.crypto.api.service.support.PaperTradingSnapshot;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = PaperTradingController.class)
@Import({ SecurityConfig.class, com.crypto.api.config.ClientIpResolver.class })
@SuppressWarnings("null")
class PaperTradingControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PaperTradingService paperTradingService;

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
    void startAccountShouldExposeUnversionedPaperTradingEndpoint() throws Exception {
        when(paperTradingService.start(any(PaperTradingStartRequest.class))).thenReturn(snapshot("paper-abc"));

        mockMvc.perform(post("/api/paper-trading/accounts")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "symbol":"BTC-USDT",
                                  "strategyType":"MANUAL",
                                  "initialCash":10000,
                                  "feeRate":0,
                                  "slippageBps":0,
                                  "positionSize":1
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accountId").value("paper-abc"))
                .andExpect(jsonPath("$.data.advisoryOnly").value(true));
    }

    @Test
    void onBarShouldReturnUpdatedPerformance() throws Exception {
        PaperTradingSnapshot snapshot = snapshot("paper-abc");
        snapshot.getResult().setTotalTrades(1);
        snapshot.getResult().setFinalCapital(10200.0);
        when(paperTradingService.onBar(eq("paper-abc"), any())).thenReturn(snapshot);

        mockMvc.perform(post("/api/paper-trading/accounts/paper-abc/bars")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "timestamp": 1713830400000,
                                  "open": 100,
                                  "close": 101,
                                  "signal": "HOLD"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accountId").value("paper-abc"))
                .andExpect(jsonPath("$.data.result.totalTrades").value(1))
                .andExpect(jsonPath("$.data.result.finalCapital").value(10200.0));
    }

    @Test
    void realtimeFeedShouldExposeReadOnlySimulationEndpoint() throws Exception {
        PaperTradingSnapshot snapshot = snapshot("paper-abc");
        snapshot.setFeedMode("REALTIME");
        snapshot.setInterval("1m");
        snapshot.setLastBarTimestamp(1713830400000L);
        snapshot.setDataFreshnessMs(1200L);
        snapshot.setSignalSource("MODEL");
        snapshot.setDataSource("REALTIME_KLINE");
        when(paperTradingService.feedRealtime(eq("paper-abc"), any())).thenReturn(snapshot);

        mockMvc.perform(post("/api/paper-trading/accounts/paper-abc/feed/realtime")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "interval": "1m",
                                  "signal": "BUY",
                                  "signalSource": "MODEL"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.advisoryOnly").value(true))
                .andExpect(jsonPath("$.data.feedMode").value("REALTIME"))
                .andExpect(jsonPath("$.data.signalSource").value("MODEL"))
                .andExpect(jsonPath("$.data.dataSource").value("REALTIME_KLINE"))
                .andExpect(jsonPath("$.data.dataFreshnessMs").value(1200L));
    }

    @Test
    void performanceShouldReturnBacktestResultShape() throws Exception {
        when(paperTradingService.performance("paper-abc")).thenReturn(BacktestResult.builder()
                .strategyName("Paper Trading - MANUAL")
                .totalReturn(2.5)
                .finalCapital(10250.0)
                .build());

        mockMvc.perform(get("/api/paper-trading/accounts/paper-abc/performance")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.strategyName").value("Paper Trading - MANUAL"))
                .andExpect(jsonPath("$.data.totalReturn").value(2.5));
    }

    private PaperTradingSnapshot snapshot(String accountId) {
        return PaperTradingSnapshot.builder()
                .accountId(accountId)
                .symbol("BTC-USDT")
                .strategyType("MANUAL")
                .status("RUNNING")
                .advisoryOnly(true)
                .initialCash(new BigDecimal("10000"))
                .result(BacktestResult.builder()
                        .strategyName("Paper Trading - MANUAL")
                        .finalCapital(10000.0)
                        .build())
                .build();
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
