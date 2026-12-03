package com.crypto.api.controller;

import com.crypto.api.config.AuditLogPersistService;
import com.crypto.api.config.SecurityConfig;
import com.crypto.api.entity.StrategyConfig;
import com.crypto.api.security.CustomUserDetailsService;
import com.crypto.api.security.JwtAuthenticationFilter;
import com.crypto.api.service.StrategyEvaluationObservations;
import com.crypto.api.service.StrategyParameterRules;
import com.crypto.api.service.StrategyService;
import com.crypto.common.exception.DataValidationException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = StrategyController.class)
@Import({ SecurityConfig.class, com.crypto.api.config.ClientIpResolver.class })
class StrategyControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private StrategyService strategyService;

    @MockitoBean
    private StrategyEvaluationObservations evaluations;

    @MockitoBean
    private com.crypto.api.service.StrategyPreviewService strategyPreviewService;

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
        when(evaluations.snapshot()).thenReturn(mock(StrategyEvaluationObservations.Snapshot.class));
        doAnswer(invocation -> {
            ServletRequest request = invocation.getArgument(0);
            ServletResponse response = invocation.getArgument(1);
            FilterChain chain = invocation.getArgument(2);
            chain.doFilter(request, response);
            return null;
        }).when(jwtAuthenticationFilter).doFilter(any(ServletRequest.class), any(ServletResponse.class), any(FilterChain.class));
    }

    @Test
    @WithMockUser
    void getStrategyByIdShouldReturnUtcInstantFields() throws Exception {
        StrategyConfig strategy = StrategyConfig.builder()
                .id(7L)
                .strategyName("BTC Breakout")
                .strategyType("PRICE_SPIKE")
                .symbols("BTC-USDT")
                .enabled(true)
                .parameters(Map.of("threshold", 3))
                .lastTriggerTime(LocalDateTime.of(2026, 4, 23, 1, 2, 3))
                .createdAt(LocalDateTime.of(2026, 4, 23, 1, 4, 5))
                .updatedAt(LocalDateTime.of(2026, 4, 23, 1, 6, 7))
                .build();
        when(strategyService.getStrategyById(7L)).thenReturn(strategy);

        mockMvc.perform(get("/api/strategies/7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.lastTriggerTime").value("2026-04-23T01:02:03Z"))
                .andExpect(jsonPath("$.data.createdAt").value("2026-04-23T01:04:05Z"))
                .andExpect(jsonPath("$.data.updatedAt").value("2026-04-23T01:06:07Z"))
                .andExpect(jsonPath("$.data.evaluation").doesNotHaveJsonPath());
    }

    @Test
    @WithMockUser
    void strategyDetailShowsTheMostRecentPartialEvaluation() throws Exception {
        StrategyConfig strategy = StrategyConfig.builder().id(7L).tenantId(42L).version(2)
                .strategyType("PRICE_SPIKE").symbols("BTC-USDT,ETH-USDT").enabled(true)
                .parameters(Map.of("threshold", 3, "timeWindow", 5)).build();
        Instant observedAt = Instant.parse("2026-06-19T01:02:03Z");
        when(strategyService.getStrategyById(7L)).thenReturn(strategy);
        when(evaluations.latestFor(strategy)).thenReturn(new StrategyEvaluationObservations.Observation(
                StrategyEvaluationObservations.Status.PARTIALLY_EVALUATED, observedAt, observedAt.plusSeconds(30),
                2, 1, Map.of(StrategyEvaluationObservations.Reason.QUOTE_STORE_UNAVAILABLE, 1)));

        mockMvc.perform(get("/api/strategies/7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(true))
                .andExpect(jsonPath("$.data.evaluation.status").value("PARTIALLY_EVALUATED"))
                .andExpect(jsonPath("$.data.evaluation.observedAt").value("2026-06-19T01:02:03Z"))
                .andExpect(jsonPath("$.data.evaluation.validUntil").value("2026-06-19T01:02:33Z"))
                .andExpect(jsonPath("$.data.evaluation.targetCount").value(2))
                .andExpect(jsonPath("$.data.evaluation.evaluatedTargetCount").value(1))
                .andExpect(jsonPath("$.data.evaluation.reasons.QUOTE_STORE_UNAVAILABLE").value(1));
    }

    @Test
    @WithMockUser
    void strategyListUsesOneObservationSnapshotForTheAuthorizedResults() throws Exception {
        StrategyConfig visible = StrategyConfig.builder().id(7L).tenantId(42L).enabled(true).build();
        StrategyConfig disabled = StrategyConfig.builder().id(8L).tenantId(42L).enabled(false).build();
        var published = mock(StrategyEvaluationObservations.Snapshot.class);
        Instant observedAt = Instant.parse("2026-06-19T01:02:03Z");
        when(evaluations.snapshot()).thenReturn(published);
        when(strategyService.listAllStrategies()).thenReturn(List.of(visible, disabled));
        when(published.latestFor(visible)).thenReturn(new StrategyEvaluationObservations.Observation(
                StrategyEvaluationObservations.Status.NOT_EVALUATED, observedAt, observedAt.plusSeconds(30),
                1, 0, Map.of(StrategyEvaluationObservations.Reason.MISSING_QUOTE, 1)));

        mockMvc.perform(get("/api/strategies"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].evaluation.status").value("NOT_EVALUATED"))
                .andExpect(jsonPath("$.data[1].evaluation").doesNotHaveJsonPath());
        verify(evaluations).snapshot();
    }

    @Test
    @WithMockUser
    void createStrategyShouldReturn400ForValidationFailure() throws Exception {
        when(strategyService.createStrategy(any()))
                .thenThrow(new DataValidationException("Invalid strategy configuration"));

        mockMvc.perform(post("/api/strategies")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "strategyName":"BTC Breakout",
                                  "strategyType":"PRICE_SPIKE",
                                  "symbols":"BTC-USDT",
                                  "enabled":true,
                                  "parameters":{"threshold":3}
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10001))
                .andExpect(jsonPath("$.message").value("Invalid strategy configuration"));
    }

    @Test
    @WithMockUser
    void validateAnswersEachProblemWithFieldCodeAndMessage() throws Exception {
        // FR-09：此前不合格只回 400「Strategy configuration is invalid」
        when(strategyService.checkStrategy(any())).thenReturn(java.util.List.of(
                new StrategyParameterRules.Problem("parameters.threshold", "OUT_OF_RANGE", "threshold 须在 0.1 到 50 之间"),
                new StrategyParameterRules.Problem("symbols", "NOT_COLLECTABLE", "交易对不在可采集范围内")));

        mockMvc.perform(post("/api/strategies/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"strategyName":"x","strategyType":"PRICE_SPIKE","symbols":"DOGE-USDT",
                                 "parameters":{"threshold":500,"timeWindow":60}}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.valid").value(false))
                .andExpect(jsonPath("$.data.errors[0].field").value("parameters.threshold"))
                .andExpect(jsonPath("$.data.errors[0].code").value("OUT_OF_RANGE"))
                .andExpect(jsonPath("$.data.errors[0].message").value("threshold 须在 0.1 到 50 之间"))
                .andExpect(jsonPath("$.data.errors[1].field").value("symbols"));
    }

    @Test
    @WithMockUser
    void validateAnswersValidWithNoErrors() throws Exception {
        when(strategyService.checkStrategy(any())).thenReturn(java.util.List.of());

        mockMvc.perform(post("/api/strategies/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"strategyName":"x","strategyType":"PRICE_SPIKE","symbols":"*",
                                 "parameters":{"threshold":5,"timeWindow":60}}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.valid").value(true))
                .andExpect(jsonPath("$.data.errors").isEmpty());
    }

    @Test
    @WithMockUser
    void enablingATypeTheEngineDoesNotRunAnswers409() throws Exception {
        when(strategyService.toggleStrategyEnabled(eq(9L), eq(Boolean.TRUE))).thenThrow(
                com.crypto.api.exception.BusinessException.conflict("策略类型 VOLATILITY_ALERT 引擎不执行，不能启用"));

        mockMvc.perform(put("/api/strategies/9/toggle")
                        .param("enabled", "true"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("策略类型 VOLATILITY_ALERT 引擎不执行，不能启用"));
    }

    @Test
    @WithMockUser
    void unpagedListAnswersEveryStrategyAsAList() throws Exception {
        when(strategyService.listAllStrategies()).thenReturn(java.util.stream.LongStream.rangeClosed(1, 101)
                .mapToObj(id -> StrategyConfig.builder().id(id).strategyName("s" + id).strategyType("PRICE_SPIKE")
                        .symbols("*").enabled(false).parameters(Map.of()).build())
                .toList());

        mockMvc.perform(get("/api/strategies"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(101));
    }

    @Test
    @WithMockUser
    void previewAnswersHowOftenTheStrategyWouldHaveFired() throws Exception {
        // FR-42
        LocalDateTime to = LocalDateTime.of(2026, 11, 5, 12, 0);
        when(strategyPreviewService.preview(eq("PRICE_SPIKE"), eq("BTC-USDT"), any(), eq(24))).thenReturn(
                new com.crypto.api.service.StrategyPreviewService.Preview("BTC-USDT", "PRICE_SPIKE", 24,
                        to.minusHours(24), to, 1440, 3, java.util.List.of(to.minusMinutes(90)), true,
                        "1m 收盘价回放，冷却 5 分钟"));

        mockMvc.perform(post("/api/strategies/preview")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"strategyType":"PRICE_SPIKE","symbol":"BTC-USDT",
                                 "parameters":{"threshold":5,"timeWindow":60}}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hits").value(3))
                .andExpect(jsonPath("$.data.bars").value(1440))
                .andExpect(jsonPath("$.data.complete").value(true))
                .andExpect(jsonPath("$.data.hitTimes[0]").value("2026-11-05T10:30:00Z"))
                .andExpect(jsonPath("$.data.from").value("2026-11-04T12:00:00Z"));
    }

    @Test
    @WithMockUser
    void previewRefusesAnInvalidStrategyWith400() throws Exception {
        when(strategyPreviewService.preview(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenThrow(new DataValidationException("Invalid strategy preview: parameters.threshold threshold 须在 0.1 到 50 之间"));

        mockMvc.perform(post("/api/strategies/preview")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"strategyType":"PRICE_SPIKE","symbol":"BTC-USDT","hours":6,
                                 "parameters":{"threshold":500,"timeWindow":60}}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("parameters.threshold")));
    }

    @Test
    @WithMockUser
    void toggleStrategyShouldReturn404WhenStrategyMissing() throws Exception {
        when(strategyService.toggleStrategyEnabled(eq(7L), eq(Boolean.FALSE))).thenReturn(false);

        mockMvc.perform(put("/api/strategies/7/toggle")
                        .param("enabled", "false"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(10002))
                .andExpect(jsonPath("$.message").value("策略配置 不存在"));
    }
}
