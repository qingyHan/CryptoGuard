package com.crypto.api.controller;

import com.crypto.api.config.AuditLogPersistService;
import com.crypto.api.config.SecurityConfig;
import com.crypto.api.dto.BacktestParams;
import com.crypto.api.security.AuthContext;
import com.crypto.api.security.CustomUserDetailsService;
import com.crypto.api.security.JwtAuthenticationFilter;
import com.crypto.api.service.BacktestRunStore;
import com.crypto.api.service.PaperTradingService;
import com.crypto.api.service.support.BacktestDataService;
import com.crypto.api.service.support.BacktestRunPersistenceService;
import com.crypto.api.service.strategy.TradingStrategyRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.time.LocalDateTime;
import com.crypto.common.entity.KlineData;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = BacktestRunController.class)
@Import({ SecurityConfig.class, BacktestRunControllerIntegrationTest.TestConfig.class, com.crypto.api.config.ClientIpResolver.class,
        com.crypto.api.service.backtest.BacktestRunExecutor.class })
@SuppressWarnings("null")
class BacktestRunControllerIntegrationTest {

    @TestConfiguration
    static class TestConfig {
        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private BacktestDataService backtestDataService;

    @MockitoBean
    private BacktestRunStore backtestRunStore;

    @MockitoBean
    private BacktestRunPersistenceService persistenceService;

    @MockitoBean
    private TradingStrategyRegistry strategyRegistry;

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
    void createPaperTradingAccountShouldRequireValidPersistedRunId() throws Exception {
        com.crypto.api.service.support.PaperTradingSnapshot snapshot =
                com.crypto.api.service.support.PaperTradingSnapshot.builder()
                        .accountId("paper-abc")
                        .advisoryOnly(true)
                        .sourceBacktestRunId("a".repeat(32))
                        .build();
        when(paperTradingService.startFromBacktestRun("a".repeat(32))).thenReturn(snapshot);

        mockMvc.perform(post("/api/backtests/runs/" + "a".repeat(32) + "/paper-trading-account")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accountId").value("paper-abc"))
                .andExpect(jsonPath("$.data.advisoryOnly").value(true))
                .andExpect(jsonPath("$.data.sourceBacktestRunId").value("a".repeat(32)));

        mockMvc.perform(post("/api/backtests/runs/not-a-run/paper-trading-account")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createRunShouldReturnHttp400WhenHistoricalDataIsMissing() throws Exception {
        // 策略类型在载入数据前校验（FR-13 任务提交即校验）；此处策略有效，才走到「没有历史数据」
        when(strategyRegistry.supports("MACD")).thenReturn(true);
        when(strategyRegistry.resolve("MACD")).thenReturn(new com.crypto.api.service.strategy.MacdStrategy());
        when(backtestDataService.loadHistoricalKlines(any(BacktestParams.class), any())).thenReturn(List.of());

        mockMvc.perform(post("/api/backtests/runs")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "symbol":"BTC-USDT",
                                  "strategyType":"MACD",
                                  "startTime":1713830400000,
                                  "endTime":1713834000000,
                                  "initialCash":10000
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.message").value("No historical data found for the specified period"));
    }

    @Test
    void createRunShouldAlsoServeUnversionedBacktestsFacade() throws Exception {
        // 策略类型在载入数据前校验（FR-13 任务提交即校验）；此处策略有效，才走到「没有历史数据」
        when(strategyRegistry.supports("MACD")).thenReturn(true);
        when(strategyRegistry.resolve("MACD")).thenReturn(new com.crypto.api.service.strategy.MacdStrategy());
        when(backtestDataService.loadHistoricalKlines(any(BacktestParams.class), any())).thenReturn(List.of());

        mockMvc.perform(post("/api/backtests/runs")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "symbol":"BTC-USDT",
                                  "strategyType":"MACD",
                                  "startTime":1713830400000,
                                  "endTime":1713834000000,
                                  "initialCash":10000
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.message").value("No historical data found for the specified period"));
    }

    @Test
    void createRunShouldRejectUnknownStrategyInsteadOfSilentlyRunningMacd() throws Exception {
        when(backtestDataService.loadHistoricalKlines(any(BacktestParams.class), any()))
                .thenReturn(List.of(KlineData.builder()
                        .symbol("BTC-USDT")
                        .interval("1m")
                        .openTime(LocalDateTime.of(2026, 1, 1, 0, 0))
                        .closeTime(LocalDateTime.of(2026, 1, 1, 0, 1))
                        .open(java.math.BigDecimal.ONE)
                        .high(java.math.BigDecimal.ONE)
                        .low(java.math.BigDecimal.ONE)
                        .close(java.math.BigDecimal.ONE)
                        .volume(java.math.BigDecimal.ONE)
                        .trades(1)
                        .build()));
        when(strategyRegistry.supports("UNKNOWN")).thenReturn(false);

        mockMvc.perform(post("/api/backtests/runs")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "symbol":"BTC-USDT",
                                  "strategyType":"UNKNOWN",
                                  "startTime":1713830400000,
                                  "endTime":1713834000000,
                                  "initialCash":10000
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Unknown strategy type")));
        // 未知策略在载入数据前就被拒绝，不白跑一次 ClickHouse 查询
        org.mockito.Mockito.verify(backtestDataService, org.mockito.Mockito.never())
                .loadHistoricalKlines(any(BacktestParams.class), any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "{\"symbol\":\"BTC-USDT\",\"strategyType\":\"MACD\",\"startTime\":1713830400000,\"endTime\":1713834000000}",
            "{\"symbol\":\"BTC-USDT\",\"startTime\":1713830400000,\"endTime\":1713834000000,\"initialCash\":10000}",
            "{\"symbol\":\"BTC-USDT\",\"strategyType\":\" \",\"startTime\":1713830400000,\"endTime\":1713834000000,\"initialCash\":10000}"
    })
    void createRunShouldRequireInitialCashAndStrategyType(String body) throws Exception {
        // FR-12：缺省时曾悄悄取 10000 与 MACD，跑出一个不是用户要的回测。策略一律可用、数据为空：
        // 若缺省值被悄悄补上，请求会走到载入数据
        when(strategyRegistry.supports(any())).thenReturn(true);
        when(backtestDataService.loadHistoricalKlines(any(BacktestParams.class), any())).thenReturn(List.of());
        mockMvc.perform(post("/api/backtests/runs")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());
        org.mockito.Mockito.verify(backtestDataService, org.mockito.Mockito.never())
                .loadHistoricalKlines(any(BacktestParams.class), any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "-1", "10000", "20000", "2147483647", "-0.5", "1.5", "9999.5", "2147483648", "\"5\"", "true", "{}", "[]"
    })
    void invalidSlippageIsRejectedByTheHttpContractBeforeLoadingData(String raw) throws Exception {
        mockMvc.perform(post("/api/backtests/runs")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"symbol":"BTC-USDT","strategyType":"MACD","startTime":1713830400000,
                                 "endTime":1713834000000,"initialCash":10000,"slippageBps":%s}
                                """.formatted(raw)))
                .andExpect(status().isBadRequest());
        org.mockito.Mockito.verifyNoInteractions(strategyRegistry, backtestDataService, persistenceService, backtestRunStore);
    }

    @Test
    @org.springframework.security.test.context.support.WithMockUser
    void runTagsAnswerTheStoredTagsOfAnAccessibleRun() throws Exception {
        // FR-15：标签（数据版本、参数哈希、代码版本……）已写入 backtest_run_tags，此前没有读取端点
        when(persistenceService.canAccessRun("1234567890abcdef1234567890abcdef")).thenReturn(true);
        java.util.Map<String, String> tags = new java.util.LinkedHashMap<>();
        tags.put("code_version", "v1.0");
        tags.put("data_version", "dv-7");
        tags.put("params_hash", "ab12");
        when(persistenceService.loadRunTags("1234567890abcdef1234567890abcdef")).thenReturn(tags);

        mockMvc.perform(get("/api/backtests/runs/1234567890abcdef1234567890abcdef/tags"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.runId").value("1234567890abcdef1234567890abcdef"))
                .andExpect(jsonPath("$.data.tags.data_version").value("dv-7"))
                .andExpect(jsonPath("$.data.tags.params_hash").value("ab12"));
    }

    @Test
    @org.springframework.security.test.context.support.WithMockUser
    void runTagsOfARunThatCannotBeSeenAreNotFound() throws Exception {
        when(persistenceService.canAccessRun("1234567890abcdef1234567890abcdef")).thenReturn(false);

        mockMvc.perform(get("/api/backtests/runs/1234567890abcdef1234567890abcdef/tags"))
                .andExpect(status().isNotFound());
        org.mockito.Mockito.verify(persistenceService, org.mockito.Mockito.never()).loadRunTags(org.mockito.ArgumentMatchers.any());
        mockMvc.perform(get("/api/backtests/runs/not-valid/tags"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void getRunShouldReturnHttp400ForInvalidRunIdFormat() throws Exception {
        mockMvc.perform(get("/api/backtests/runs/not-valid")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.message").value("invalid runId format"));
    }

    @Test
    void getRunShouldAlsoServeUnversionedBacktestsFacade() throws Exception {
        mockMvc.perform(get("/api/backtests/runs/not-valid")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.message").value("invalid runId format"));
    }

    @Test
    void getRunShouldReturnHttp404WhenRunIsMissing() throws Exception {
        when(persistenceService.canAccessRun("1234567890abcdef1234567890abcdef")).thenReturn(false);

        mockMvc.perform(get("/api/backtests/runs/1234567890abcdef1234567890abcdef")
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40002))
                .andExpect(jsonPath("$.message").value("run not found"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EmptySource
    @org.junit.jupiter.params.provider.ValueSource(strings = {"/trades", "/equity"})
    void persistedReadFailureReturnsAnErrorWithoutLeakingDetails(String suffix) throws Exception {
        String runId = "1234567890abcdef1234567890abcdef";
        when(persistenceService.canAccessRun(runId)).thenReturn(true);
        when(persistenceService.loadPersistedResult(runId)).thenThrow(
                new org.springframework.dao.DataAccessResourceFailureException("synthetic private database detail"));

        mockMvc.perform(get("/api/backtests/runs/" + runId + suffix)
                        .with(authenticatedContext(2001L, 1L, "ROLE_USER")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(503))
                .andExpect(jsonPath("$.message").value("依赖服务暂不可用，请稍后重试"));
        org.mockito.Mockito.verify(backtestRunStore, org.mockito.Mockito.never()).put(any(), any());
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
