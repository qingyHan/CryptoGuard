package com.crypto.api.controller;

import com.crypto.api.config.AuditLogPersistService;
import com.crypto.api.config.SecurityConfig;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.PaperTradingStartRequest;
import com.crypto.api.dto.Trade;
import com.crypto.api.security.AuthContext;
import com.crypto.api.security.CustomUserDetailsService;
import com.crypto.api.security.JwtAuthenticationFilter;
import com.crypto.api.service.PaperTradingService;
import com.crypto.api.service.support.PaperTradingSnapshot;
import com.crypto.api.service.support.PaperTradingFeedProgress;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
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

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"0,0", "9999.0,9999", "1e2,100", "null,"})
    void startAccountShouldExposeUnversionedPaperTradingEndpoint(String raw, Integer expectedSlippage) throws Exception {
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
                                  "slippageBps":%s,
                                  "positionSize":1
                                }
                                """.formatted(raw)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accountId").value("paper-abc"))
                .andExpect(jsonPath("$.data.advisoryOnly").value(true));
        var captured = org.mockito.ArgumentCaptor.forClass(PaperTradingStartRequest.class);
        org.mockito.Mockito.verify(paperTradingService).start(captured.capture());
        org.assertj.core.api.Assertions.assertThat(captured.getValue().getSlippageBps()).isEqualTo(expectedSlippage);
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
        snapshot.setSignalSource("SYSTEM");
        snapshot.setDataSource("REALTIME_KLINE");
        snapshot.setAccepted(true);
        snapshot.setFeedProgress(new PaperTradingFeedProgress(PaperTradingFeedProgress.Status.GAP,
                PaperTradingFeedProgress.Reason.MISSING_BAR, 1713830580000L, 1713830520000L,
                1713830460000L, 1, 1, 1, 1713830580000L, 1713830400000L, 1713830400000L));
        Trade fill = new Trade();
        fill.setTimestamp(1713830400000L);
        fill.setType("BUY");
        fill.setCalculationMode(Trade.CalculationMode.RECOVERY);
        fill.setCalculatedAt(1713830580000L);
        snapshot.getResult().setTrades(List.of(fill));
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
                .andExpect(jsonPath("$.data.signalSource").value("SYSTEM"))
                .andExpect(jsonPath("$.data.dataSource").value("REALTIME_KLINE"))
                .andExpect(jsonPath("$.data.dataFreshnessMs").value(1200L))
                .andExpect(jsonPath("$.data.accepted").value(true))
                .andExpect(jsonPath("$.data.feedProgress.status").value("GAP"))
                .andExpect(jsonPath("$.data.feedProgress.reason").value("MISSING_BAR"))
                .andExpect(jsonPath("$.data.feedProgress.processedBars").value(1))
                .andExpect(jsonPath("$.data.feedProgress.lastRecoveryAt").value(1713830580000L))
                .andExpect(jsonPath("$.data.result.trades[0].timestamp").value(1713830400000L))
                .andExpect(jsonPath("$.data.result.trades[0].calculationMode").value("RECOVERY"))
                .andExpect(jsonPath("$.data.result.trades[0].calculatedAt").value(1713830580000L));
    }

    @Test
    void corruptStoredAccountIsAServerFailureWithoutExposingStoredDetails() throws Exception {
        when(paperTradingService.get("paper-abc"))
                .thenThrow(new IllegalStateException("Persisted paper trading engine state could not be decoded"));

        mockMvc.perform(get("/api/paper-trading/accounts/paper-abc")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER")))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.message").value("服务器内部错误，请稍后重试"))
                .andExpect(jsonPath("$.data").doesNotExist());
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

    @Test
    void listAccountsShouldReturnCallerPage() throws Exception {
        when(paperTradingService.listAccounts(1, 20)).thenReturn(com.crypto.api.dto.PageResult.of(1L, 20L, 1L,
                List.of(com.crypto.api.service.support.PaperTradingAccountSummary.builder()
                        .accountId("paper-abc")
                        .symbol("BTC-USDT")
                        .strategyType("MANUAL")
                        .status("RUNNING")
                        .initialCash(new BigDecimal("10000"))
                        .finalCapital(10000.0)
                        .createdAt(1_793_692_800_000L)
                        .build())));

        mockMvc.perform(get("/api/paper-trading/accounts")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].accountId").value("paper-abc"))
                .andExpect(jsonPath("$.data.records[0].status").value("RUNNING"))
                .andExpect(jsonPath("$.data.records[0].updatedAt").doesNotExist());
    }

    @Test
    void listAccountsShouldPassRequestedPage() throws Exception {
        when(paperTradingService.listAccounts(3, 50)).thenReturn(com.crypto.api.dto.PageResult.empty(3L, 50L));

        mockMvc.perform(get("/api/paper-trading/accounts").param("current", "3").param("size", "50")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.current").value(3));
    }

    @Test
    void stopShouldReturnStoppedSnapshot() throws Exception {
        PaperTradingSnapshot stopped = snapshot("paper-abc");
        stopped.setStatus("STOPPED");
        when(paperTradingService.stop("paper-abc")).thenReturn(stopped);

        mockMvc.perform(post("/api/paper-trading/accounts/paper-abc/stop")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("STOPPED"));
    }

    @Test
    void deleteShouldSoftDelete() throws Exception {
        mockMvc.perform(delete("/api/paper-trading/accounts/paper-abc")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER")))
                .andExpect(status().isOk());

        org.mockito.Mockito.verify(paperTradingService).delete("paper-abc");
    }

    @Test
    void feedingStoppedAccountShouldBeConflict() throws Exception {
        when(paperTradingService.onBar(eq("paper-abc"), any())).thenThrow(new com.crypto.api.exception.BusinessException(
                com.crypto.api.exception.BizCode.PAPER_ACCOUNT_STOPPED, "paper trading account is stopped"));

        mockMvc.perform(post("/api/paper-trading/accounts/paper-abc/bars")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"timestamp": 1713830400000, "open": 100, "close": 101, "signal": "HOLD"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(com.crypto.api.exception.BizCode.PAPER_ACCOUNT_STOPPED.getCode()));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "{\"timestamp\": 1713830400000, \"open\": 0, \"close\": 101}",
            "{\"timestamp\": 1713830400000, \"open\": 100, \"close\": -1}",
            "{\"timestamp\": 1713830400000, \"open\": -5, \"close\": 101}",
            "{\"timestamp\": 1713830400000, \"close\": 101}"
    })
    void barsWithoutPositiveOpenAndCloseAreRejected(String body) throws Exception {
        // N-07：open 为 0 曾在引擎里除零得 500，负价被接受；open 必填
        mockMvc.perform(post("/api/paper-trading/accounts/paper-abc/bars")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());
        org.mockito.Mockito.verify(paperTradingService, org.mockito.Mockito.never()).onBar(any(), any());
    }

    @Test
    void listAccountsRequiresAuthentication() throws Exception {
        mockMvc.perform(get("/api/paper-trading/accounts"))
                .andExpect(status().isUnauthorized());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "-1", "10000", "20000", "2147483647", "-0.5", "1.5", "9999.5", "2147483648", "\"5\"", "true", "{}", "[]"
    })
    void invalidSlippageIsRejectedBeforeCreatingAnAccount(String raw) throws Exception {
        mockMvc.perform(post("/api/paper-trading/accounts")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"symbol":"BTC-USDT","initialCash":10000,"slippageBps":%s}
                                """.formatted(raw)))
                .andExpect(status().isBadRequest());
        org.mockito.Mockito.verifyNoInteractions(paperTradingService);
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
