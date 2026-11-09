package com.crypto.api.controller;

import com.crypto.api.config.AuditLogPersistService;
import com.crypto.api.config.SecurityConfig;
import com.crypto.api.dto.BacktestParams;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.security.AuthContext;
import com.crypto.api.security.CustomUserDetailsService;
import com.crypto.api.security.JwtAuthenticationFilter;
import com.crypto.api.service.backtest.BacktestJob;
import com.crypto.api.service.backtest.BacktestJobService;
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
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = BacktestJobController.class)
@Import({ SecurityConfig.class, com.crypto.api.config.ClientIpResolver.class })
@SuppressWarnings("null")
class BacktestJobControllerTest {

    private static final String JOB = "0123456789abcdef0123456789abcdef";
    private static final LocalDateTime T0 = LocalDateTime.of(2026, 11, 4, 8, 0);

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private BacktestJobService jobService;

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

    private static BacktestJob job(BacktestJob.Status status, BacktestJob.Phase phase, String runId) {
        return new BacktestJob(JOB, 1L, 2001L, status, phase, false, "{}",
                runId == null ? null : new BacktestJob.RunRef(runId, "clickhouse.kline_1m", "KLINE", null),
                null, null, "api-1", T0,
                status == BacktestJob.Status.QUEUED ? null : T0.plusSeconds(1),
                status.active() ? null : T0.plusSeconds(9), T0);
    }

    @Test
    void submitAnswersAtOnceWithTheQueuedJob() throws Exception {
        when(jobService.submit(any(BacktestParams.class)))
                .thenReturn(job(BacktestJob.Status.QUEUED, BacktestJob.Phase.QUEUED, null));

        mockMvc.perform(post("/api/backtests/jobs")
                        .with(user())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"symbol":"BTC-USDT","strategyType":"MACD","interval":"1m","initialCash":10000,
                                 "startTime":1793779200000,"endTime":1793782800000}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.jobId").value(JOB))
                .andExpect(jsonPath("$.data.status").value("QUEUED"))
                .andExpect(jsonPath("$.data.phase").value("QUEUED"))
                .andExpect(jsonPath("$.data.createdAt").value(1_793_779_200_000L))
                .andExpect(jsonPath("$.data.startedAt").doesNotExist())
                .andExpect(jsonPath("$.data.runId").doesNotExist());
    }

    @Test
    void submitValidatesTheBodyLikeTheSynchronousRun() throws Exception {
        mockMvc.perform(post("/api/backtests/jobs")
                        .with(user())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"strategyType":"MACD","startTime":1,"endTime":2}
                                """))
                .andExpect(status().isBadRequest());
        verify(jobService, never()).submit(any());
    }

    @Test
    void getReportsTheRunOfASucceededJob() throws Exception {
        when(jobService.get(JOB)).thenReturn(job(BacktestJob.Status.SUCCEEDED, BacktestJob.Phase.DONE, "run-1"));

        mockMvc.perform(get("/api/backtests/jobs/" + JOB).with(user()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.data.runId").value("run-1"))
                .andExpect(jsonPath("$.data.dataSource").value("clickhouse.kline_1m"))
                .andExpect(jsonPath("$.data.dataVersion").doesNotExist())
                .andExpect(jsonPath("$.data.finishedAt").value(1_793_779_209_000L));
    }

    @Test
    void malformedJobIdIsBadRequest() throws Exception {
        mockMvc.perform(get("/api/backtests/jobs/not-a-job").with(user()))
                .andExpect(status().isBadRequest());
        verify(jobService, never()).get(any());
    }

    @Test
    void unknownJobIsNotFound() throws Exception {
        when(jobService.get(JOB)).thenThrow(new BusinessException(BizCode.BACKTEST_JOB_NOT_FOUND, "backtest job not found"));

        mockMvc.perform(get("/api/backtests/jobs/" + JOB).with(user()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(BizCode.BACKTEST_JOB_NOT_FOUND.getCode()));
    }

    @Test
    void cancellingAFinishedJobIsConflict() throws Exception {
        when(jobService.cancel(JOB)).thenThrow(new BusinessException(BizCode.BACKTEST_JOB_FINISHED, "backtest job has already finished"));

        mockMvc.perform(delete("/api/backtests/jobs/" + JOB).with(user()))
                .andExpect(status().isConflict());
    }

    @Test
    void cancelAnswersTheJobWithTheRequestNoted() throws Exception {
        BacktestJob running = job(BacktestJob.Status.RUNNING, BacktestJob.Phase.RUNNING_STRATEGY, null);
        when(jobService.cancel(JOB)).thenReturn(new BacktestJob(running.jobId(), running.tenantId(), running.userId(),
                running.status(), running.phase(), true, running.paramsJson(), null, null, null, running.instanceId(),
                running.createdAt(), running.startedAt(), null, running.heartbeatAt()));

        mockMvc.perform(delete("/api/backtests/jobs/" + JOB).with(user()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RUNNING"))
                .andExpect(jsonPath("$.data.cancelRequested").value(true));
    }

    @Test
    void jobsRequireAuthentication() throws Exception {
        mockMvc.perform(get("/api/backtests/jobs/" + JOB)).andExpect(status().isUnauthorized());
    }

    private RequestPostProcessor user() {
        AuthContext authContext = AuthContext.builder()
                .userId(2001L).tenantId(1L).username("tester").roles(List.of("ROLE_USER")).build();
        UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                "tester", "N/A", List.of(new SimpleGrantedAuthority("ROLE_USER")));
        authentication.setDetails(authContext);
        return SecurityMockMvcRequestPostProcessors.authentication(authentication);
    }
}
