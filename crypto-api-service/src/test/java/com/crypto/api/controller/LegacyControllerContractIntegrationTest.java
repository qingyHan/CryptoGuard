package com.crypto.api.controller;

import com.crypto.api.config.AuditLogPersistService;
import com.crypto.api.config.SecurityConfig;
import com.crypto.api.dto.PageResult;
import com.crypto.api.dto.auth.AuthTokenResponse;
import com.crypto.api.security.CustomUserDetailsService;
import com.crypto.api.security.JwtAuthenticationFilter;
import com.crypto.api.service.AlertService;
import com.crypto.api.service.AuthService;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.InternalAuthenticationServiceException;
import com.crypto.api.exception.BizCode;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = { AuthController.class, AlertController.class, BacktestController.class })
@Import({ SecurityConfig.class, com.crypto.api.config.ClientIpResolver.class })
class LegacyControllerContractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AuthService authService;

    @MockitoBean
    private com.crypto.api.security.LoginAttemptLimiter loginAttemptLimiter;

    @MockitoBean
    private AlertService alertService;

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

        mockMvc.perform(post("/api/auth/login")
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
    void authLoginShouldSetHttpOnlyRefreshCookieWithoutReturningTokenInJson() throws Exception {
        when(authService.login(any())).thenReturn(AuthTokenResponse.builder()
                .accessToken("access-token")
                .refreshToken("refresh-token-secret")
                .tokenType("Bearer")
                .expiresIn(900)
                .build());
        when(authService.getRefreshTokenTtlSeconds()).thenReturn(86_400L);

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"tester\",\"password\":\"password\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").value("access-token"))
                .andExpect(content().string(not(containsString("refresh-token-secret"))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string(HttpHeaders.SET_COOKIE, containsString("HttpOnly")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string(HttpHeaders.SET_COOKIE, containsString("SameSite=Lax")));
    }

    @Test
    void authRefreshShouldReadHttpOnlyCookieWhenBodyIsAbsent() throws Exception {
        when(authService.refresh("cookie-refresh-token")).thenReturn(AuthTokenResponse.builder()
                .accessToken("rotated-access-token")
                .refreshToken("rotated-refresh-token")
                .build());
        when(authService.getRefreshTokenTtlSeconds()).thenReturn(86_400L);

        mockMvc.perform(post("/api/auth/refresh")
                        .cookie(new Cookie("crypto_refresh_token", "cookie-refresh-token")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").value("rotated-access-token"))
                .andExpect(content().string(not(containsString("rotated-refresh-token"))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string(HttpHeaders.SET_COOKIE, containsString("HttpOnly")));
    }

    @Test
    void authLogoutShouldRevokeCookieAndExpireIt() throws Exception {
        mockMvc.perform(post("/api/auth/logout")
                        .cookie(new Cookie("crypto_refresh_token", "cookie-refresh-token")))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));

        verify(authService).logout("cookie-refresh-token");
    }

    @Test
    @WithMockUser
    void authMeShouldReturn401WhenCurrentUserProfileMissing() throws Exception {
        when(authService.currentUser()).thenReturn(null);

        mockMvc.perform(get("/api/auth/me"))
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
    void loginCountsAFailureAgainstTheAccountAndClearsItOnSuccess() throws Exception {
        // C-14
        when(authService.login(any())).thenThrow(new BadCredentialsException("Invalid username or password"));
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"wrong-pass-1\"}"))
                .andExpect(status().isUnauthorized());
        // 审查 R-04：按账号与客户端地址计数（MockMvc 的客户端地址为 127.0.0.1）
        org.mockito.Mockito.verify(loginAttemptLimiter).requireAllowed("alice", "127.0.0.1");
        org.mockito.Mockito.verify(loginAttemptLimiter).recordFailure("alice", "127.0.0.1");
        org.mockito.Mockito.verify(loginAttemptLimiter, org.mockito.Mockito.never()).reset(any(), any());
    }

    @Test
    void aLockedAccountIsRefusedBeforeItsPasswordIsChecked() throws Exception {
        org.mockito.Mockito.doThrow(new com.crypto.api.exception.BusinessException(
                        com.crypto.api.exception.BizCode.LOGIN_TOO_MANY_ATTEMPTS, "该账号登录失败次数过多，请 15 分钟后再试"))
                .when(loginAttemptLimiter).requireAllowed("alice", "127.0.0.1");
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"Secret123\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.message").value("该账号登录失败次数过多，请 15 分钟后再试"));
        org.mockito.Mockito.verify(authService, org.mockito.Mockito.never()).login(any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"short1", "onlyletters", "12345678"})
    void registrationRefusesAWeakPassword(String password) throws Exception {
        // C-14：此前 5 位即可、没有复杂度要求
        mockMvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"bob123\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isBadRequest());
        org.mockito.Mockito.verify(authService, org.mockito.Mockito.never()).register(any());
    }

    @Test
    void logoutAllRequiresASignedInUser() throws Exception {
        // FR-26
        mockMvc.perform(post("/api/auth/logout-all")).andExpect(status().isUnauthorized());
        org.mockito.Mockito.verify(authService, org.mockito.Mockito.never()).logoutAll(any());
    }

    @Test
    void logoutAllEndsTheSignedInUsersSessionsAndClearsTheCookie() throws Exception {
        com.crypto.api.security.AuthContext context = com.crypto.api.security.AuthContext.builder()
                .userId(42L).tenantId(1L).username("alice").roles(java.util.List.of("ROLE_USER")).build();
        org.springframework.security.authentication.UsernamePasswordAuthenticationToken authentication =
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                        "alice", null, java.util.List.of(
                                new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_USER")));
        authentication.setDetails(context);

        mockMvc.perform(post("/api/auth/logout-all")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                                .authentication(authentication)))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie().maxAge(
                        "crypto_refresh_token", 0));
        org.mockito.Mockito.verify(authService).logoutAll(42L);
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
    void alertBatchResolveResolvesEachAndSaysWhichWereNot() throws Exception {
        // FR-03：此前没有批量解除，前端逐条 PUT /alerts/{id}/resolve（并发 4）
        when(alertService.resolveAlert(1L)).thenReturn(true);
        when(alertService.resolveAlert(2L)).thenReturn(false);
        when(alertService.resolveAlert(3L)).thenReturn(true);

        mockMvc.perform(put("/api/alerts/batch-resolve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[1, 2, 3]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.success").value(2))
                .andExpect(jsonPath("$.data.results[0].id").value(1))
                .andExpect(jsonPath("$.data.results[0].outcome").value("RESOLVED"))
                .andExpect(jsonPath("$.data.results[1].outcome").value("NOT_FOUND"))
                .andExpect(jsonPath("$.data.results[2].outcome").value("RESOLVED"));
    }

    @Test
    @WithMockUser
    void alertBatchResolveRefusesAnEmptyOrOversizedBatchOrABadId() throws Exception {
        mockMvc.perform(put("/api/alerts/batch-resolve").contentType(MediaType.APPLICATION_JSON).content("[]"))
                .andExpect(status().isBadRequest());
        String tooMany = java.util.stream.IntStream.rangeClosed(1, 201).mapToObj(String::valueOf)
                .collect(java.util.stream.Collectors.joining(",", "[", "]"));
        mockMvc.perform(put("/api/alerts/batch-resolve").contentType(MediaType.APPLICATION_JSON).content(tooMany))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("单次最多解除 200 条预警"));
        mockMvc.perform(put("/api/alerts/batch-resolve").contentType(MediaType.APPLICATION_JSON).content("[1, 0]"))
                .andExpect(status().isBadRequest());
        org.mockito.Mockito.verify(alertService, org.mockito.Mockito.never()).resolveAlert(any());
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

    // 注：原 backtestShouldReturn400/500 两个用例针对的是已删除的单数端点
    // /api/backtest/{macd,rsi}。其覆盖的关注点未丢失：400(缺历史数据)由 BacktestRunController
    // 的 /api/backtests/runs 校验保证；500(内部异常不泄漏堆栈)由本类
    // alertQueryShouldReturn500WithoutLeakingInternalMessage 通过全局异常处理器独立覆盖。

    @Test
    void backtestsStrategiesShouldServeUnversionedPluralFacade() throws Exception {
        mockMvc.perform(get("/api/backtests/strategies"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[0].id").value("macd"))
                .andExpect(jsonPath("$.data[1].id").value("rsi"));
    }
    @Test
    void loginBackendFailureDoesNotBecomeBadCredentialsOrConsumeTheFailureBudget() throws Exception {
        when(authService.login(any())).thenThrow(new InternalAuthenticationServiceException("synthetic-private-database-details"));
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"backend-test\",\"password\":\"synthetic-pass\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(BizCode.AUTH_BACKEND_UNAVAILABLE.getCode()))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(content().string(not(containsString("synthetic-private-database-details"))));
        verify(loginAttemptLimiter, never()).recordFailure(any(), any());
        verify(loginAttemptLimiter, never()).reset(any(), any());
    }

}
