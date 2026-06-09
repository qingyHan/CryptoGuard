package com.crypto.api.controller;

import com.crypto.api.config.AuditLogPersistService;
import com.crypto.api.config.SecurityConfig;
import com.crypto.api.dto.PageResult;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.security.CustomUserDetailsService;
import com.crypto.api.security.JwtAuthenticationFilter;
import com.crypto.api.service.AlertService;
import com.crypto.api.service.AuthService;
import com.crypto.api.service.BacktestService;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.KlineData;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = { AuthController.class, AlertController.class, BacktestController.class })
@Import(SecurityConfig.class)
@SuppressWarnings("null")
class LegacyControllerContractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AuthService authService;

    @MockitoBean
    private AlertService alertService;

    @MockitoBean
    private BacktestService backtestService;

    @MockitoBean
    private ClickHouseRepository clickHouseRepository;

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
    void authLoginShouldReturn401WithoutLeakingInternalMessage() throws Exception {
        when(authService.login(any())).thenThrow(new BadCredentialsException("db-sensitive-auth-detail"));

        mockMvc.perform(post("/api/v2/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username":"tester",
                                  "password":"wrong-password"
                                }
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401))
                .andExpect(jsonPath("$.message").value("认证失败，请重新登录"))
                .andExpect(content().string(not(containsString("db-sensitive-auth-detail"))));
    }

    @Test
    @WithMockUser
    void authMeShouldReturn401WhenCurrentUserProfileMissing() throws Exception {
        when(authService.currentUser()).thenReturn(null);

        mockMvc.perform(get("/api/v2/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401))
                .andExpect(jsonPath("$.message").value("认证失败，请重新登录"));
    }

    @Test
    @WithMockUser
    void alertQueryShouldReturn500WithoutLeakingInternalMessage() throws Exception {
        when(alertService.queryAlerts(any())).thenThrow(new RuntimeException("alert-sensitive-stack"));

        mockMvc.perform(get("/api/alerts"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.message").value("服务器内部错误，请稍后重试"))
                .andExpect(content().string(not(containsString("alert-sensitive-stack"))));
    }

    @Test
    @WithMockUser
    void alertQueryShouldSerializeUtcInstantFields() throws Exception {
        AlertRecord alert = AlertRecord.builder()
                .id(11L)
                .alertId("alert-001")
                .alertType(AlertType.PRICE_SPIKE)
                .severity(AlertSeverity.HIGH)
                .symbol("BTC-USDT")
                .triggerTime(LocalDateTime.of(2026, 4, 23, 1, 2, 3))
                .createdAt(LocalDateTime.of(2026, 4, 23, 1, 4, 5))
                .updatedAt(LocalDateTime.of(2026, 4, 23, 1, 6, 7))
                .build();
        when(alertService.queryAlerts(any())).thenReturn(PageResult.of(1L, 20L, 1L, List.of(alert)));

        mockMvc.perform(get("/api/alerts")
                        .param("startTime", "2026-04-23T00:00:00Z")
                        .param("endTime", "2026-04-23 01:00:00"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.records[0].triggerTime").value("2026-04-23T01:02:03Z"))
                .andExpect(jsonPath("$.data.records[0].createdAt").value("2026-04-23T01:04:05Z"))
                .andExpect(jsonPath("$.data.records[0].updatedAt").value("2026-04-23T01:06:07Z"));
    }

    @Test
    @WithMockUser
    void alertStatisticsShouldParseUtcInputContract() throws Exception {
        when(alertService.getAlertStatistics(
                eq(LocalDateTime.of(2026, 4, 23, 0, 0)),
                eq(LocalDateTime.of(2026, 4, 23, 1, 30))))
                .thenReturn(Map.of("total_count", 1));
        when(alertService.countByType(any(), any())).thenReturn(List.of());
        when(alertService.countBySeverity(any(), any())).thenReturn(List.of());
        when(alertService.countUnread()).thenReturn(0L);

        mockMvc.perform(get("/api/alerts/statistics")
                        .param("startTime", "2026-04-23T00:00:00Z")
                        .param("endTime", "2026-04-23 01:30:00"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.total_count").value(1));
    }

    @Test
    @WithMockUser
    void alertStatisticsShouldRejectInvalidUtcInput() throws Exception {
        mockMvc.perform(get("/api/alerts/statistics")
                        .param("startTime", "not-a-datetime"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10001))
                .andExpect(jsonPath("$.message").value("startTime 格式错误，期望 UTC ISO-8601 或 yyyy-MM-dd HH:mm:ss"));
    }

    @Test
    @WithMockUser
    void alertBatchReadShouldRejectNullBodyWith400() throws Exception {
        mockMvc.perform(put("/api/alerts/batch-read")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10001))
                .andExpect(jsonPath("$.message").value("预警ID列表不能为空"));
    }

    @Test
    @WithMockUser
    void alertBatchDeleteShouldRejectEmptyArrayWith400() throws Exception {
        mockMvc.perform(delete("/api/alerts/batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[]"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10001))
                .andExpect(jsonPath("$.message").value("预警ID列表不能为空"));
    }

    @Test
    @WithMockUser
    void alertBatchDeleteShouldRejectInvalidJsonWith400() throws Exception {
        mockMvc.perform(delete("/api/alerts/batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("请求体格式错误，请检查 JSON 是否合法"));
    }

    @Test
    @WithMockUser
    void backtestShouldReturn400WhenHistoricalDataMissing() throws Exception {
        when(clickHouseRepository.queryCanonicalKlineData(anyString(), anyString(), any(), any(), isNull()))
                .thenReturn(List.of());

        mockMvc.perform(post("/api/backtest/macd")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBacktestPayload()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10001))
                .andExpect(jsonPath("$.message").value("指定时间范围内没有历史数据"));
    }

    @Test
    @WithMockUser
    void backtestShouldReturn500WithoutLeakingInternalMessage() throws Exception {
        KlineData kline = new KlineData();
        kline.setOpenTime(DateTimeUtil.nowUtc());
        when(clickHouseRepository.queryCanonicalKlineData(anyString(), anyString(), any(), any(), isNull()))
                .thenReturn(List.of(kline));
        when(backtestService.runRSIBacktest(any(), any())).thenThrow(new RuntimeException("backtest-sensitive-stack"));

        mockMvc.perform(post("/api/backtest/rsi")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBacktestPayload()))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.message").value("服务器内部错误，请稍后重试"))
                .andExpect(content().string(not(containsString("backtest-sensitive-stack"))));
    }

    @Test
    void backtestsStrategiesShouldServeUnversionedPluralFacade() throws Exception {
        mockMvc.perform(get("/api/backtests/strategies"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[0].id").value("macd"))
                .andExpect(jsonPath("$.data[1].id").value("rsi"));
    }

    private String validBacktestPayload() {
        return """
                {
                  "symbol":"BTCUSDT",
                  "startTime":1713830400000,
                  "endTime":1713834000000,
                  "initialCash":10000,
                  "interval":"1m",
                  "feeRate":0.001,
                  "slippageBps":5,
                  "positionSize":0.5
                }
                """;
    }
}
